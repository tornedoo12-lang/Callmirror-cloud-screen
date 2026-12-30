package com.example.callmirror

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Durable SQLite outbox queue for guaranteed event delivery across network drops and restarts.
 */
class OutboxDb private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    data class OutboxItem(
        val id: String,
        val payloadJson: String,
        val createdAt: Long,
        val attempts: Int,
        val nextAt: Long,
        val state: String,
        val lastError: String?
    )

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE (
                id TEXT PRIMARY KEY,
                payload TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                attempts INTEGER NOT NULL DEFAULT 0,
                next_at INTEGER NOT NULL,
                state TEXT NOT NULL,
                last_error TEXT
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_outbox_state_next ON $TABLE(state, next_at)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE")
        onCreate(db)
    }

    @Synchronized
    fun enqueue(payload: CallPayload) {
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("id", payload.id)
            put("payload", payload.toJson())
            put("created_at", now)
            put("attempts", 0)
            put("next_at", now)
            put("state", STATE_PENDING)
            putNull("last_error")
        }
        writableDatabase.insertWithOnConflict(TABLE, null, cv, SQLiteDatabase.CONFLICT_IGNORE)
        pruneOld()
    }

    @Synchronized
    fun getDueItems(nowMs: Long = System.currentTimeMillis(), limit: Int = 20): List<OutboxItem> {
        val result = mutableListOf<OutboxItem>()
        val cursor = readableDatabase.rawQuery(
            "SELECT id, payload, created_at, attempts, next_at, state, last_error " +
                "FROM $TABLE WHERE state = ? AND next_at <= ? ORDER BY created_at ASC LIMIT ?",
            arrayOf(STATE_PENDING, nowMs.toString(), limit.toString())
        )
        cursor.use {
            while (it.moveToNext()) {
                result.add(
                    OutboxItem(
                        id = it.getString(0),
                        payloadJson = it.getString(1),
                        createdAt = it.getLong(2),
                        attempts = it.getInt(3),
                        nextAt = it.getLong(4),
                        state = it.getString(5),
                        lastError = if (it.isNull(6)) null else it.getString(6)
                    )
                )
            }
        }
        return result
    }

    @Synchronized
    fun markDelivered(id: String) {
        val cv = ContentValues().apply {
            put("state", STATE_DELIVERED)
            putNull("last_error")
        }
        writableDatabase.update(TABLE, cv, "id = ?", arrayOf(id))
    }

    @Synchronized
    fun markAttemptFailed(id: String, attemptsSoFar: Int, error: String) {
        val nextAttempts = attemptsSoFar + 1
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("attempts", nextAttempts)
            put("last_error", error.take(120))
            if (nextAttempts >= MAX_ATTEMPTS) {
                put("state", STATE_FAILED)
            } else {
                put("state", STATE_PENDING)
                put("next_at", now + computeNextRetryDelayMs(nextAttempts))
            }
        }
        writableDatabase.update(TABLE, cv, "id = ?", arrayOf(id))
    }

    @Synchronized
    fun pendingCount(): Int {
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM $TABLE WHERE state = ?",
            arrayOf(STATE_PENDING)
        ).use {
            return if (it.moveToFirst()) it.getInt(0) else 0
        }
    }

    private fun pruneOld() {
        val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        writableDatabase.delete(
            TABLE,
            "(state = ? OR state = ?) AND created_at < ?",
            arrayOf(STATE_DELIVERED, STATE_FAILED, cutoff.toString())
        )
    }

    companion object {
        private const val DB_NAME = "callmirror_outbox.db"
        private const val DB_VERSION = 1
        private const val TABLE = "outbox"

        const val STATE_PENDING = "pending"
        const val STATE_DELIVERED = "delivered"
        const val STATE_FAILED = "failed"
        const val MAX_ATTEMPTS = 8

        @Volatile private var instance: OutboxDb? = null

        fun get(context: Context): OutboxDb {
            return instance ?: synchronized(this) {
                instance ?: OutboxDb(context).also { instance = it }
            }
        }

        /** Exponential backoff: 15s, 30s, 60s, 120s, ... capped at 1 hour. */
        fun computeNextRetryDelayMs(attempt: Int): Long {
            val exp = (attempt - 1).coerceIn(0, 8)
            val delay = 15_000L shl exp
            return delay.coerceAtMost(60 * 60 * 1000L)
        }
    }
}
