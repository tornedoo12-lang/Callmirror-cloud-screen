package com.example.callmirror

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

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
            val text = AppLogger.exportText()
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
        val entries = AppLogger.getEntries()
        tvLogContent.text = if (entries.isEmpty()) {
            getString(R.string.log_empty)
        } else {
            entries.joinToString("\n\n") { it.formatted() }
        }
    }
}
