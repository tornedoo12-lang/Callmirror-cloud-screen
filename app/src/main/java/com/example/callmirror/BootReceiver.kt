package com.example.callmirror

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

/**
 * Restarts the previously active CallMirror service after device reboot if auto-start is enabled.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val prefs = context.getSharedPreferences("call_mirror_prefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("service_auto_start", false)) return
        if (!CryptoUtils.isStrongCode(SecurePrefs.getPairingCode(context))) return

        val mode = prefs.getInt(MainActivity.PREFS_KEY_MODE, MainActivity.MODE_TRANSMITTER)
        val serviceIntent = if (mode == MainActivity.MODE_RECEIVER) {
            Intent(context, ReceiverService::class.java).apply { action = ReceiverService.ACTION_START }
        } else {
            Intent(context, TransmitterService::class.java).apply { action = TransmitterService.ACTION_START }
        }
        runCatching {
            ContextCompat.startForegroundService(context, serviceIntent)
            AppLogger.i(context, "Boot", "Restarted service on boot (mode=$mode)")
        }.onFailure {
            AppLogger.w(context, "Boot", "OS prevented boot foreground start")
        }
    }
}
