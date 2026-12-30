package com.example.callmirror

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.example.callmirror.databinding.ActivityCallAlertBinding

class CallAlertActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCallAlertBinding

    private val dismissReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_DISMISS_ALERT) {
                finish()
            }
        }
    }

    companion object {
        const val EXTRA_CALLER_NAME = "extra_caller_name"
        const val EXTRA_CALLER_NUMBER = "extra_caller_number"
        const val EXTRA_CALL_ID = "extra_call_id"
        const val ACTION_DISMISS_ALERT = "com.example.callmirror.DISMISS_ALERT"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        turnScreenOnAndShowOnKeyguard()

        binding = ActivityCallAlertBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val callerName = intent.getStringExtra(EXTRA_CALLER_NAME) ?: getString(R.string.notif_incoming_call_title)
        val callerNumber = intent.getStringExtra(EXTRA_CALLER_NUMBER) ?: getString(R.string.notif_incoming_call_text)
        val callId = intent.getStringExtra(EXTRA_CALL_ID)

        binding.tvCallerName.text = callerName
        binding.tvCallerNumber.text = callerNumber

        binding.btnRejectCall.setOnClickListener {
            val payload = CallPayload(status = CallPayload.STATUS_REJECT, callId = callId)
            val code = SecurePrefs.getPairingCode(this)
            val endpoint = CloudConfig.resolve(this)
            val prefs = getSharedPreferences("call_mirror_prefs", Context.MODE_PRIVATE)
            val txIp = ReceiverService.lastTransmitterIp
            val cmdPort = prefs.getInt("transmitter_cmd_port", 8081)
            Thread {
                if (!txIp.isNullOrBlank() && code.isNotBlank()) {
                    SecureTransport.send(txIp, cmdPort, payload, code, 2500)
                }
                if (code.isNotBlank()) {
                    CloudMirrorManager.publishOnce(code, payload, endpoint)
                }
            }.start()
            AppLogger.i(this, "CallAlert", "Sent remote REJECT (${callId ?: "legacy"})")
            val stopIntent = Intent(this, ReceiverService::class.java).apply {
                action = ReceiverService.ACTION_DISMISS
            }
            startService(stopIntent)
            finish()
        }

        binding.btnDismissCall.setOnClickListener {
            val stopIntent = Intent(this, ReceiverService::class.java).apply {
                action = ReceiverService.ACTION_DISMISS
            }
            startService(stopIntent)
            finish()
        }

        ContextCompat.registerReceiver(
            this,
            dismissReceiver,
            IntentFilter(ACTION_DISMISS_ALERT),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    private fun turnScreenOnAndShowOnKeyguard() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            keyguardManager?.requestDismissKeyguard(this, null)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                        WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD or
                        WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                        WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(dismissReceiver)
        } catch (ignored: Exception) {}
    }
}
