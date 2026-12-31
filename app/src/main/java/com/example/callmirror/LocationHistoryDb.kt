package com.example.callmirror

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class LocationPoint(
    val id: Long,
    val lat: Double,
    val lon: Double,
    val source: String,
    val timestamp: Long
)

/** Encrypted local SQLite history of recent GPS coordinates (capped at 200 rows). */
class LocationHistoryDb(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                coords_enc TEXT NOT NULL,
                source TEXT NOT NULL,
                ts INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                coords_enc TEXT NOT NULL,
                source TEXT NOT NULL,
                ts INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    fun record(lat: Double, lon: Double, source: String, timestamp: Long = System.currentTimeMillis()) {
        try {
            val enc = SecurePrefs.encryptString("$lat,$lon")
            val cv = ContentValues().apply {
                put("coords_enc", enc)
                put("source", source)
                put("ts", timestamp)
            }
            writableDatabase.insert(TABLE, null, cv)
            writableDatabase.execSQL(
                "DELETE FROM $TABLE WHERE id NOT IN (SELECT id FROM $TABLE ORDER BY ts DESC LIMIT $MAX_ROWS)"
            )
        } catch (_: Exception) {
        }
    }

    fun listRecent(limit: Int = 50): List<LocationPoint> {
        val out = mutableListOf<LocationPoint>()
        try {
            readableDatabase.query(
                TABLE,
                arrayOf("id", "coords_enc", "source", "ts"),
                null,
                null,
                null,
                null,
                "ts DESC",
                limit.coerceIn(1, MAX_ROWS).toString()
            ).use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val dec = SecurePrefs.decryptString(c.getString(1)) ?: continue
                    val parts = dec.split(",")
                    val lat = parts.getOrNull(0)?.toDoubleOrNull() ?: continue
                    val lon = parts.getOrNull(1)?.toDoubleOrNull() ?: continue
                    out.add(LocationPoint(id, lat, lon, c.getString(2), c.getLong(3)))
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    companion object {
        private const val DB_NAME = "location_history.db"
        private const val DB_VERSION = 1
        private const val TABLE = "points"
        private const val MAX_ROWS = 200
    }
}
