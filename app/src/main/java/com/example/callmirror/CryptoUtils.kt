package com.example.callmirror

import android.util.Log
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Authenticated encryption for every message (local Wi-Fi/Hotspot AND cloud).
 *
 *  - Key: PBKDF2-HMAC-SHA256 (150k iterations) derived from the pairing code.
 *  - Cipher: AES-256-GCM with a fresh random 96-bit IV for every message
 *    (GCM also authenticates the message, so forged/modified data is rejected).
 *  - Replay protection: timestamp window + duplicate-IV rejection.
 *  - The cloud topic name is derived separately, so the code itself is never sent anywhere.
 *  - Messages that are not encrypted/authenticated are always rejected.
 */
object CryptoUtils {

    private const val TAG = "CryptoUtils"
    private const val PREFIX = "ENC2:"
    private const val ITERATIONS = 150_000
    private const val SALT = "callmirror.v2.pairing.salt"
    private val AAD = "callmirror-v2".toByteArray(Charsets.UTF_8)
    private const val IV_LEN = 12
    private const val MAX_AGE_MS = 10 * 60 * 1000L
    const val MIN_CODE_LENGTH = 12
    private const val MIN_DISTINCT_CHARS = 4

    private class Keys(val aesKey: SecretKeySpec, val topic: String, val screenTopic: String)

    private val keyCache = ConcurrentHashMap<String, Keys>()
    private val secureRandom = SecureRandom()

    // ---- Replay guard: remembers recently seen IVs ----
    private val seenIvs = object : LinkedHashMap<String, Long>(256, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean = size > 512
    }

    private fun isReplay(ivB64: String): Boolean = synchronized(seenIvs) {
        if (seenIvs.containsKey(ivB64)) true else {
            seenIvs[ivB64] = System.currentTimeMillis()
            false
        }
    }

    internal fun clearReplayCacheForTesting() = synchronized(seenIvs) { seenIvs.clear() }

    /** Normalizes user input so both phones always derive the same key. */
    fun normalizeCode(code: String): String =
        code.trim().filter { it.isLetterOrDigit() }.lowercase()

    fun isStrongCode(code: String): Boolean {
        val clean = normalizeCode(code)
        return clean.length >= MIN_CODE_LENGTH && clean.toSet().size >= MIN_DISTINCT_CHARS
    }

    /** 20 random characters (~100 bits), formatted XXXXX-XXXXX-XXXXX-XXXXX. */
    fun generateStrongCode(): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" // no look-alike chars
        val raw = (1..20).map { alphabet[secureRandom.nextInt(alphabet.length)] }.joinToString("")
        return raw.chunked(5).joinToString("-")
    }

    private fun keysFor(code: String, salt: String = SALT): Keys {
        val clean = normalizeCode(code)
        val cacheKey = "$salt|$clean"
        return keyCache.getOrPut(cacheKey) {
            val spec = PBEKeySpec(clean.toCharArray(), salt.toByteArray(Charsets.UTF_8), ITERATIONS, 512)
            val derived = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            val aes = SecretKeySpec(derived.copyOfRange(0, 32), "AES")
            val topicBytes = derived.copyOfRange(32, 48)
            val topic = topicBytes.joinToString("") { "%02x".format(it) }
            val screen = MessageDigest.getInstance("SHA-256")
                .digest("screen".toByteArray(Charsets.UTF_8) + topicBytes)
                .copyOfRange(0, 16)
                .joinToString("") { "%02x".format(it) }
            Keys(aes, "cm2_$topic", "cs2_$screen")
        }
    }

    /** Generates a 16-byte random hex salt for per-pairing key derivation. */
    fun generateSalt(): String {
        val bytes = ByteArray(16).also { secureRandom.nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /** Creates an HMAC-style key confirmation proof over a nonce so wrong keys are distinguished from offline networks. */
    fun createHandshake(code: String, nonce: String, salt: String = SALT): String {
        val keyBytes = keysFor(code, salt).aesKey.encoded
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(keyBytes, "HmacSHA256"))
        val digest = mac.doFinal("callmirror-handshake:$nonce".toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(digest)
    }

    fun verifyHandshake(code: String, nonce: String, proof: String, salt: String = SALT): Boolean {
        return try {
            val expected = createHandshake(code, nonce, salt).toByteArray(Charsets.UTF_8)
            val actual = proof.toByteArray(Charsets.UTF_8)
            MessageDigest.isEqual(expected, actual)
        } catch (_: Exception) {
            false
        }
    }

    /** Cloud topic name (derived one-way; does not reveal the pairing code). */
    fun topicFor(code: String): String = keysFor(code).topic

    /** Separate cloud topic used only for screen snapshots. */
    fun screenTopicFor(code: String): String = keysFor(code).screenTopic

    /** Returns null on failure — callers must NOT send anything unencrypted. */
    fun encrypt(plainText: String, code: String): String? {
        return try {
            val keys = keysFor(code)
            val iv = ByteArray(IV_LEN).also { secureRandom.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, keys.aesKey, GCMParameterSpec(128, iv))
            cipher.updateAAD(AAD)
            val ct = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            PREFIX + Base64.getEncoder().encodeToString(iv + ct)
        } catch (e: Exception) {
            Log.e(TAG, "Encryption failed")
            null
        }
    }

    private val FRAME_AAD = "callmirror-v2-frame".toByteArray(Charsets.UTF_8)

    /** Binary AES-256-GCM (used for screen frames). Output = IV(12) + ciphertext+tag. */
    fun encryptBytes(data: ByteArray, code: String): ByteArray? {
        return try {
            val keys = keysFor(code)
            val iv = ByteArray(IV_LEN).also { secureRandom.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, keys.aesKey, GCMParameterSpec(128, iv))
            cipher.updateAAD(FRAME_AAD)
            iv + cipher.doFinal(data)
        } catch (e: Exception) {
            null
        }
    }

    fun decryptBytes(data: ByteArray, code: String): ByteArray? {
        return try {
            if (data.size <= IV_LEN + 16) return null
            val iv = data.copyOfRange(0, IV_LEN)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, keysFor(code).aesKey, GCMParameterSpec(128, iv))
            cipher.updateAAD(FRAME_AAD)
            cipher.doFinal(data, IV_LEN, data.size - IV_LEN)
        } catch (e: Exception) {
            null
        }
    }

    /** Returns null when the message is not encrypted, tampered, wrong key, replayed or too old. */
    fun decrypt(message: String, code: String): String? {
        if (!message.startsWith(PREFIX)) return null // reject unencrypted messages
        return try {
            val data = Base64.getDecoder().decode(message.substring(PREFIX.length))
            if (data.size <= IV_LEN + 16) return null
            val iv = data.copyOfRange(0, IV_LEN)
            val ivKey = Base64.getEncoder().encodeToString(iv)

            val keys = keysFor(code)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, keys.aesKey, GCMParameterSpec(128, iv))
            cipher.updateAAD(AAD)
            val plain = String(cipher.doFinal(data, IV_LEN, data.size - IV_LEN), Charsets.UTF_8)

            // Authentic. Now check freshness (prefer sentAt refreshed on retry, fallback to event timestamp) / replay.
            val obj = org.json.JSONObject(plain)
            val freshnessTs = if (obj.has("sentAt")) obj.optLong("sentAt", 0L) else obj.optLong("timestamp", 0L)
            if (Math.abs(System.currentTimeMillis() - freshnessTs) > MAX_AGE_MS) {
                Log.w(TAG, "Rejected stale message")
                return null
            }
            if (isReplay(ivKey)) {
                Log.w(TAG, "Rejected replayed message")
                return null
            }
            plain
        } catch (e: Exception) {
            Log.w(TAG, "Rejected invalid message")
            null
        }
    }
}
