package com.example.callmirror

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LogActivity : AppCompatActivity() {

    private lateinit var tvLogContent: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLogger.init(this)
        setContentView(R.layout.activity_log)

        tvLogContent = findViewById(R.id.tvLogContent)
        val btnRefresh = findViewById<Button>(R.id.btnRefreshLog)
        val btnCopy = findViewById<Button>(R.id.btnCopyLog)
        val btnClear = findViewById<Button>(R.id.btnClearLog)

        btnRefresh.setOnClickListener { renderLogs() }
        btnCopy.setOnClickListener {
            val text = tvLogContent.text.toString()
            if (text.isNotBlank()) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("CallMirror Log", text))
                Toast.makeText(this, R.string.log_copied, Toast.LENGTH_SHORT).show()
            }
        }
        btnClear.setOnClickListener {
            AppLogger.clear(this)
            renderLogs()
            Toast.makeText(this, R.string.log_cleared, Toast.LENGTH_SHORT).show()
        }

        renderLogs()
    }

    private fun renderLogs() {
        val sb = StringBuilder()
        val kb = ScreenShareService.cloudBytesSent / 1024L
        PqSessionManager.restoreSessionIfNeeded(this)
        val pqState = if (PqSessionManager.hasActiveSession()) "PQ HYBRID ACTIVE (ML-KEM-768 + X25519)" else "LEGACY PAIRING-CODE (TAP PQ HANDSHAKE)"
        sb.appendLine("=== Security: $pqState ===")
        sb.appendLine("=== Video: ${ScreenCodecSupport.summaryLabel()} ===")
        sb.appendLine("=== SMS Gateway: ${if (SmsGateway.isEnabled(this)) "ENABLED" else "OFF"} ===")
        sb.appendLine("=== ${getString(R.string.cloud_screen_usage_header, ScreenShareService.cloudFramesSent, kb)} ===")
        sb.appendLine()

        val statuses = runCatching { OutboxDb.get(this).listRecentStatus(25) }.getOrDefault(emptyList())
        if (statuses.isNotEmpty()) {
            val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
            sb.appendLine("=== ${getString(R.string.delivery_status_header)} ===")
            statuses.forEach { s ->
                val ts = fmt.format(Date(s.createdAt))
                val flags = buildList {
                    if (s.deliveredLocal) add("LOCAL_ACK")
                    if (s.acceptedCloud) add("CLOUD_2XX")
                }.joinToString("+").ifEmpty { s.state }
                val err = s.lastError?.let { " err=$it" } ?: ""
                sb.appendLine("[$ts] ${s.id} -> $flags (attempts=${s.attempts})$err")
            }
            sb.appendLine()
        }

        val entries = AppLogger.getEntries()
        sb.appendLine("=== ${getString(R.string.log_title)} ===")
        if (entries.isEmpty()) {
            sb.appendLine(getString(R.string.log_empty))
        } else {
            entries.forEach { sb.appendLine(it.formatted()) }
        }
        tvLogContent.text = sb.toString().trimEnd()
    }
}
