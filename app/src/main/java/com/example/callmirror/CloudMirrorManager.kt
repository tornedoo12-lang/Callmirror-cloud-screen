package com.example.callmirror

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

/**
 * Cloud relay over ntfy.sh. Everything that goes through the relay is AES-256-GCM encrypted
 * and authenticated (see CryptoUtils). The relay topic is derived one-way from the pairing code,
 * so the relay never sees the code. Unencrypted / forged messages are dropped.
 */
class CloudMirrorManager(
    private val context: Context,
    private val onMessageReceived: ((CallPayload) -> Unit)? = null,
    private val onConnectionStateChanged: ((Boolean) -> Unit)? = null
) {

    private val client = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(15, TimeUnit.SECONDS)
        .build()

    private var webSocket: WebSocket? = null
    private var isConnected = false
    private var currentPairingCode: String? = null
    private var shouldKeepConnected = false
    private val scope = CoroutineScope(Dispatchers.IO)
    private var lastEventTimeSec: Long = 0L
    private val seenMessageIds = object : LinkedHashMap<String, Boolean>(256, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean = size > 512
    }

    private fun isDuplicateId(id: String): Boolean {
        if (id.isEmpty()) return false
        return synchronized(seenMessageIds) {
            if (seenMessageIds.containsKey(id)) true else {
                seenMessageIds[id] = true
                false
            }
        }
    }

    companion object {
        private const val TAG = "CloudMirrorManager"
        private const val NTFY_WS_BASE = "wss://ntfy.sh"
        private const val NTFY_HTTP_BASE = "https://ntfy.sh"

        private val postClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        /** Encrypts and publishes one message (blocking; call from a background thread). */
        fun publishOnce(
            pairingCode: String,
            payload: CallPayload,
            endpoint: CloudConfig.Endpoint = CloudConfig.Endpoint(
                CloudConfig.DEFAULT_HTTP_BASE, CloudConfig.DEFAULT_WS_BASE, "ntfy.sh", null
            )
        ): Boolean {
            if (!CryptoUtils.isStrongCode(pairingCode)) {
                Log.w(TAG, "Not sending to cloud: pairing code missing or too short")
                return false
            }
            val freshPayload = payload.copy(sentAt = System.currentTimeMillis())
            val isHandshake = freshPayload.status == CallPayload.STATUS_PQ_HELLO || freshPayload.status == CallPayload.STATUS_PQ_INIT
            val secure = PqSessionManager.encryptEnvelope(freshPayload.toJson(), pairingCode, forceLegacy = isHandshake) ?: return false
            return try {
                val reqBuilder = Request.Builder()
                    .url("${endpoint.httpBase}/${CryptoUtils.topicFor(pairingCode)}")
                    .post(secure.toRequestBody("text/plain; charset=utf-8".toMediaType()))
                endpoint.bearerToken?.let { reqBuilder.header("Authorization", "Bearer $it") }
                postClient.newCall(reqBuilder.build()).execute().use { it.isSuccessful }
            } catch (e: Exception) {
                Log.e(TAG, "Cloud publish error")
                false
            }
        }
    }

    fun connect(pairingCode: String) {
        if (!CryptoUtils.isStrongCode(pairingCode)) {
            Log.w(TAG, "Pairing code missing or too short, cloud disabled")
            return
        }

        currentPairingCode = pairingCode
        disconnect()
        shouldKeepConnected = true

        val endpoint = CloudConfig.resolve(context)
        val topic = CryptoUtils.topicFor(pairingCode)
        val sinceParam = if (lastEventTimeSec > 0L) lastEventTimeSec.toString() else "12h"
        val reqBuilder = Request.Builder().url("${endpoint.wsBase}/$topic/ws?since=$sinceParam")
        endpoint.bearerToken?.let { reqBuilder.header("Authorization", "Bearer $it") }

        webSocket = client.newWebSocket(reqBuilder.build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                isConnected = true
                reconnectAttempt = 0
                onConnectionStateChanged?.invoke(true)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val json = org.json.JSONObject(text)
                    if (json.optString("event") != "message") return
                    val msgId = json.optString("id", "")
                    if (isDuplicateId(msgId)) return
                    val eventTime = json.optLong("time", 0L)
                    if (eventTime > lastEventTimeSec) lastEventTimeSec = eventTime
                    val code = currentPairingCode ?: return
                    // Only authenticated + encrypted messages are accepted.
                    val plain = PqSessionManager.decryptEnvelope(json.optString("message"), code) ?: return
                    val payload = CallPayload.fromJson(plain) ?: return
                    onMessageReceived?.invoke(payload)
                } catch (e: Exception) {
                    // ignore malformed relay frames
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                isConnected = false
                onConnectionStateChanged?.invoke(false)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                isConnected = false
                onConnectionStateChanged?.invoke(false)
                reconnectIfNeeded()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                isConnected = false
                onConnectionStateChanged?.invoke(false)
                reconnectIfNeeded()
            }
        })
    }

    private var reconnectAttempt = 0

    private fun reconnectIfNeeded() {
        if (shouldKeepConnected && !currentPairingCode.isNullOrBlank()) {
            val delayMs = (2_000L shl reconnectAttempt.coerceAtMost(5)).coerceAtMost(60_000L)
            reconnectAttempt = (reconnectAttempt + 1).coerceAtMost(6)
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                if (shouldKeepConnected && !isConnected) {
                    currentPairingCode?.let { connect(it) }
                }
            }, delayMs)
        }
    }

    /** Fire-and-forget publish using the code given to connect(). */
    fun sendPayload(payload: CallPayload): Boolean {
        val code = currentPairingCode ?: return false
        if (!CryptoUtils.isStrongCode(code)) return false
        scope.launch { publishOnce(code, payload) }
        return true
    }

    fun disconnect() {
        shouldKeepConnected = false
        try {
            webSocket?.close(1000, "App disconnect")
        } catch (ignored: Exception) {}
        webSocket = null
        isConnected = false
        onConnectionStateChanged?.invoke(false)
    }
}
