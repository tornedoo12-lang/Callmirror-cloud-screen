package com.example.callmirror

import android.content.Context

/**
 * Resolves the cloud relay server (defaults to public https://ntfy.sh).
 * Custom self-hosted ntfy servers are supported, HTTPS/WSS only (no plaintext HTTP).
 */
object CloudConfig {
    const val DEFAULT_HTTP_BASE = "https://ntfy.sh"
    const val DEFAULT_WS_BASE = "wss://ntfy.sh"
    const val PREFS_KEY_URL = "custom_ntfy_url"
    const val PREFS_KEY_TOKEN = "custom_ntfy_token"

    data class Endpoint(val httpBase: String, val wsBase: String, val host: String, val bearerToken: String?)

    fun normalizeHttpsBase(raw: String?): String? {
        val trimmed = raw?.trim()?.trimEnd('/') ?: return null
        if (trimmed.isEmpty()) return null
        if (!trimmed.startsWith("https://", ignoreCase = true)) return null
        val hostPart = trimmed.substringAfter("://").substringBefore('/').substringBefore(':')
        if (hostPart.isBlank() || hostPart.contains(' ')) return null
        return trimmed
    }

    fun toWsBase(httpBase: String): String =
        if (httpBase.startsWith("https://", ignoreCase = true)) "wss://" + httpBase.substring(8)
        else DEFAULT_WS_BASE

    fun extractHost(httpBase: String): String =
        httpBase.substringAfter("://").substringBefore('/').substringBefore(':').lowercase()

    fun resolve(context: Context): Endpoint {
        val prefs = context.getSharedPreferences("call_mirror_prefs", Context.MODE_PRIVATE)
        val rawUrl = prefs.getString(PREFS_KEY_URL, null)
        val httpBase = normalizeHttpsBase(rawUrl) ?: DEFAULT_HTTP_BASE
        val wsBase = toWsBase(httpBase)
        val host = extractHost(httpBase)
        val rawToken = prefs.getString(PREFS_KEY_TOKEN, null)
        val token = rawToken?.let { SecurePrefs.decryptString(it) }?.takeIf { it.isNotBlank() }
        return Endpoint(httpBase, wsBase, host, token)
    }

    fun saveCustomServer(context: Context, url: String, token: String): Boolean {
        val prefs = context.getSharedPreferences("call_mirror_prefs", Context.MODE_PRIVATE)
        val cleanUrl = url.trim().trimEnd('/')
        if (cleanUrl.isNotEmpty() && normalizeHttpsBase(cleanUrl) == null) {
            return false // Reject non-HTTPS URLs
        }
        val editor = prefs.edit()
        if (cleanUrl.isEmpty()) {
            editor.remove(PREFS_KEY_URL)
        } else {
            editor.putString(PREFS_KEY_URL, cleanUrl)
        }
        val cleanToken = token.trim()
        if (cleanToken.isEmpty()) {
            editor.remove(PREFS_KEY_TOKEN)
        } else {
            val enc = SecurePrefs.encryptString(cleanToken) ?: return false
            editor.putString(PREFS_KEY_TOKEN, enc)
        }
        editor.apply()
        return true
    }
}
