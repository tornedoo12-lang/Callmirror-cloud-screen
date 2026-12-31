package com.example.callmirror

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.net.ServerSocket
import java.net.Socket

class ReceiverService : Service() {

    private val job = SupervisorJob()
    private val scope = CoroutineScope(Dispatchers.IO + job)
    private var serverSocket: ServerSocket? = null
    private lateinit var prefs: SharedPreferences
    private var overlayManager: OverlayCallManager? = null
    private var mediaPlayer: MediaPlayer? = null
    private var currentRingtone: Ringtone? = null
    private var vibrator: Vibrator? = null

    companion object {
        const val TAG = "ReceiverService"
        const val CHANNEL_ID = "receiver_service_channel_v2"
        const val ALERT_CHANNEL_ID = "receiver_call_alert_channel_v2"
        const val NOTIFICATION_ID = 2001
        const val ALERT_NOTIFICATION_ID = 2002

        const val ACTION_START = "com.example.callmirror.RECEIVER_START"
        const val ACTION_STOP = "com.example.callmirror.RECEIVER_STOP"
        const val ACTION_DISMISS = "com.example.callmirror.DISMISS_ALERT"

        var isRunning = false
            private set
        var lastTransmitterIp: String? = null
    }

    private var cloudMirrorManager: CloudMirrorManager? = null
    private lateinit var discoveryManager: DiscoveryManager

    override fun onCreate() {
        super.onCreate()
        PqSessionManager.init(applicationContext)
        prefs = getSharedPreferences("call_mirror_prefs", Context.MODE_PRIVATE)
        discoveryManager = DiscoveryManager(applicationContext)
        overlayManager = OverlayCallManager(
            context = applicationContext,
            onDismissRequested = {
                dismissCurrentAlert()
            }
        )
        initVibrator()
        createNotificationChannels()
    }

    private fun initVibrator() {
        vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vibratorManager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vibratorManager?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        PqSessionManager.init(applicationContext)
        val action = intent?.action ?: ACTION_START

        if (action == ACTION_STOP) {
            discoveryManager.unregister()
            cloudMirrorManager?.disconnect()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        if (action == ACTION_DISMISS) {
            dismissCurrentAlert()
            return START_STICKY
        }

        val isRemoteMode = prefs.getInt("app_mode", 0) == 2
        val enableReceiverCloud = prefs.getBoolean("enable_receiver_cloud", false)
        val receiverCloudCode = prefs.getString("receiver_cloud_code", "") ?: ""
        val cloudPairingCode = SecurePrefs.getPairingCode(this)
        
        val activePairingCode = if (isRemoteMode) cloudPairingCode else (if (enableReceiverCloud) receiverCloudCode else "")

        if (activePairingCode.isNotBlank() && cloudMirrorManager == null) {
            Log.d(TAG, "Starting CloudMirrorManager for simultaneous cloud receiving")
            cloudMirrorManager = CloudMirrorManager(
                context = applicationContext,
                onMessageReceived = { payload ->
                    Log.d(TAG, "Receiver got Cloud message")
                    processPayload(payload)
                }
            )
            cloudMirrorManager?.connect(activePairingCode)
        }

        val port = prefs.getInt("listen_port", 8080)

        val notification = buildForegroundNotification(port)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                } else {
                    0
                }
                startForeground(NOTIFICATION_ID, notification, fgsType)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            if (!isRunning || serverSocket == null || serverSocket?.isClosed == true) {
                isRunning = true
                discoveryManager.registerReceiver(port)
                startServer(port)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Receiver startForeground error: ${e.message}")
            isRunning = false
        }

        return START_STICKY
    }

    private fun startServer(port: Int) {
        scope.launch {
            try {
                if (serverSocket == null || serverSocket?.isClosed == true) {
                    serverSocket = ServerSocket(port)
                    Log.d(TAG, "Server socket successfully listening on port $port")
                }

                while (isRunning) {
                    val clientSocket: Socket = try {
                        serverSocket?.accept() ?: break
                    } catch (e: Exception) {
                        if (isRunning) {
                            Log.w(TAG, "accept() temporary error: ${e.message}")
                            delay(500)
                            continue
                        } else {
                            break
                        }
                    }

                    launch {
                        handleClient(clientSocket)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Server exception on port $port: ${e.message}")
            }
        }
    }

    private fun handleClient(socket: Socket) {
        try {
            val localCode = prefs.getString("receiver_cloud_code", "")?.takeIf { it.isNotBlank() }
                ?: SecurePrefs.getPairingCode(this)
            // Only encrypted + authenticated messages are accepted; everything else is dropped.
            val payload = SecureTransport.receive(socket, localCode)
            if (payload != null) {
                val remoteIp = socket.inetAddress.hostAddress
                if (!remoteIp.isNullOrBlank()) {
                    lastTransmitterIp = remoteIp
                }
                processPayload(payload)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error handling client connection")
        } finally {
            try {
                socket.close()
            } catch (ignored: Exception) {}
        }
    }

    @Volatile private var currentCallId: String? = null

    private fun processPayload(payload: CallPayload) {
        // Idempotency guard: ignore duplicate retries (same payload.id) before any side effects.
        if (!OutboxDb.get(applicationContext).markSeenIfNew(payload.id)) {
            Log.d(TAG, "Ignoring duplicate payload (${payload.id})")
            return
        }

        when (payload.status) {
            CallPayload.STATUS_RINGING -> {
                currentCallId = payload.callId
                Log.d(TAG, "Incoming call alert triggered")
                AppLogger.i(this, TAG, "Received RINGING (${payload.callId ?: "legacy"})")
                saveToArchive(ArchiveDb.TYPE_CALL, null, payload.name, null, payload.number)

                // Play system ringtone loudly via STREAM_MUSIC or STREAM_RING
                triggerRingtoneAndVibrate()

                // Display compact heads-up overlay banner
                val canDrawOverlay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    Settings.canDrawOverlays(this)
                } else {
                    true
                }

                if (canDrawOverlay) {
                    overlayManager?.showOverlay(payload.name, payload.number)
                }

                showHeadsUpNotification(payload.name, payload.number)
            }
            CallPayload.STATUS_ANSWERED -> {
                if (payload.callId != null && currentCallId != null && payload.callId != currentCallId) {
                    AppLogger.w(this, TAG, "Ignored stale ANSWERED for ${payload.callId} (active: $currentCallId)")
                    return
                }
                currentCallId = null
                Log.d(TAG, "Call answered on transmitter")
                AppLogger.i(this, TAG, "Received ANSWERED (${payload.callId ?: "legacy"})")
                dismissCurrentAlert()
            }
            CallPayload.STATUS_MISSED -> {
                if (payload.callId != null && currentCallId != null && payload.callId != currentCallId) {
                    AppLogger.w(this, TAG, "Ignored stale MISSED for ${payload.callId} (active: $currentCallId)")
                    return
                }
                currentCallId = null
                Log.d(TAG, "Call missed")
                AppLogger.i(this, TAG, "Received MISSED (${payload.callId ?: "legacy"})")
                dismissCurrentAlert()
            }
            CallPayload.STATUS_ENDED -> {
                if (payload.callId != null && currentCallId != null && payload.callId != currentCallId) {
                    AppLogger.w(this, TAG, "Ignored stale ENDED for ${payload.callId} (active: $currentCallId)")
                    return
                }
                currentCallId = null
                Log.d(TAG, "Call ended or dismissed")
                AppLogger.i(this, TAG, "Received ENDED (${payload.callId ?: "legacy"})")
                dismissCurrentAlert()
            }
            CallPayload.STATUS_NOTIFICATION -> {
                Log.d(TAG, "Received mirrored app notification")
                AppLogger.i(this, TAG, "Received NOTIFICATION from ${payload.appName ?: "app"}")
                showMirroredNotification(payload.appName, payload.title, payload.text, payload.id)
            }
            CallPayload.STATUS_CHAT -> {
                val body = payload.text ?: return
                ChatDb.get(applicationContext).add(payload.id, ChatDb.DIR_IN, body, ts = payload.timestamp)
                AppLogger.i(this, TAG, "Received CHAT (${payload.id})")
                showMirroredNotification(getString(R.string.app_name), getString(R.string.chat_title), body, payload.id)
            }
            CallPayload.STATUS_LOCATION -> {
                val lat = payload.lat ?: return
                val lon = payload.lon ?: return
                if (!LocationHelper.isValidCoordinate(lat, lon)) return
                val label = payload.text ?: getString(R.string.location_shared_label)
                ChatDb.get(applicationContext).add(payload.id, ChatDb.DIR_IN, label, lat, lon, payload.timestamp)
                LocationHistoryDb(applicationContext).record(lat, lon, label, payload.timestamp)
                checkGeofenceAndNotify(lat, lon)
                AppLogger.i(this, TAG, "Received LOCATION (${payload.id})")
                showMirroredNotification(getString(R.string.app_name), label, "%.5f, %.5f".format(java.util.Locale.US, lat, lon), payload.id)
            }
            CallPayload.STATUS_SMS_INCOMING -> {
                val from = payload.number ?: "SMS"
                val body = payload.text ?: return
                saveToArchive(ArchiveDb.TYPE_NOTIFICATION, "SMS", from, body, from)
                AppLogger.i(this, TAG, "Received SMS_INCOMING (${payload.id})")
                showMirroredNotification("SMS", from, body, payload.id)
            }
            CallPayload.STATUS_PQ_HELLO -> {
                val code = prefs.getString("receiver_cloud_code", "")?.takeIf { it.isNotBlank() }
                    ?: SecurePrefs.getPairingCode(this)
                val init = PqSessionManager.handleHelloPayload(applicationContext, payload, code)
                if (init != null) {
                    MessageDispatcher.enqueueAndSchedule(applicationContext, init)
                    AppLogger.i(this, TAG, "PQ Hybrid session established (initiator)")
                }
            }
            CallPayload.STATUS_PQ_INIT -> {
                val code = prefs.getString("receiver_cloud_code", "")?.takeIf { it.isNotBlank() }
                    ?: SecurePrefs.getPairingCode(this)
                if (PqSessionManager.handleInitPayload(applicationContext, payload, code)) {
                    AppLogger.i(this, TAG, "PQ Hybrid session established (responder)")
                }
            }
            CallPayload.STATUS_CMD_REQUEST_LOCATION -> {
                AppLogger.i(this, TAG, "Received GPS request from Controller")
                sendCurrentLocationNow(getString(R.string.location_shared_label))
            }
            CallPayload.STATUS_CMD_SET_GPS_TRACKING -> {
                val enable = payload.text.equals("on", ignoreCase = true)
                prefs.edit().putBoolean("auto_gps_enabled", enable).apply()
                AppLogger.i(this, TAG, "Controller set auto GPS tracking: $enable")
                startOrStopAutoGpsLoop()
            }
        }
    }

    private fun checkGeofenceAndNotify(lat: Double, lon: Double) {
        val enabled = prefs.getBoolean("geofence_enabled", false)
        if (!enabled) return
        val centerLat = prefs.getFloat("geofence_lat", 0f).toDouble()
        val centerLon = prefs.getFloat("geofence_lon", 0f).toDouble()
        val radius = prefs.getFloat("geofence_radius", 250f).toDouble()
        val cfg = GeofenceHelper.GeofenceConfig(enabled, centerLat, centerLon, radius)
        val wasInside = if (prefs.contains("geofence_inside")) prefs.getBoolean("geofence_inside", false) else null
        val (nowInside, transition) = GeofenceHelper.detectTransition(wasInside, lat, lon, cfg)
        prefs.edit().putBoolean("geofence_inside", nowInside).apply()
        when (transition) {
            GeofenceHelper.Transition.ENTER -> {
                AppLogger.i(this, TAG, "Geofence ENTER")
                showMirroredNotification(getString(R.string.app_name), getString(R.string.geofence_enter_title), "%.5f, %.5f".format(java.util.Locale.US, lat, lon))
            }
            GeofenceHelper.Transition.EXIT -> {
                AppLogger.i(this, TAG, "Geofence EXIT")
                showMirroredNotification(getString(R.string.app_name), getString(R.string.geofence_exit_title), "%.5f, %.5f".format(java.util.Locale.US, lat, lon))
            }
            GeofenceHelper.Transition.NONE -> {}
        }
    }

    private var autoGpsJob: kotlinx.coroutines.Job? = null

    private fun startOrStopAutoGpsLoop() {
        PqSessionManager.init(applicationContext)
        autoGpsJob?.cancel()
        if (!prefs.getBoolean("auto_gps_enabled", false)) return
        autoGpsJob = scope.launch {
            while (isRunning && prefs.getBoolean("auto_gps_enabled", false)) {
                sendCurrentLocationNow("Auto GPS")
                delay(5 * 60 * 1000L)
            }
        }
    }

    private fun sendCurrentLocationNow(label: String) {
        scope.launch {
            val loc = LocationHelper.getLastBestLocation(applicationContext) ?: return@launch
            if (!LocationHelper.isValidCoordinate(loc.latitude, loc.longitude)) return@launch
            val outPayload = CallPayload(
                status = CallPayload.STATUS_LOCATION,
                text = label,
                lat = loc.latitude,
                lon = loc.longitude
            )
            MessageDispatcher.dispatchNow(applicationContext, outPayload)
        }
    }

    private fun saveToArchive(type: String, app: String?, title: String?, body: String?, number: String?) {
        if (!prefs.getBoolean("enable_archive", true)) return
        try {
            ArchiveDb.get(applicationContext).add(type, app, title, body, number)
        } catch (e: Exception) {
            Log.e(TAG, "Archive save failed")
        }
    }

    private fun showMirroredNotification(appName: String?, title: String?, text: String?, eventId: String? = null) {
        val prefs = getSharedPreferences("call_mirror_prefs", Context.MODE_PRIVATE)
        val shouldReceiveNotifications = prefs.getBoolean("mirror_notifications", true)
        if (!shouldReceiveNotifications) return
        saveToArchive(ArchiveDb.TYPE_NOTIFICATION, appName, title, text, null)

        val nm = getSystemService(NotificationManager::class.java)
        val notifChannelId = "mirrored_app_notifications"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                notifChannelId,
                "Mirrored App Notifications",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Shows notifications mirrored from primary phone (WhatsApp, SMS, etc.)"
                enableVibration(true)
            }
            nm?.createNotificationChannel(channel)
        }

        val displayTitle = if (!appName.isNullOrBlank()) "$appName • ${title ?: ""}" else (title ?: "Mirrored Notification")
        val notification = NotificationCompat.Builder(this, notifChannelId)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(displayTitle)
            .setContentText(text ?: "")
            .setStyle(NotificationCompat.BigTextStyle().bigText(text ?: ""))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .build()

        val stableId = if (!eventId.isNullOrBlank()) {
            20000 + (eventId.hashCode() and 0x3fffffff)
        } else {
            System.currentTimeMillis().toInt()
        }
        nm?.notify(stableId, notification)
    }

    @Synchronized
    private fun dismissCurrentAlert() {
        stopRingtoneAndVibrate()
        overlayManager?.dismissOverlay()
        val nm = getSystemService(NotificationManager::class.java)
        nm?.cancel(ALERT_NOTIFICATION_ID)
        sendBroadcast(Intent(CallAlertActivity.ACTION_DISMISS_ALERT).setPackage(packageName))
    }

    @Synchronized
    private fun triggerRingtoneAndVibrate() {
        val soundEnabled = prefs.getBoolean("enable_sound", true)
        val vibrationEnabled = prefs.getBoolean("enable_vibration", true)

        if (soundEnabled) {
            try {
                // If already playing cleanly, do not start a duplicate instance!
                if (mediaPlayer?.isPlaying == true || currentRingtone?.isPlaying == true) {
                    Log.d(TAG, "Ringtone is already actively playing, skipping duplicate start")
                    return
                }
                stopRingtone()

                var ringtoneUri = RingtoneManager.getActualDefaultRingtoneUri(applicationContext, RingtoneManager.TYPE_RINGTONE)
                if (ringtoneUri == null) {
                    ringtoneUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                        ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                }

                var playedSuccessfully = false
                try {
                    val player = MediaPlayer()
                    player.setDataSource(applicationContext, ringtoneUri)
                    player.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .setLegacyStreamType(AudioManager.STREAM_RING)
                            .build()
                    )
                    player.isLooping = true
                    player.prepare()
                    player.start()
                    mediaPlayer = player
                    playedSuccessfully = true
                    Log.d(TAG, "Ringtone started via MediaPlayer")
                } catch (mpException: Exception) {
                    Log.w(TAG, "MediaPlayer failed (${mpException.message}), falling back to RingtoneManager")
                }

                if (!playedSuccessfully) {
                    val ringtone = RingtoneManager.getRingtone(applicationContext, ringtoneUri)
                    if (ringtone != null) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                            ringtone.audioAttributes = AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .setLegacyStreamType(AudioManager.STREAM_RING)
                                .build()
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            ringtone.isLooping = true
                        }
                        ringtone.play()
                        currentRingtone = ringtone
                        Log.d(TAG, "Ringtone started via RingtoneManager fallback")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error playing ringtone: ${e.message}")
            }
        }

        if (vibrationEnabled) {
            try {
                val pattern = longArrayOf(0, 1000, 800, 1000, 800)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator?.vibrate(VibrationEffect.createWaveform(pattern, 0))
                } else {
                    @Suppress("DEPRECATION")
                    vibrator?.vibrate(pattern, 0)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error triggering vibration: ${e.message}")
            }
        }
    }

    @Synchronized
    private fun stopRingtone() {
        try {
            mediaPlayer?.let {
                if (it.isPlaying) {
                    it.stop()
                }
                it.reset()
                it.release()
            }
        } catch (ignored: Exception) {}
        mediaPlayer = null

        try {
            currentRingtone?.let {
                if (it.isPlaying) {
                    it.stop()
                }
            }
        } catch (ignored: Exception) {}
        currentRingtone = null
    }

    @Synchronized
    private fun stopRingtoneAndVibrate() {
        stopRingtone()
        try {
            vibrator?.cancel()
        } catch (ignored: Exception) {}
    }

    private fun showHeadsUpNotification(name: String?, number: String?) {
        val stopIntent = Intent(this, ReceiverService::class.java).apply {
            action = ACTION_DISMISS
        }
        val dismissPendingIntent = PendingIntent.getService(
            this,
            99,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val fullScreenIntent = Intent(this, CallAlertActivity::class.java).apply {
            putExtra(CallAlertActivity.EXTRA_CALLER_NAME, name)
            putExtra(CallAlertActivity.EXTRA_CALLER_NUMBER, number)
            putExtra(CallAlertActivity.EXTRA_CALL_ID, currentCallId)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val fullScreenPendingIntent = PendingIntent.getActivity(
            this,
            100,
            fullScreenIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notificationManager = getSystemService(NotificationManager::class.java)
        val builder = NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(name ?: getString(R.string.notif_incoming_call_title))
            .setContentText(number ?: getString(R.string.notif_incoming_call_text))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setAutoCancel(true)
            .addAction(android.R.drawable.ic_lock_silent_mode, getString(R.string.notif_silence), dismissPendingIntent)

        val canUseFullScreen = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
            (notificationManager?.canUseFullScreenIntent() == true)
        if (canUseFullScreen) {
            builder.setFullScreenIntent(fullScreenPendingIntent, true)
        } else {
            AppLogger.w(this, TAG, "Full-screen intent permission denied on Android 14+; using high-priority notification")
        }

        notificationManager?.notify(ALERT_NOTIFICATION_ID, builder.build())
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            // Remove legacy English-named channels so users see localized v2 channels.
            runCatching { manager?.deleteNotificationChannel("receiver_service_channel") }
            runCatching { manager?.deleteNotificationChannel("receiver_call_alert_channel") }

            val serviceChannel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.channel_rx_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.channel_rx_desc)
            }

            val alertChannel = NotificationChannel(
                ALERT_CHANNEL_ID,
                getString(R.string.channel_alert_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = getString(R.string.channel_alert_desc)
                setBypassDnd(true)
                enableVibration(false)
                setSound(null, null)
            }

            manager?.createNotificationChannel(serviceChannel)
            manager?.createNotificationChannel(alertChannel)
        }
    }

    private fun buildForegroundNotification(port: Int): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = Intent(this, ReceiverService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            2,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notif_rx_title))
            .setContentText(getString(R.string.notif_rx_text, port))
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentIntent(pendingIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, getString(R.string.notif_rx_stop), stopPendingIntent)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        discoveryManager.unregister()
        stopRingtoneAndVibrate()
        overlayManager?.dismissOverlay()
        try {
            serverSocket?.close()
        } catch (ignored: Exception) {}
        job.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
