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
 * Stores sensitive values (like the pairing code) encrypted with an Android Keystore
 * AES-256-GCM key instead of plaintext SharedPreferences. Automatically migrates
 * legacy plaintext values on first read.
 */
object SecurePrefs {
    private const val PREFS_NAME = "call_mirror_prefs"
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "callmirror_master_key"
    private const val ENC_KEY_PREFIX = "enc_"
    private const val IV_LEN = 12
    const val KEY_PAIRING_CODE = "cloud_pairing_code"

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
        // Migrate legacy plaintext pairing code if present
        val legacy = prefs.getString(KEY_PAIRING_CODE, "") ?: ""
        if (legacy.isNotEmpty()) {
            setPairingCode(context, legacy)
            prefs.edit().remove(KEY_PAIRING_CODE).apply()
        }
        return legacy
    }

    fun setPairingCode(context: Context, code: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val encKey = ENC_KEY_PREFIX + KEY_PAIRING_CODE
        val encrypted = encrypt(code)
        if (encrypted != null) {
            prefs.edit()
                .putString(encKey, encrypted)
                .remove(KEY_PAIRING_CODE)
                .apply()
        } else {
            // Fallback only if Keystore is unavailable on a broken device
            prefs.edit().putString(KEY_PAIRING_CODE, code).apply()
        }
    }

    private fun encrypt(plain: String): String? = try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        Base64.encodeToString(iv + ct, Base64.NO_WRAP)
    } catch (_: Exception) {
        null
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
