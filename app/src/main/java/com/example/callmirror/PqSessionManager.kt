package com.example.callmirror

import android.content.Context
import java.util.Base64

/**
 * Manages live Post-Quantum Hybrid (ML-KEM-768 + X25519 + pairing code) session keys
 * and transparent `PQ1:` envelope encryption with backward-compatible fallback to `CryptoUtils`.
 */
object PqSessionManager {

    const val PQ_PREFIX = "PQ1:"
    private const val PREFS_NAME = "call_mirror_prefs"
    private const val PREF_SESSION_KEY = "pq_active_session_key_enc"
    private const val PREF_SESSION_TIME = "pq_active_session_time"
    private const val PREF_STRICT_MODE = "pq_strict_mode"
    private const val PREF_MLKEM_PUB = "pq_mlkem_pub_b64"
    private const val PREF_X25519_PUB = "pq_x25519_pub_b64"

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var activeSessionKey: ByteArray? = null

    @Volatile
    private var strictMode: Boolean = false

    @Volatile
    private var localKeyPair: PqKeyExchange.HybridKeyPair? = null

    fun init(context: Context) {
        appContext = context.applicationContext
        restoreSessionIfNeeded(context.applicationContext)
    }

    fun hasActiveSession(): Boolean = activeSessionKey != null

    fun isStrictMode(): Boolean = strictMode

    fun setSessionKeyForTest(key: ByteArray?) {
        activeSessionKey = key?.copyOf()
    }

    fun setStrictModeForTest(enabled: Boolean) {
        strictMode = enabled
    }

    fun clearSession(context: Context? = null) {
        activeSessionKey = null
        strictMode = false
        val ctx = context ?: appContext
        if (ctx != null) {
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(PREF_SESSION_KEY)
                .remove(PREF_SESSION_TIME)
                .putBoolean(PREF_STRICT_MODE, false)
                .apply()
        }
    }

    private fun loadOrCreateKeyPair(context: Context): PqKeyExchange.HybridKeyPair {
        localKeyPair?.let { return it }
        synchronized(this) {
            localKeyPair?.let { return it }
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val loadedPriv = SecurePrefs.loadPqPrivateKeys(context)
            val mlPubB64 = prefs.getString(PREF_MLKEM_PUB, null)
            val xPubB64 = prefs.getString(PREF_X25519_PUB, null)
            if (loadedPriv != null && mlPubB64 != null && xPubB64 != null) {
                val pair = PqKeyExchange.HybridKeyPair(
                    mlkemPublic = Base64.getDecoder().decode(mlPubB64),
                    mlkemPrivate = loadedPriv.first,
                    x25519Public = Base64.getDecoder().decode(xPubB64),
                    x25519Private = loadedPriv.second
                )
                localKeyPair = pair
                return pair
            }
            val generated = PqKeyExchange.generateKeyPair()
            SecurePrefs.savePqPrivateKeys(context, generated.mlkemPrivate, generated.x25519Private)
            val enc = Base64.getEncoder()
            prefs.edit()
                .putString(PREF_MLKEM_PUB, enc.encodeToString(generated.mlkemPublic))
                .putString(PREF_X25519_PUB, enc.encodeToString(generated.x25519Public))
                .apply()
            localKeyPair = generated
            return generated
        }
    }

    fun restoreSessionIfNeeded(context: Context) {
        if (appContext == null) appContext = context.applicationContext
        if (activeSessionKey != null) return
        try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            strictMode = prefs.getBoolean(PREF_STRICT_MODE, false)
            val enc = prefs.getString(PREF_SESSION_KEY, null) ?: return
            val b64 = SecurePrefs.decryptString(enc) ?: return
            val key = Base64.getDecoder().decode(b64)
            if (key.size == 32) {
                activeSessionKey = key
            }
        } catch (_: Exception) {
        }
    }

    private fun persistSessionKey(context: Context, key: ByteArray) {
        activeSessionKey = key.copyOf()
        strictMode = true
        try {
            val b64 = Base64.getEncoder().encodeToString(key)
            val enc = SecurePrefs.encryptString(b64)
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(PREF_SESSION_KEY, enc)
                .putLong(PREF_SESSION_TIME, System.currentTimeMillis())
                .putBoolean(PREF_STRICT_MODE, true)
                .apply()
        } catch (_: Exception) {
        }
    }

    /** Creates a public hybrid key bundle payload to initiate PQ handshake. */
    fun createHelloPayload(context: Context): CallPayload {
        val kp = loadOrCreateKeyPair(context)
        val enc = Base64.getEncoder()
        return CallPayload(
            status = CallPayload.STATUS_PQ_HELLO,
            text = enc.encodeToString(kp.mlkemPublic),
            title = enc.encodeToString(kp.x25519Public)
        )
    }

    /**
     * Initiator processes responder's `STATUS_PQ_HELLO`, derives and stores the shared session key,
     * and returns `STATUS_PQ_INIT` payload to send back.
     */
    fun handleHelloPayload(context: Context, payload: CallPayload, pairingCode: String): CallPayload? {
        return try {
            val mlPub = Base64.getDecoder().decode(payload.text ?: return null)
            val xPub = Base64.getDecoder().decode(payload.title ?: return null)
            val encap = PqKeyExchange.initiate(mlPub, xPub, pairingCode)
            persistSessionKey(context, encap.sessionKey)
            val enc = Base64.getEncoder()
            CallPayload(
                status = CallPayload.STATUS_PQ_INIT,
                text = enc.encodeToString(encap.mlkemCiphertext),
                title = enc.encodeToString(encap.initiatorX25519Public)
            )
        } catch (_: Exception) {
            null
        }
    }

    /** Responder processes initiator's `STATUS_PQ_INIT` and derives the identical session key. */
    fun handleInitPayload(context: Context, payload: CallPayload, pairingCode: String): Boolean {
        return try {
            val kp = loadOrCreateKeyPair(context)
            val ct = Base64.getDecoder().decode(payload.text ?: return false)
            val ephX = Base64.getDecoder().decode(payload.title ?: return false)
            val key = PqKeyExchange.complete(kp, ct, ephX, pairingCode)
            persistSessionKey(context, key)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Encrypts plaintext using the active hybrid PQ session key when available (`PQ1:<base64>`).
     * If Strict PQ mode is enabled (after first successful handshake), refuses silent downgrade to legacy ENC2.
     * Handshake control messages (`forceLegacy = true`) use pairing-code AES-GCM so peers can (re)establish PQ.
     */
    fun encryptEnvelope(plainJson: String, pairingCode: String, forceLegacy: Boolean = false): String? {
        appContext?.let { restoreSessionIfNeeded(it) }
        val key = if (forceLegacy) null else activeSessionKey
        if (key != null) {
            val blob = PqKeyExchange.encryptWithSessionKey(plainJson.toByteArray(Charsets.UTF_8), key)
            return PQ_PREFIX + Base64.getEncoder().encodeToString(blob)
        }
        if (!forceLegacy && strictMode) {
            return null // Refuse silent downgrade after PQ session was established
        }
        return CryptoUtils.encrypt(plainJson, pairingCode)
    }

    private const val MAX_AGE_MS = 10 * 60 * 1000L

    fun decryptEnvelope(wireText: String, pairingCode: String, nowMs: Long = System.currentTimeMillis()): String? {
        appContext?.let { restoreSessionIfNeeded(it) }
        if (wireText.startsWith(PQ_PREFIX)) {
            val key = activeSessionKey ?: return null
            return try {
                val blob = Base64.getDecoder().decode(wireText.removePrefix(PQ_PREFIX))
                val plain = PqKeyExchange.decryptWithSessionKey(blob, key) ?: return null
                val text = String(plain, Charsets.UTF_8)
                val obj = org.json.JSONObject(text)
                val freshnessTs = if (obj.has("sentAt")) obj.optLong("sentAt", 0L) else obj.optLong("timestamp", 0L)
                if (kotlin.math.abs(nowMs - freshnessTs) > MAX_AGE_MS) {
                    return null // Reject stale PQ1 frame
                }
                text
            } catch (_: Exception) {
                null
            }
        }
        val legacyPlain = CryptoUtils.decrypt(wireText, pairingCode) ?: return null
        if (strictMode) {
            val status = CallPayload.fromJson(legacyPlain)?.status
            val isHandshake = status == CallPayload.STATUS_PQ_HELLO || status == CallPayload.STATUS_PQ_INIT
            if (!isHandshake) return null // Reject non-handshake legacy messages in strict PQ mode
        }
        return legacyPlain
    }

    private val BINARY_PQ_MAGIC = byteArrayOf('P'.code.toByte(), 'Q'.code.toByte(), 'B'.code.toByte(), '1'.code.toByte())

    /** Short stable fingerprint of this device's hybrid PQ public key bundle for QR confirmation binding. */
    fun localPublicKeyTag(context: Context): String {
        val kp = loadOrCreateKeyPair(context)
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(kp.mlkemPublic + kp.x25519Public)
        return digest.take(4).joinToString("") { "%02X".format(it) }
    }

    /** Encrypts binary payloads (screen frames) under active hybrid PQ session key with strict-mode downgrade refusal. */
    fun encryptBinaryEnvelope(plain: ByteArray, pairingCode: String): ByteArray? {
        appContext?.let { restoreSessionIfNeeded(it) }
        val key = activeSessionKey
        if (key != null) {
            val ct = PqKeyExchange.encryptWithSessionKey(plain, key)
            return BINARY_PQ_MAGIC + ct
        }
        if (strictMode) {
            return null // Refuse silent downgrade for screen frames after PQ session was established
        }
        return CryptoUtils.encryptBytes(plain, pairingCode)
    }

    fun decryptBinaryEnvelope(blob: ByteArray, pairingCode: String): ByteArray? {
        appContext?.let { restoreSessionIfNeeded(it) }
        val hasMagic = blob.size > BINARY_PQ_MAGIC.size &&
            BINARY_PQ_MAGIC.indices.all { blob[it] == BINARY_PQ_MAGIC[it] }
        if (hasMagic) {
            val key = activeSessionKey ?: return null
            val body = blob.copyOfRange(BINARY_PQ_MAGIC.size, blob.size)
            return PqKeyExchange.decryptWithSessionKey(body, key)
        }
        if (strictMode) {
            return null // Reject legacy pairing-code screen frames in strict PQ mode
        }
        return CryptoUtils.decryptBytes(blob, pairingCode)
    }
}
