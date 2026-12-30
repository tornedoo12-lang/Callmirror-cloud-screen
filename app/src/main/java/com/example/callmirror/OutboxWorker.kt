package com.example.callmirror

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

/**
 * WorkManager worker that flushes pending events from OutboxDb once connectivity is available.
 */
class OutboxWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val db = OutboxDb.get(applicationContext)
        val due = db.getDueItems()
        if (due.isEmpty()) return Result.success()

        var anyPending = false
        for (item in due) {
            val payload = CallPayload.fromJson(item.payloadJson)
            if (payload == null) {
                db.markAttemptFailed(item.id, OutboxDb.MAX_ATTEMPTS, "corrupt payload")
                continue
            }
            val delivered = MessageDispatcher.attemptSend(applicationContext, payload)
            if (delivered) {
                db.markDelivered(item.id)
                AppLogger.i(applicationContext, "Outbox", "Retry delivered ${payload.status} (${item.id})")
            } else {
                db.markAttemptFailed(item.id, item.attempts, "retry failed")
                anyPending = true
            }
        }

        return if (anyPending || db.pendingCount() > 0) Result.retry() else Result.success()
    }
}
