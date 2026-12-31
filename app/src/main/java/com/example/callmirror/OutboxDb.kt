package com.example.callmirror

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Durable SQLite outbox queue + receiver idempotency table (`seen_ids`).
 * - Payloads are encrypted at rest via Android Keystore (`SecurePrefs.encryptString`).
 * - Tracks `delivered_local` (explicit device ACK) and `accepted_cloud` (relay HTTP 2xx) separately.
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
        val deliveredLocal: Boolean,
        val acceptedCloud: Boolean,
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
                delivered_local INTEGER NOT NULL DEFAULT 0,
                accepted_cloud INTEGER NOT NULL DEFAULT 0,
                last_error TEXT
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_outbox_state_next ON $TABLE(state, next_at)")
        db.execSQL(
            """
            CREATE TABLE $TABLE_SEEN (
                id TEXT PRIMARY KEY,
                seen_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            runCatching { db.execSQL("ALTER TABLE $TABLE ADD COLUMN delivered_local INTEGER NOT NULL DEFAULT 0") }
            runCatching { db.execSQL("ALTER TABLE $TABLE ADD COLUMN accepted_cloud INTEGER NOT NULL DEFAULT 0") }
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS $TABLE_SEEN (
                    id TEXT PRIMARY KEY,
                    seen_at INTEGER NOT NULL
                )
                """.trimIndent()
            )
        }
    }

    @Synchronized
    fun markSeenIfNew(id: String): Boolean {
        if (id.isBlank()) return true
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("id", id)
            put("seen_at", now)
        }
        val rowId = writableDatabase.insertWithOnConflict(TABLE_SEEN, null, cv, SQLiteDatabase.CONFLICT_IGNORE)
        // Prune entries older than 24h
        writableDatabase.delete(TABLE_SEEN, "seen_at < ?", arrayOf((now - RETENTION_MS).toString()))
        return rowId != -1L
    }

    @Synchronized
    fun enqueue(payload: CallPayload): Boolean {
        val encrypted = SecurePrefs.encryptString(payload.toJson()) ?: return false
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("id", payload.id)
            put("payload", encrypted)
            put("created_at", now)
            put("attempts", 0)
            put("next_at", now)
            put("state", STATE_PENDING)
            put("delivered_local", 0)
            put("accepted_cloud", 0)
            putNull("last_error")
        }
        writableDatabase.insertWithOnConflict(TABLE, null, cv, SQLiteDatabase.CONFLICT_IGNORE)
        pruneOld()
        return true
    }

    @Synchronized
    fun getDueItems(nowMs: Long = System.currentTimeMillis(), limit: Int = 20): List<OutboxItem> {
        val result = mutableListOf<OutboxItem>()
        val cursor = readableDatabase.rawQuery(
            "SELECT id, payload, created_at, attempts, next_at, state, delivered_local, accepted_cloud, last_error " +
                "FROM $TABLE WHERE state IN (?, ?) AND delivered_local = 0 AND next_at <= ? ORDER BY created_at ASC LIMIT ?",
            arrayOf(STATE_PENDING, STATE_ACCEPTED_CLOUD, nowMs.toString(), limit.toString())
        )
        cursor.use {
            while (it.moveToNext()) {
                val raw = it.getString(1)
                val decrypted = SecurePrefs.decryptString(raw) ?: continue
                result.add(
                    OutboxItem(
                        id = it.getString(0),
                        payloadJson = decrypted,
                        createdAt = it.getLong(2),
                        attempts = it.getInt(3),
                        nextAt = it.getLong(4),
                        state = it.getString(5),
                        deliveredLocal = it.getInt(6) != 0,
                        acceptedCloud = it.getInt(7) != 0,
                        lastError = if (it.isNull(8)) null else it.getString(8)
                    )
                )
            }
        }
        return result
    }

    @Synchronized
    fun nextScheduledDelayMs(nowMs: Long = System.currentTimeMillis()): Long? {
        readableDatabase.rawQuery(
            "SELECT MIN(next_at) FROM $TABLE WHERE state IN (?, ?) AND delivered_local = 0",
            arrayOf(STATE_PENDING, STATE_ACCEPTED_CLOUD)
        ).use {
            if (!it.moveToFirst() || it.isNull(0)) return null
            val nextAt = it.getLong(0)
            return (nextAt - nowMs).coerceAtLeast(1_000L)
        }
    }

    @Synchronized
    fun recordDeliveryResult(
        id: String,
        deliveredLocal: Boolean,
        acceptedCloud: Boolean,
        attemptsSoFar: Int,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val fields = buildDeliveryResultFields(deliveredLocal, acceptedCloud, attemptsSoFar, nowMs)
        val cv = ContentValues().apply {
            for ((k, v) in fields) {
                when (v) {
                    null -> putNull(k)
                    is Int -> put(k, v)
                    is Long -> put(k, v)
                    is String -> put(k, v)
                }
            }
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

    data class DeliveryStatus(
        val id: String,
        val state: String,
        val attempts: Int,
        val deliveredLocal: Boolean,
        val acceptedCloud: Boolean,
        val lastError: String?,
        val createdAt: Long
    )

    @Synchronized
    fun listRecentStatus(limit: Int = 50): List<DeliveryStatus> {
        val result = mutableListOf<DeliveryStatus>()
        val cursor = readableDatabase.rawQuery(
            "SELECT id, state, attempts, delivered_local, accepted_cloud, last_error, created_at " +
                "FROM $TABLE ORDER BY created_at DESC LIMIT ?",
            arrayOf(limit.toString())
        )
        cursor.use {
            while (it.moveToNext()) {
                result.add(
                    DeliveryStatus(
                        id = it.getString(0),
                        state = it.getString(1),
                        attempts = it.getInt(2),
                        deliveredLocal = it.getInt(3) != 0,
                        acceptedCloud = it.getInt(4) != 0,
                        lastError = if (it.isNull(5)) null else it.getString(5),
                        createdAt = it.getLong(6)
                    )
                )
            }
        }
        return result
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
        val cutoff = System.currentTimeMillis() - RETENTION_MS
        writableDatabase.delete(
            TABLE,
            "state != ? AND created_at < ?",
            arrayOf(STATE_PENDING, cutoff.toString())
        )
    }

    companion object {
        private const val DB_NAME = "callmirror_outbox.db"
        private const val DB_VERSION = 2
        private const val TABLE = "outbox"
        private const val TABLE_SEEN = "seen_ids"
        private const val RETENTION_MS = 24 * 60 * 60 * 1000L

        const val STATE_PENDING = "pending"
        const val STATE_DELIVERED_LOCAL = "delivered_local"
        const val STATE_ACCEPTED_CLOUD = "accepted_cloud"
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

        data class AttemptOutcome(val state: String, val attempts: Int, val nextDelayMs: Long?)

        /** Pure state transition helper used for unit-testing retry scheduling and loop termination. */
        fun nextOutcomeAfterAttempt(deliveredLocal: Boolean, acceptedCloud: Boolean, attemptsSoFar: Int): AttemptOutcome {
            if (deliveredLocal) return AttemptOutcome(STATE_DELIVERED_LOCAL, attemptsSoFar, null)
            val nextAttempts = attemptsSoFar + 1
            if (nextAttempts >= MAX_ATTEMPTS) return AttemptOutcome(STATE_FAILED, nextAttempts, null)
            val state = if (acceptedCloud) STATE_ACCEPTED_CLOUD else STATE_PENDING
            return AttemptOutcome(state, nextAttempts, computeNextRetryDelayMs(nextAttempts))
        }

        /** Single source of truth for the column updates written by [recordDeliveryResult]. */
        fun buildDeliveryResultFields(
            deliveredLocal: Boolean,
            acceptedCloud: Boolean,
            attemptsSoFar: Int,
            nowMs: Long
        ): Map<String, Any?> {
            val outcome = nextOutcomeAfterAttempt(deliveredLocal, acceptedCloud, attemptsSoFar)
            val delayMs = MessageDispatcher.nextRetryDelayToSchedule(deliveredLocal, outcome.nextDelayMs)
            val fields = linkedMapOf<String, Any?>(
                "state" to outcome.state,
                "attempts" to outcome.attempts
            )
            if (deliveredLocal) {
                fields["delivered_local"] = 1
                if (acceptedCloud) fields["accepted_cloud"] = 1
                fields["last_error"] = null
            } else if (acceptedCloud) {
                fields["accepted_cloud"] = 1
                fields["last_error"] = "awaiting_local_ack"
                if (delayMs != null) {
                    fields["next_at"] = nowMs + delayMs
                }
            } else {
                fields["last_error"] = "unreachable"
                if (delayMs != null) {
                    fields["next_at"] = nowMs + delayMs
                }
            }
            return fields
        }
    }
}
