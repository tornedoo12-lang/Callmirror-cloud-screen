package com.example.callmirror

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * In-memory + lightweight SharedPreferences rotating diagnostic log.
 * IMPORTANT: Never log pairing codes, phone numbers, caller names, or notification contents.
 */
object AppLogger {
    enum class Level { INFO, WARN, ERROR }

    data class Entry(
        val timeMs: Long,
        val level: Level,
        val tag: String,
        val message: String
    ) {
        fun formatted(): String {
            val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(timeMs))
            return "[$ts] [${level.name}] [$tag] $message"
        }
    }

    private const val MAX_ENTRIES = 250
    private const val PREFS_NAME = "call_mirror_log"
    private const val KEY_LINES = "lines"
    private val entries = ArrayDeque<Entry>(MAX_ENTRIES)

    @Volatile private var initialized = false

    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        initialized = true
        try {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val saved = prefs.getString(KEY_LINES, "") ?: ""
            if (saved.isNotBlank()) {
                saved.lineSequence().take(MAX_ENTRIES).forEach { line ->
                    val parts = line.split("|", limit = 4)
                    if (parts.size == 4) {
                        val time = parts[0].toLongOrNull() ?: System.currentTimeMillis()
                        val level = runCatching { Level.valueOf(parts[1]) }.getOrDefault(Level.INFO)
                        entries.addLast(Entry(time, level, parts[2], parts[3]))
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    fun i(context: Context?, tag: String, message: String) = log(context, Level.INFO, tag, message)
    fun w(context: Context?, tag: String, message: String) = log(context, Level.WARN, tag, message)
    fun e(context: Context?, tag: String, message: String) = log(context, Level.ERROR, tag, message)

    @Synchronized
    fun log(context: Context?, level: Level, tag: String, message: String) {
        if (context != null && !initialized) init(context)
        val safeMsg = sanitize(message)
        if (entries.size >= MAX_ENTRIES) entries.removeFirst()
        entries.addLast(Entry(System.currentTimeMillis(), level, tag, safeMsg))
        persist(context)
    }

    @Synchronized
    fun getEntries(): List<Entry> = entries.toList().reversed()

    @Synchronized
    fun exportText(): String = entries.joinToString("\n") { it.formatted() }

    @Synchronized
    fun clear(context: Context?) {
        entries.clear()
        if (context != null) {
            runCatching {
                context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit().remove(KEY_LINES).apply()
            }
        }
    }

    private fun persist(context: Context?) {
        if (context == null) return
        runCatching {
            val serialized = entries.joinToString("\n") {
                "${it.timeMs}|${it.level.name}|${it.tag}|${it.message.replace('\n', ' ')}"
            }
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_LINES, serialized).apply()
        }
    }

    /** Strip phone-like digit sequences and long tokens as a safety net. */
    internal fun sanitize(raw: String): String {
        return raw
            .replace(Regex("\\+?\\d[\\d\\s\\-()]{6,}\\d"), "[redacted-number]")
            .replace(Regex("[A-Za-z0-9]{4,5}(?:-[A-Za-z0-9]{4,5}){2,}"), "[redacted-code]")
            .replace(Regex("ENC2:[A-Za-z0-9+/=]+"), "ENC2:[redacted]")
            .take(300)
    }
}
