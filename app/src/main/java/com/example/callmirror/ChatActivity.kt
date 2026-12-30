package com.example.callmirror

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ChatActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var db: ChatDb
    private lateinit var listView: ListView
    private lateinit var input: EditText
    private var messages: List<ChatDb.Message> = emptyList()
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

    private val locationPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        val granted = perms.values.any { it }
        if (granted) sendCurrentLocation()
        else Toast.makeText(this, R.string.location_permission_needed, Toast.LENGTH_LONG).show()
    }

    private val adapter = object : BaseAdapter() {
        override fun getCount(): Int = messages.size
        override fun getItem(position: Int): Any = messages[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val msg = messages[position]
            val isOut = msg.direction == ChatDb.DIR_OUT
            val wrapper = LinearLayout(this@ChatActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = if (isOut) Gravity.END else Gravity.START
            }
            val bubble = TextView(this@ChatActivity).apply {
                val ts = timeFmt.format(Date(msg.ts))
                val locTag = if (msg.lat != null && msg.lon != null) {
                    "\n📍 %.5f, %.5f".format(Locale.US, msg.lat, msg.lon)
                } else ""
                text = "${msg.text}$locTag\n$ts"
                setTextColor(ContextCompat.getColor(this@ChatActivity, R.color.text_primary))
                setBackgroundResource(R.drawable.bg_badge)
                setPadding(28, 18, 28, 18)
                textSize = 14f
            }
            wrapper.addView(bubble)
            return wrapper
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_chat)
        db = ChatDb.get(this)

        listView = findViewById(R.id.lvChatMessages)
        input = findViewById(R.id.etChatInput)
        val btnSend = findViewById<Button>(R.id.btnSendChat)
        val btnLoc = findViewById<Button>(R.id.btnSendLocation)
        val btnClear = findViewById<Button>(R.id.btnClearChat)

        listView.adapter = adapter
        listView.setOnItemClickListener { _, _, pos, _ ->
            val msg = messages.getOrNull(pos) ?: return@setOnItemClickListener
            if (msg.lat != null && msg.lon != null) {
                val uri = Uri.parse(LocationHelper.formatGeoUri(msg.lat, msg.lon))
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
            }
        }

        btnSend.setOnClickListener {
            val text = input.text.toString().trim()
            if (text.isEmpty()) return@setOnClickListener
            input.setText("")
            val payload = CallPayload(status = CallPayload.STATUS_CHAT, text = text)
            db.add(payload.id, ChatDb.DIR_OUT, text, ts = payload.timestamp)
            renderMessages()
            scope.launch {
                MessageDispatcher.dispatchNow(applicationContext, payload)
            }
        }

        btnLoc.setOnClickListener {
            val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
            if (fine || coarse) sendCurrentLocation()
            else locationPermLauncher.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            )
        }

        btnClear.setOnClickListener {
            db.clear()
            renderMessages()
        }

        renderMessages()
    }

    override fun onResume() {
        super.onResume()
        renderMessages()
    }

    private fun sendCurrentLocation() {
        val loc = LocationHelper.getLastBestLocation(this)
        if (loc == null || !LocationHelper.isValidCoordinate(loc.latitude, loc.longitude)) {
            Toast.makeText(this, R.string.location_unavailable, Toast.LENGTH_LONG).show()
            return
        }
        val label = getString(R.string.location_shared_label)
        val payload = CallPayload(
            status = CallPayload.STATUS_LOCATION,
            text = label,
            lat = loc.latitude,
            lon = loc.longitude
        )
        db.add(payload.id, ChatDb.DIR_OUT, label, loc.latitude, loc.longitude, payload.timestamp)
        renderMessages()
        scope.launch {
            MessageDispatcher.dispatchNow(applicationContext, payload)
        }
        Toast.makeText(this, R.string.location_sent, Toast.LENGTH_SHORT).show()
    }

    private fun renderMessages() {
        messages = db.listAll()
        adapter.notifyDataSetChanged()
        if (messages.isNotEmpty()) listView.setSelection(messages.lastIndex)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
