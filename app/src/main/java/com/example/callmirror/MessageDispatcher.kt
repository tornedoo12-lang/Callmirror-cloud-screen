package com.example.callmirror

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.util.concurrent.TimeUnit

/**
 * Single unified delivery path used by CallStateReceiver, TransmitterService,
 * AppNotificationListener, and OutboxWorker.
 * - Persists encrypted event in OutboxDb first.
 * - Tracks `deliveredLocal` (explicit device ACK) separately from `acceptedCloud` (relay HTTP 2xx).
 * - Uses single-source-of-truth scheduling from OutboxDb.nextScheduledDelayMs().
 */
object MessageDispatcher {

    private const val TAG = "Dispatch"
    private const val WORK_NAME = "callmirror_outbox_flush"

    data class DeliveryResult(
        val deliveredLocal: Boolean,
        val acceptedCloud: Boolean
    ) {
        val anySuccess: Boolean get() = deliveredLocal || acceptedCloud
    }

    fun parseTargetIps(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        return raw.split("[,;\\s]+".toRegex())
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .take(4)
    }

    /** Fast non-blocking enqueue for BroadcastReceivers so they never stall waiting on HTTP/TCP. */
    fun enqueueAndSchedule(context: Context, payload: CallPayload) {
        val db = OutboxDb.get(context)
        if (!db.enqueue(payload)) {
            AppLogger.e(context, TAG, "Failed to enqueue ${payload.status} (Keystore unavailable)")
            return
        }
        AppLogger.i(context, TAG, "Enqueued ${payload.status} (${payload.id})")
        scheduleFlush(context, delayMs = 0L)
    }

    /** Pure decision helper: returns the retry delay to schedule (or null if no retry is needed). */
    fun nextRetryDelayToSchedule(deliveredLocal: Boolean, nextDelayMs: Long?): Long? {
        if (deliveredLocal) return null
        return nextDelayMs
    }

    suspend fun dispatchNow(context: Context, payload: CallPayload): DeliveryResult {
        val db = OutboxDb.get(context)
        if (!db.enqueue(payload)) {
            AppLogger.e(context, TAG, "Failed to enqueue ${payload.status} (Keystore unavailable)")
            return DeliveryResult(deliveredLocal = false, acceptedCloud = false)
        }
        val res = attemptSend(context, payload)
        db.recordDeliveryResult(payload.id, res.deliveredLocal, res.acceptedCloud, attemptsSoFar = 0)
        val retryDelay = nextRetryDelayToSchedule(res.deliveredLocal, db.nextScheduledDelayMs())
        when {
            res.deliveredLocal -> AppLogger.i(context, TAG, "Delivered LOCAL ${payload.status} (${payload.id})")
            res.acceptedCloud -> {
                AppLogger.i(context, TAG, "Accepted CLOUD ${payload.status} (${payload.id}); scheduling local retry")
                scheduleFlush(context, retryDelay ?: 15_000L)
            }
            else -> {
                AppLogger.w(context, TAG, "Queued ${payload.status} (${payload.id}) for retry")
                scheduleFlush(context, retryDelay ?: 15_000L)
            }
        }
        return res
    }

    suspend fun attemptSend(context: Context, payload: CallPayload): DeliveryResult {
        val prefs = context.getSharedPreferences("call_mirror_prefs", Context.MODE_PRIVATE)
        val receiverIp = prefs.getString("receiver_ip", "") ?: ""
        val receiverPort = prefs.getInt("receiver_port", 8080)
        val pairingCode = SecurePrefs.getPairingCode(context)
        val cloudEnabled = prefs.getBoolean("enable_cloud_transmit", true)
        val targetIps = parseTargetIps(receiverIp)

        if (pairingCode.isBlank() || (targetIps.isEmpty() && !cloudEnabled)) {
            return DeliveryResult(deliveredLocal = false, acceptedCloud = false)
        }

        return coroutineScope {
            val localDeferreds = targetIps.map { ip ->
                async { SecureTransport.send(ip, receiverPort, payload, pairingCode, 3000) }
            }
            val cloudDeferred = if (cloudEnabled) {
                val endpoint = CloudConfig.resolve(context)
                async { CloudMirrorManager.publishOnce(pairingCode, payload, endpoint) }
            } else null

            val localOk = localDeferreds.any { it.await() }
            val cloudOk = cloudDeferred?.await() ?: false
            DeliveryResult(deliveredLocal = localOk, acceptedCloud = cloudOk)
        }
    }

    fun scheduleFlush(context: Context, delayMs: Long = 15_000L) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val builder = OneTimeWorkRequestBuilder<OutboxWorker>()
            .setConstraints(constraints)
        if (delayMs <= 0L) {
            builder.setExpedited(androidx.work.OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        } else {
            builder.setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
        }
        WorkManager.getInstance(context.applicationContext)
            .enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, builder.build())
    }
}
