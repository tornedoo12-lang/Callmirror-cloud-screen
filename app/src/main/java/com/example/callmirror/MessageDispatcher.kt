package com.example.callmirror

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.util.concurrent.TimeUnit

/**
 * Single unified delivery path used by CallStateReceiver, TransmitterService, and OutboxWorker.
 * 1) Persists the event in OutboxDb first.
 * 2) Attempts local TCP (with ACK) and Cloud publish in parallel.
 * 3) Marks delivered on any confirmed success, or schedules WorkManager retry with backoff.
 */
object MessageDispatcher {

    private const val TAG = "Dispatch"
    private const val WORK_NAME = "callmirror_outbox_flush"

    fun parseTargetIps(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        return raw.split("[,;\\s]+".toRegex())
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .take(4)
    }

    suspend fun dispatchNow(context: Context, payload: CallPayload): Boolean {
        val db = OutboxDb.get(context)
        db.enqueue(payload)
        val ok = attemptSend(context, payload)
        if (ok) {
            db.markDelivered(payload.id)
            AppLogger.i(context, TAG, "Delivered ${payload.status} (${payload.id})")
        } else {
            db.markAttemptFailed(payload.id, 0, "unreachable")
            AppLogger.w(context, TAG, "Queued ${payload.status} (${payload.id}) for retry")
            scheduleFlush(context)
        }
        return ok
    }

    suspend fun attemptSend(context: Context, payload: CallPayload): Boolean {
        val prefs = context.getSharedPreferences("call_mirror_prefs", Context.MODE_PRIVATE)
        val receiverIp = prefs.getString("receiver_ip", "") ?: ""
        val receiverPort = prefs.getInt("receiver_port", 8080)
        val pairingCode = SecurePrefs.getPairingCode(context)
        val cloudEnabled = prefs.getBoolean("enable_cloud_transmit", true)
        val targetIps = parseTargetIps(receiverIp)

        if (pairingCode.isBlank() || (targetIps.isEmpty() && !cloudEnabled)) {
            return false
        }

        return coroutineScope {
            val tasks = mutableListOf<kotlinx.coroutines.Deferred<Boolean>>()
            targetIps.forEach { ip ->
                tasks += async {
                    SecureTransport.send(ip, receiverPort, payload, pairingCode, 3000)
                }
            }
            if (cloudEnabled) {
                tasks += async {
                    CloudMirrorManager.publishOnce(pairingCode, payload)
                }
            }
            tasks.awaitAll().any { it }
        }
    }

    fun scheduleFlush(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = OneTimeWorkRequestBuilder<OutboxWorker>()
            .setConstraints(constraints)
            .setInitialDelay(15, TimeUnit.SECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context.applicationContext)
            .enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
    }
}
