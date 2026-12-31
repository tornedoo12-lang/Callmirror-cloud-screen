package com.example.callmirror

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony

/** Forwards incoming SMS messages to paired receivers when the opt-in SMS Gateway is enabled. */
class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        if (!SmsGateway.isEnabled(context)) return
        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (messages.isNullOrEmpty()) return

        val sender = messages.firstOrNull()?.displayOriginatingAddress ?: "Unknown"
        val body = SmsGateway.truncateBody(messages.joinToString("") { it.displayMessageBody ?: "" })
        if (body.isBlank()) return

        val payload = CallPayload(
            status = CallPayload.STATUS_SMS_INCOMING,
            number = sender,
            title = "SMS",
            text = body
        )
        MessageDispatcher.enqueueAndSchedule(context.applicationContext, payload)
        AppLogger.i(context, "SmsGateway", "Forwarded incoming SMS (${body.length} chars)")
    }
}
