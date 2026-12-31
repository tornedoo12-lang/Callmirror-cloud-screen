package com.example.callmirror

import org.json.JSONObject
import java.util.UUID

data class CallPayload(
    val status: String, // "ringing", "answered", "ended", "missed", "ping", "reject", "notification"
    val number: String? = null,
    val name: String? = null,
    val appName: String? = null,
    val title: String? = null,
    val text: String? = null,
    val callId: String? = null,
    val id: String = UUID.randomUUID().toString().replace("-", "").take(12),
    val version: Int = PROTOCOL_VERSION,
    val lat: Double? = null,
    val lon: Double? = null,
    val timestamp: Long = System.currentTimeMillis(),
    val sentAt: Long = timestamp
) {
    fun toJson(): String {
        val json = JSONObject()
        json.put("id", id)
        json.put("version", version)
        json.put("status", status)
        if (number != null) json.put("number", number)
        if (name != null) json.put("name", name)
        if (appName != null) json.put("appName", appName)
        if (title != null) json.put("title", title)
        if (text != null) json.put("text", text)
        if (callId != null) json.put("callId", callId)
        if (lat != null) json.put("lat", lat)
        if (lon != null) json.put("lon", lon)
        json.put("timestamp", timestamp)
        json.put("sentAt", sentAt)
        return json.toString()
    }

    companion object {
        const val PROTOCOL_VERSION = 2

        const val STATUS_RINGING = "ringing"
        const val STATUS_ANSWERED = "answered"
        const val STATUS_ENDED = "ended"
        const val STATUS_MISSED = "missed"
        const val STATUS_PING = "ping"
        const val STATUS_REJECT = "reject"
        const val STATUS_NOTIFICATION = "notification"
        const val STATUS_CHAT = "chat"
        const val STATUS_LOCATION = "location"
        const val STATUS_CMD_REQUEST_LOCATION = "cmd_request_location"
        const val STATUS_CMD_SET_GPS_TRACKING = "cmd_set_gps_tracking"
        const val STATUS_PQ_HELLO = "pq_hello"
        const val STATUS_PQ_INIT = "pq_init"
        const val STATUS_SMS_SEND = "sms_send"
        const val STATUS_SMS_INCOMING = "sms_incoming"

        fun fromJson(jsonStr: String): CallPayload? {
            return try {
                val json = JSONObject(jsonStr)
                val ts = json.optLong("timestamp", System.currentTimeMillis())
                CallPayload(
                    status = json.optString("status", STATUS_ENDED),
                    number = if (json.has("number")) json.getString("number") else null,
                    name = if (json.has("name")) json.getString("name") else null,
                    appName = if (json.has("appName")) json.getString("appName") else null,
                    title = if (json.has("title")) json.getString("title") else null,
                    text = if (json.has("text")) json.getString("text") else null,
                    callId = if (json.has("callId")) json.getString("callId") else null,
                    id = json.optString("id", UUID.randomUUID().toString().replace("-", "").take(12)),
                    version = json.optInt("version", 1),
                    lat = if (json.has("lat") && !json.isNull("lat")) json.getDouble("lat") else null,
                    lon = if (json.has("lon") && !json.isNull("lon")) json.getDouble("lon") else null,
                    timestamp = ts,
                    sentAt = json.optLong("sentAt", ts)
                )
            } catch (e: Exception) {
                null
            }
        }
    }
}
