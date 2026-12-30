package com.example.callmirror

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores sensitive values encrypted with an Android Keystore AES-256-GCM key.
 * Never falls back silently to plaintext on failure.
 */
object SecurePrefs {
    private const val PREFS_NAME = "call_mirror_prefs"
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "callmirror_master_key"
    private const val ENC_KEY_PREFIX = "enc_"
    private const val ENC_BLOB_PREFIX = "ENCKS:"
    private const val IV_LEN = 12
    const val KEY_PAIRING_CODE = "cloud_pairing_code"
    const val KEY_PAIRING_SALT = "pairing_salt"

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    fun getPairingCode(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val encKey = ENC_KEY_PREFIX + KEY_PAIRING_CODE
        val encrypted = prefs.getString(encKey, null)
        if (!encrypted.isNullOrEmpty()) {
            val decrypted = decrypt(encrypted)
            if (decrypted != null) return decrypted
        }
        // Migrate legacy plaintext pairing code if present, then remove it immediately.
        val legacy = prefs.getString(KEY_PAIRING_CODE, "") ?: ""
        if (legacy.isNotEmpty()) {
            if (setPairingCode(context, legacy)) {
                prefs.edit().remove(KEY_PAIRING_CODE).apply()
            }
        }
        return legacy
    }

    /** Returns true only when encrypted with Android Keystore; never writes plaintext silently. */
    fun setPairingCode(context: Context, code: String): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val encKey = ENC_KEY_PREFIX + KEY_PAIRING_CODE
        val encrypted = encrypt(code) ?: return false
        prefs.edit()
            .putString(encKey, encrypted)
            .remove(KEY_PAIRING_CODE)
            .apply()
        return true
    }

    fun getPairingSalt(context: Context): String? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val enc = prefs.getString(ENC_KEY_PREFIX + KEY_PAIRING_SALT, null) ?: return null
        return decrypt(enc)
    }

    fun setPairingSalt(context: Context, salt: String): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val enc = encrypt(salt) ?: return false
        prefs.edit().putString(ENC_KEY_PREFIX + KEY_PAIRING_SALT, enc).apply()
        return true
    }

    /** Wraps ML-KEM-768 + X25519 private keys using Android Keystore AES-256-GCM (never plaintext). */
    fun savePqPrivateKeys(context: Context, mlkemPrivate: ByteArray, x25519Private: ByteArray): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val mlkB64 = Base64.encodeToString(mlkemPrivate, Base64.NO_WRAP)
        val xB64 = Base64.encodeToString(x25519Private, Base64.NO_WRAP)
        val encMlk = encrypt(mlkB64) ?: return false
        val encX = encrypt(xB64) ?: return false
        prefs.edit()
            .putString(ENC_KEY_PREFIX + "pq_mlkem_priv", encMlk)
            .putString(ENC_KEY_PREFIX + "pq_x25519_priv", encX)
            .apply()
        return true
    }

    fun loadPqPrivateKeys(context: Context): Pair<ByteArray, ByteArray>? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val encMlk = prefs.getString(ENC_KEY_PREFIX + "pq_mlkem_priv", null) ?: return null
        val encX = prefs.getString(ENC_KEY_PREFIX + "pq_x25519_priv", null) ?: return null
        val mlkB64 = decrypt(encMlk) ?: return null
        val xB64 = decrypt(encX) ?: return null
        return runCatching {
            Base64.decode(mlkB64, Base64.NO_WRAP) to Base64.decode(xB64, Base64.NO_WRAP)
        }.getOrNull()
    }

    /** Encrypts arbitrary local string (for OutboxDb / ArchiveDb at rest). */
    fun encryptString(plain: String): String? {
        val ct = encrypt(plain) ?: return null
        return ENC_BLOB_PREFIX + ct
    }

    /** Decrypts a string encrypted by encryptString(). Passes through non-prefixed legacy rows. */
    fun decryptString(stored: String): String? {
        if (!stored.startsWith(ENC_BLOB_PREFIX)) return stored
        return decrypt(stored.substring(ENC_BLOB_PREFIX.length))
    }

    private fun encrypt(plain: String): String? {
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val iv = cipher.iv
            val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            Base64.encodeToString(iv + ct, Base64.NO_WRAP)
        } catch (_: Exception) {
            null
        }
    }

    private fun decrypt(encoded: String): String? {
        return try {
            val data = Base64.decode(encoded, Base64.NO_WRAP)
            if (data.size <= IV_LEN + 16) return null
            val iv = data.copyOfRange(0, IV_LEN)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(data, IV_LEN, data.size - IV_LEN), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }
}
