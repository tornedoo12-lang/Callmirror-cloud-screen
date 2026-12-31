package com.example.callmirror

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SmsManager
import androidx.core.content.ContextCompat

/**
 * Opt-in SMS Gateway helper for sending/forwarding SMS via the SIM phone (Transmitter).
 * Gated by both `sms_gateway_enabled` preference and runtime SMS permissions.
 */
object SmsGateway {

    const val PREF_SMS_GATEWAY_ENABLED = "sms_gateway_enabled"
    const val MAX_BODY_LEN = 1000

    fun isValidPhoneNumber(number: String?): Boolean {
        if (number.isNullOrBlank()) return false
        val cleaned = number.trim().replace(" ", "").replace("-", "")
        return cleaned.matches(Regex("^\\+?[0-9]{5,18}$"))
    }

    fun truncateBody(body: String?): String {
        val text = body.orEmpty().trim()
        return if (text.length <= MAX_BODY_LEN) text else text.take(MAX_BODY_LEN)
    }

    fun isEnabled(context: Context): Boolean {
        return context.getSharedPreferences("call_mirror_prefs", Context.MODE_PRIVATE)
            .getBoolean(PREF_SMS_GATEWAY_ENABLED, false)
    }

    fun hasSendPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun sendSms(context: Context, phoneNumber: String?, message: String?): Boolean {
        if (!isEnabled(context)) {
            AppLogger.i(context, "SmsGateway", "Ignored send request: gateway disabled")
            return false
        }
        if (!hasSendPermission(context)) {
            AppLogger.w(context, "SmsGateway", "Missing SEND_SMS permission")
            return false
        }
        val to = phoneNumber?.trim().orEmpty()
        val body = truncateBody(message)
        if (!isValidPhoneNumber(to) || body.isBlank()) {
            AppLogger.w(context, "SmsGateway", "Invalid SMS payload")
            return false
        }
        return try {
            @Suppress("DEPRECATION")
            val manager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(SmsManager::class.java)
            } else {
                SmsManager.getDefault()
            } ?: return false
            val parts = manager.divideMessage(body)
            if (parts.size > 1) {
                manager.sendMultipartTextMessage(to, null, parts, null, null)
            } else {
                manager.sendTextMessage(to, null, body, null, null)
            }
            AppLogger.i(context, "SmsGateway", "Dispatched SMS (${parts.size} part(s))")
            true
        } catch (e: Exception) {
            AppLogger.w(context, "SmsGateway", "SMS send failed: ${e.message}")
            false
        }
    }
}
