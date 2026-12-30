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
}
