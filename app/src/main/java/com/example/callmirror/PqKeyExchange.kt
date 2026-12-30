package com.example.callmirror

import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.generators.X25519KeyPairGenerator
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.X25519KeyGenerationParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMExtractor
import org.bouncycastle.pqc.crypto.mlkem.MLKEMGenerator
import org.bouncycastle.pqc.crypto.mlkem.MLKEMKeyGenerationParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMKeyPairGenerator
import org.bouncycastle.pqc.crypto.mlkem.MLKEMParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMPrivateKeyParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMPublicKeyParameters
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Hybrid Post-Quantum Key Exchange: ML-KEM-768 + X25519 + pairing code -> HKDF-SHA256 -> AES-256-GCM.
 *
 * Security note:
 * Android Keystore does not natively store ML-KEM or X25519 private keys.
 * Callers must wrap serialized private key bytes using Android Keystore AES-256-GCM (`SecurePrefs.encryptString`).
 */
object PqKeyExchange {

    const val PROTOCOL_TAG = "callmirror-pq-v1"
    private const val IV_LEN = 12
    private val random = SecureRandom()

    class HybridKeyPair(
        val mlkemPublic: ByteArray,
        val mlkemPrivate: ByteArray,
        val x25519Public: ByteArray,
        val x25519Private: ByteArray
    )

    class EncapsulationResult(
        val mlkemCiphertext: ByteArray,
        val initiatorX25519Public: ByteArray,
        val sessionKey: ByteArray
    )

    fun generateKeyPair(): HybridKeyPair {
        val mlkemGen = MLKEMKeyPairGenerator()
        mlkemGen.init(MLKEMKeyGenerationParameters(random, MLKEMParameters.ml_kem_768))
        val mlkemPair = mlkemGen.generateKeyPair()
        val mlkemPub = (mlkemPair.public as MLKEMPublicKeyParameters).encoded
        val mlkemPriv = (mlkemPair.private as MLKEMPrivateKeyParameters).encoded

        val xGen = X25519KeyPairGenerator()
        xGen.init(X25519KeyGenerationParameters(random))
        val xPair = xGen.generateKeyPair()
        val xPub = (xPair.public as X25519PublicKeyParameters).encoded
        val xPriv = (xPair.private as X25519PrivateKeyParameters).encoded

        return HybridKeyPair(
            mlkemPublic = mlkemPub,
            mlkemPrivate = mlkemPriv,
            x25519Public = xPub,
            x25519Private = xPriv
        )
    }

    /** Initiator encapsulates against responder's public hybrid bundle and derives the shared 256-bit AES session key. */
    fun initiate(
        responderMlkemPublic: ByteArray,
        responderX25519Public: ByteArray,
        pairingCode: String
    ): EncapsulationResult {
        val pubParams = MLKEMPublicKeyParameters(MLKEMParameters.ml_kem_768, responderMlkemPublic)
        val kemGen = MLKEMGenerator(random)
        val encap = kemGen.generateEncapsulated(pubParams)
        val pqSecret = encap.secret
        val pqCiphertext = encap.encapsulation

        val ephGen = X25519KeyPairGenerator()
        ephGen.init(X25519KeyGenerationParameters(random))
        val ephPair = ephGen.generateKeyPair()
        val ephPriv = ephPair.private as X25519PrivateKeyParameters
        val ephPub = (ephPair.public as X25519PublicKeyParameters).encoded

        val agreement = X25519Agreement()
        agreement.init(ephPriv)
        val xSecret = ByteArray(agreement.agreementSize)
        agreement.calculateAgreement(X25519PublicKeyParameters(responderX25519Public, 0), xSecret, 0)

        val sessionKey = deriveSessionKey(pqSecret, xSecret, pairingCode)
        return EncapsulationResult(pqCiphertext, ephPub, sessionKey)
    }

    /** Responder decapsulates ML-KEM ciphertext + X25519 ephemeral public key to derive the identical 256-bit session key. */
    fun complete(
        responderKeyPair: HybridKeyPair,
        mlkemCiphertext: ByteArray,
        initiatorX25519Public: ByteArray,
        pairingCode: String
    ): ByteArray {
        val privParams = MLKEMPrivateKeyParameters(MLKEMParameters.ml_kem_768, responderKeyPair.mlkemPrivate)
        val extractor = MLKEMExtractor(privParams)
        val pqSecret = extractor.extractSecret(mlkemCiphertext)

        val agreement = X25519Agreement()
        agreement.init(X25519PrivateKeyParameters(responderKeyPair.x25519Private, 0))
        val xSecret = ByteArray(agreement.agreementSize)
        agreement.calculateAgreement(X25519PublicKeyParameters(initiatorX25519Public, 0), xSecret, 0)

        return deriveSessionKey(pqSecret, xSecret, pairingCode)
    }

    private fun deriveSessionKey(pqSecret: ByteArray, xSecret: ByteArray, pairingCode: String): ByteArray {
        val codeBytes = CryptoUtils.normalizeCode(pairingCode).toByteArray(Charsets.UTF_8)
        val ikm = pqSecret + xSecret + codeBytes
        val hkdf = HKDFBytesGenerator(SHA256Digest())
        hkdf.init(
            HKDFParameters(
                ikm,
                PROTOCOL_TAG.toByteArray(Charsets.UTF_8),
                "session-aes-256-gcm".toByteArray(Charsets.UTF_8)
            )
        )
        return ByteArray(32).also { hkdf.generateBytes(it, 0, it.size) }
    }

    /** Encrypts plaintext bytes using a derived 256-bit hybrid session key with version-bound AAD. */
    fun encryptWithSessionKey(plain: ByteArray, sessionKey: ByteArray, aadVersion: Int = CallPayload.PROTOCOL_VERSION): ByteArray {
        val iv = ByteArray(IV_LEN).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(sessionKey, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD("$PROTOCOL_TAG:v$aadVersion".toByteArray(Charsets.UTF_8))
        return iv + cipher.doFinal(plain)
    }

    fun decryptWithSessionKey(blob: ByteArray, sessionKey: ByteArray, aadVersion: Int = CallPayload.PROTOCOL_VERSION): ByteArray? {
        return try {
            if (blob.size <= IV_LEN + 16) return null
            val iv = blob.copyOfRange(0, IV_LEN)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(sessionKey, "AES"), GCMParameterSpec(128, iv))
            cipher.updateAAD("$PROTOCOL_TAG:v$aadVersion".toByteArray(Charsets.UTF_8))
            cipher.doFinal(blob, IV_LEN, blob.size - IV_LEN)
        } catch (_: Exception) {
            null
        }
    }
}
