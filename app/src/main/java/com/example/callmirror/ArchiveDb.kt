package com.example.callmirror

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Local archive of mirrored calls and notifications.
 * Sensitive columns (title, body, number) are encrypted at rest with Android Keystore via SecurePrefs.
 */
class ArchiveDb private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "archive.db", null, 2) {

    data class Entry(
        val id: Long,
        val type: String,      // TYPE_CALL or TYPE_NOTIFICATION
        val app: String?,
        val title: String?,
        val body: String?,
        val number: String?,
        val ts: Long
    )

    companion object {
        const val TYPE_CALL = "call"
        const val TYPE_NOTIFICATION = "notification"
        private const val MAX_ROWS = 5000      // safety cap so storage never grows forever

        @Volatile private var instance: ArchiveDb? = null

        fun get(context: Context): ArchiveDb =
            instance ?: synchronized(this) {
                instance ?: ArchiveDb(context).also { instance = it }
            }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE archive (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "type TEXT NOT NULL," +
                "app TEXT," +
                "title TEXT," +
                "body TEXT," +
                "number TEXT," +
                "ts INTEGER NOT NULL)"
        )
        db.execSQL("CREATE INDEX idx_archive_ts ON archive(ts)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Legacy plaintext rows remain readable via SecurePrefs.decryptString() passthrough.
    }

    @Synchronized
    fun add(type: String, app: String?, title: String?, body: String?, number: String?) {
        val now = System.currentTimeMillis()
        val encTitle = title?.let { SecurePrefs.encryptString(it) ?: return }
        val encBody = body?.let { SecurePrefs.encryptString(it) ?: return }
        val encNumber = number?.let { SecurePrefs.encryptString(it) ?: return }

        val values = ContentValues().apply {
            put("type", type)
            put("app", app)
            put("title", encTitle)
            put("body", encBody)
            put("number", encNumber)
            put("ts", now)
        }
        writableDatabase.insert("archive", null, values)

        writableDatabase.execSQL(
            "DELETE FROM archive WHERE id <= (SELECT id FROM archive ORDER BY id DESC LIMIT 1 OFFSET $MAX_ROWS)"
        )
    }

    @Synchronized
    fun list(type: String? = null): List<Entry> {
        val result = mutableListOf<Entry>()
        val cursor = if (type == null) {
            readableDatabase.rawQuery(
                "SELECT id,type,app,title,body,number,ts FROM archive ORDER BY ts DESC, id DESC", null
            )
        } else {
            readableDatabase.rawQuery(
                "SELECT id,type,app,title,body,number,ts FROM archive WHERE type=? ORDER BY ts DESC, id DESC",
                arrayOf(type)
            )
        }
        cursor.use {
            while (it.moveToNext()) {
                result.add(
                    Entry(
                        id = it.getLong(0),
                        type = it.getString(1),
                        app = it.getString(2),
                        title = it.getString(3)?.let { s -> SecurePrefs.decryptString(s) },
                        body = it.getString(4)?.let { s -> SecurePrefs.decryptString(s) },
                        number = it.getString(5)?.let { s -> SecurePrefs.decryptString(s) },
                        ts = it.getLong(6)
                    )
                )
            }
        }
        return result
    }

    @Synchronized
    fun delete(id: Long) {
        writableDatabase.delete("archive", "id=?", arrayOf(id.toString()))
    }

    @Synchronized
    fun clear() {
        writableDatabase.delete("archive", null, null)
    }
}
