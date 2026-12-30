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
    const val DEFAULT_TTL_MS = 5 * 60 * 1000L

    data class PairingData(
        val code: String,
        val ip: String?,
        val port: Int,
        val expiresAtMs: Long
    ) {
        fun shortConfirmCode(): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(CryptoUtils.normalizeCode(code).toByteArray(Charsets.UTF_8))
            return digest.take(3).joinToString("") { "%02X".format(it) }
        }
    }

    fun encode(
        code: String,
        ip: String?,
        port: Int = 8080,
        nowMs: Long = System.currentTimeMillis(),
        ttlMs: Long = DEFAULT_TTL_MS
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
        return "$SCHEME://$HOST?${params.joinToString("&")}"
    }

    fun decode(raw: String, nowMs: Long = System.currentTimeMillis()): PairingData? {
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
            if (nowMs > exp) return null
            val port = map["port"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: 8080
            val ip = map["ip"]?.trim()?.takeIf { it.isNotEmpty() }

            PairingData(code = code, ip = ip, port = port, expiresAtMs = exp)
        } catch (_: Exception) {
            null
        }
    }

    private fun urlEnc(s: String): String = URLEncoder.encode(s, "UTF-8")
    private fun urlDec(s: String): String = URLDecoder.decode(s, "UTF-8")
}
