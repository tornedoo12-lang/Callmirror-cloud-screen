package com.example.callmirror

import android.app.Application
import java.io.IOException

/**
 * Ensures critical runtime singletons (PQ session restore, QR nonce disk persistence)
 * are initialized regardless of which component (BootReceiver, ReceiverService, OutboxWorker, Activity)
 * starts the process first.
 */
class CallMirrorApp : Application() {
    override fun onCreate() {
        super.onCreate()
        PqSessionManager.init(this)
        val prefs = getSharedPreferences("call_mirror_prefs", MODE_PRIVATE)
        QrPairingCodec.configureNoncePersistence(
            load = { prefs.getStringSet("qr_consumed_nonces", emptySet())?.toSet() ?: emptySet() },
            save = { nonce ->
                val updated = (prefs.getStringSet("qr_consumed_nonces", emptySet()) ?: emptySet()).toMutableSet()
                updated.add(nonce)
                val trimmed = if (updated.size > 100) updated.toList().takeLast(100).toSet() else updated
                val committed = prefs.edit().putStringSet("qr_consumed_nonces", trimmed).commit()
                if (!committed) {
                    throw IOException("Failed to commit consumed QR nonce to disk")
                }
            }
        )
    }
}
