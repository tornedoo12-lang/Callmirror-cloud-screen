package com.example.callmirror

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

/**
 * WorkManager worker that flushes pending encrypted events from OutboxDb.
 * Always returns Result.success() and explicitly schedules the next run at OutboxDb.nextScheduledDelayMs()
 * so WorkManager and OutboxDb never maintain two competing backoff clocks.
 */
class OutboxWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        PqSessionManager.init(applicationContext)
        val db = OutboxDb.get(applicationContext)
        val due = db.getDueItems()
        for (item in due) {
            val payload = CallPayload.fromJson(item.payloadJson)
            if (payload == null) {
                db.markAttemptFailed(item.id, OutboxDb.MAX_ATTEMPTS, "corrupt payload")
                continue
            }
            val res = MessageDispatcher.attemptSend(applicationContext, payload)
            db.recordDeliveryResult(item.id, res.deliveredLocal, res.acceptedCloud, item.attempts)
            when {
                res.deliveredLocal -> AppLogger.i(applicationContext, "Outbox", "Delivered LOCAL ${payload.status} (${item.id})")
                res.acceptedCloud -> AppLogger.i(applicationContext, "Outbox", "Accepted CLOUD ${payload.status} (${item.id})")
                else -> AppLogger.w(applicationContext, "Outbox", "Retry failed for ${payload.status} (${item.id})")
            }
        }

        val nextDelay = db.nextScheduledDelayMs()
        if (nextDelay != null) {
            MessageDispatcher.scheduleFlush(applicationContext, nextDelay)
        }
        return Result.success()
    }

    override suspend fun getForegroundInfo(): androidx.work.ForegroundInfo {
        val channelId = "callmirror_outbox_sync"
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
            if (nm.getNotificationChannel(channelId) == null) {
                nm.createNotificationChannel(
                    android.app.NotificationChannel(channelId, "CallMirror Sync", android.app.NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
        val notification = androidx.core.app.NotificationCompat.Builder(applicationContext, channelId)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(applicationContext.getString(R.string.app_name))
            .setOngoing(true)
            .build()
        return androidx.work.ForegroundInfo(4109, notification)
    }
}
