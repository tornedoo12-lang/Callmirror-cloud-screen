package com.example.callmirror

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * Encodes and parses QR pairing URIs:
 *   callmirror://pair?code=<CODE>&ip=<IP>&port=<PORT>&exp=<EPOCH_MS>
 * Pure Kotlin (no Android framework dependencies) so it runs directly on JVM unit tests.
 */
object QrPairingCodec {
    const val SCHEME = "callmirror"
    const val HOST = "pair"
    const val DEFAULT_TTL_MS = 10 * 60 * 1000L
    const val DEFAULT_CLOCK_SKEW_MS = 0L

    private val pairingLock = Any()
    private val consumedNonces = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    @Volatile private var noncePersister: ((String) -> Unit)? = null
    @Volatile private var nonceLoader: (() -> Set<String>)? = null

    fun configureNoncePersistence(load: () -> Set<String>, save: (String) -> Unit) {
        synchronized(pairingLock) {
            nonceLoader = load
            noncePersister = save
            runCatching { consumedNonces.addAll(load()) }
        }
    }

    /**
     * Persists [nonce] durably BEFORE recording it in memory.
     * Synchronous disk commit() under [pairingLock] is intentional because QR pairing is rare.
     * Any exception thrown by the configured [noncePersister] propagates to the caller so
     * callers can fail/retry pairing instead of silently allowing replay after restart.
     */
    fun markConsumed(nonce: String?) {
        if (!nonce.isNullOrBlank()) {
            synchronized(pairingLock) {
                noncePersister?.invoke(nonce)
                consumedNonces.add(nonce)
            }
        }
    }

    fun isConsumed(nonce: String?): Boolean {
        if (nonce.isNullOrBlank()) return false
        synchronized(pairingLock) {
            if (consumedNonces.contains(nonce)) return true
            val persisted = runCatching { nonceLoader?.invoke()?.contains(nonce) == true }.getOrDefault(false)
            if (persisted) consumedNonces.add(nonce)
            return persisted
        }
    }

    fun clearConsumedForTest() {
        synchronized(pairingLock) {
            consumedNonces.clear()
            nonceLoader = null
            noncePersister = null
        }
    }

    data class PairingData(
        val code: String,
        val ip: String?,
        val port: Int,
        val expiresAtMs: Long,
        val nonce: String? = null,
        val keyTag: String? = null
    ) {
        fun shortConfirmCode(peerKeyTag: String? = keyTag): String {
            val input = if (peerKeyTag.isNullOrBlank()) {
                CryptoUtils.normalizeCode(code)
            } else {
                "${CryptoUtils.normalizeCode(code)}:${peerKeyTag.trim()}"
            }
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(input.toByteArray(Charsets.UTF_8))
            return digest.take(3).joinToString("") { "%02X".format(it) }
        }
    }

    fun encode(
        code: String,
        ip: String?,
        port: Int = 8080,
        nowMs: Long = System.currentTimeMillis(),
        ttlMs: Long = DEFAULT_TTL_MS,
        nonce: String? = java.util.UUID.randomUUID().toString().replace("-", "").take(12),
        keyTag: String? = null
    ): String {
        require(CryptoUtils.isStrongCode(code)) { "Pairing code is not strong enough" }
        val exp = nowMs + ttlMs
        val params = mutableListOf(
            "code=${urlEnc(code.trim())}",
            "port=$port",
            "exp=$exp"
        )
        if (!ip.isNullOrBlank()) {
            params.add("ip=${urlEnc(ip.trim())}")
        }
        if (!nonce.isNullOrBlank()) {
            params.add("n=${urlEnc(nonce.trim())}")
        }
        if (!keyTag.isNullOrBlank()) {
            params.add("k=${urlEnc(keyTag.trim())}")
        }
        return "$SCHEME://$HOST?${params.joinToString("&")}"
    }

    fun decode(
        raw: String,
        nowMs: Long = System.currentTimeMillis(),
        clockSkewMs: Long = DEFAULT_CLOCK_SKEW_MS
    ): PairingData? {
        return try {
            val uri = URI(raw.trim())
            if (uri.scheme != SCHEME || uri.host != HOST) return null
            val query = uri.rawQuery ?: return null
            val map = query.split("&").mapNotNull { part ->
                val idx = part.indexOf('=')
                if (idx <= 0) null
                else urlDec(part.substring(0, idx)) to urlDec(part.substring(idx + 1))
            }.toMap()

            val code = map["code"]?.trim() ?: return null
            if (!CryptoUtils.isStrongCode(code)) return null
            val exp = map["exp"]?.toLongOrNull() ?: return null
            if (nowMs > exp + clockSkewMs) return null
            val nonce = map["n"]?.trim()?.takeIf { it.isNotEmpty() }
            if (isConsumed(nonce)) return null
            val keyTag = map["k"]?.trim()?.takeIf { it.isNotEmpty() }
            val port = map["port"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: 8080
            val ip = map["ip"]?.trim()?.takeIf { it.isNotEmpty() }

            PairingData(code = code, ip = ip, port = port, expiresAtMs = exp, nonce = nonce, keyTag = keyTag)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Enforces that the user-entered 6-char confirm code matches the QR's keyTag-bound code
     * BEFORE running [onAccept], and consumes [parsed.nonce] only after [onAccept] succeeds.
     * Returns false without consuming the nonce or invoking [onAccept] on mismatch or replay.
     */
    fun verifyAndConsume(
        parsed: PairingData,
        userEnteredCode: String,
        onAccept: () -> Unit
    ): Boolean {
        synchronized(pairingLock) {
            if (isConsumed(parsed.nonce)) return false
            val expected = parsed.shortConfirmCode(parsed.keyTag).trim().uppercase()
            val entered = userEnteredCode.trim().uppercase().replace("-", "").replace(" ", "")
            if (entered != expected) return false
            onAccept()
            markConsumed(parsed.nonce)
            return true
        }
    }

    private fun urlEnc(s: String): String = URLEncoder.encode(s, "UTF-8")
    private fun urlDec(s: String): String = URLDecoder.decode(s, "UTF-8")
}
