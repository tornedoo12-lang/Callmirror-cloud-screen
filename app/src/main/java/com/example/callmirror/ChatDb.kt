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
    SQLiteOpenHelper(context.applicationContext, "callmirror_chat.db", null, 2) {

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
                coords_enc TEXT,
                ts INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_chat_ts ON messages(ts)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            runCatching { db.execSQL("ALTER TABLE messages ADD COLUMN coords_enc TEXT") }
        }
    }

    @Synchronized
    fun add(id: String, direction: String, text: String, lat: Double? = null, lon: Double? = null, ts: Long = System.currentTimeMillis()): Boolean {
        val encText = SecurePrefs.encryptString(text) ?: return false
        val encCoords = if (lat != null && lon != null) SecurePrefs.encryptString("$lat,$lon") else null
        val cv = ContentValues().apply {
            put("id", id)
            put("direction", direction)
            put("text", encText)
            putNull("lat")
            putNull("lon")
            if (encCoords != null) put("coords_enc", encCoords) else putNull("coords_enc")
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
            "SELECT id, direction, text, lat, lon, coords_enc, ts FROM messages ORDER BY ts ASC", null
        ).use { c ->
            while (c.moveToNext()) {
                val dec = SecurePrefs.decryptString(c.getString(2)) ?: continue
                var lat: Double? = if (c.isNull(3)) null else c.getDouble(3)
                var lon: Double? = if (c.isNull(4)) null else c.getDouble(4)
                val coordsEnc = if (c.isNull(5)) null else c.getString(5)
                if (coordsEnc != null) {
                    val decCoords = SecurePrefs.decryptString(coordsEnc)
                    val parts = decCoords?.split(",")
                    lat = parts?.getOrNull(0)?.toDoubleOrNull()
                    lon = parts?.getOrNull(1)?.toDoubleOrNull()
                }
                out.add(
                    Message(
                        id = c.getString(0),
                        direction = c.getString(1),
                        text = dec,
                        lat = lat,
                        lon = lon,
                        ts = c.getLong(6)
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
