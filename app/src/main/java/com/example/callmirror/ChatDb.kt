package com.example.callmirror

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Local encrypted SQLite store for paired-device chat messages and shared GPS coordinates.
 * Sensitive message text is encrypted at rest with Android Keystore via SecurePrefs.
 */
class ChatDb private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "callmirror_chat.db", null, 1) {

    data class Message(
        val id: String,
        val direction: String, // "in" or "out"
        val text: String,
        val lat: Double?,
        val lon: Double?,
        val ts: Long
    )

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE messages (
                id TEXT PRIMARY KEY,
                direction TEXT NOT NULL,
                text TEXT NOT NULL,
                lat REAL,
                lon REAL,
                ts INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_chat_ts ON messages(ts)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    @Synchronized
    fun add(id: String, direction: String, text: String, lat: Double? = null, lon: Double? = null, ts: Long = System.currentTimeMillis()): Boolean {
        val encText = SecurePrefs.encryptString(text) ?: return false
        val cv = ContentValues().apply {
            put("id", id)
            put("direction", direction)
            put("text", encText)
            if (lat != null) put("lat", lat) else putNull("lat")
            if (lon != null) put("lon", lon) else putNull("lon")
            put("ts", ts)
        }
        writableDatabase.insertWithOnConflict("messages", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
        writableDatabase.execSQL(
            "DELETE FROM messages WHERE ts < (SELECT MIN(ts) FROM (SELECT ts FROM messages ORDER BY ts DESC LIMIT $MAX_MESSAGES))"
        )
        return true
    }

    @Synchronized
    fun listAll(): List<Message> {
        val out = mutableListOf<Message>()
        readableDatabase.rawQuery(
            "SELECT id, direction, text, lat, lon, ts FROM messages ORDER BY ts ASC", null
        ).use { c ->
            while (c.moveToNext()) {
                val dec = SecurePrefs.decryptString(c.getString(2)) ?: continue
                out.add(
                    Message(
                        id = c.getString(0),
                        direction = c.getString(1),
                        text = dec,
                        lat = if (c.isNull(3)) null else c.getDouble(3),
                        lon = if (c.isNull(4)) null else c.getDouble(4),
                        ts = c.getLong(5)
                    )
                )
            }
        }
        return out
    }

    @Synchronized
    fun clear() {
        writableDatabase.delete("messages", null, null)
    }

    companion object {
        const val DIR_IN = "in"
        const val DIR_OUT = "out"
        private const val MAX_MESSAGES = 500

        @Volatile private var instance: ChatDb? = null

        fun get(context: Context): ChatDb =
            instance ?: synchronized(this) {
                instance ?: ChatDb(context).also { instance = it }
            }
    }
}
