package com.example.callmirror

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.IBinder
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.net.Socket

class TransmitterService : Service() {

    private val job = SupervisorJob()
    private val scope = CoroutineScope(Dispatchers.IO + job)
    private lateinit var prefs: SharedPreferences

    companion object {
        const val TAG = "TransmitterService"
        const val CHANNEL_ID = "transmitter_service_channel"
        const val NOTIFICATION_ID = 1001

        const val ACTION_START = "com.example.callmirror.TRANSMITTER_START"
        const val ACTION_STOP = "com.example.callmirror.TRANSMITTER_STOP"
        const val ACTION_SEND_CALL_STATE = "com.example.callmirror.TRANSMITTER_SEND"

        const val EXTRA_STATE = "extra_state"
        const val EXTRA_NUMBER = "extra_number"

        var isRunning = false
            private set

        var instance: TransmitterService? = null
            private set

        fun broadcastNotificationPayload(payload: CallPayload) {
            instance?.dispatchNotificationPayload(payload)
        }
    }

    private var cloudMirrorManager: CloudMirrorManager? = null
    private val callStateMachine = CallStateMachine()

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = getSharedPreferences("call_mirror_prefs", Context.MODE_PRIVATE)
        createNotificationChannel()

        val isRemoteMode = prefs.getInt("app_mode", 0) == 2 // MODE_REMOTE
        val pairingCode = SecurePrefs.getPairingCode(this)

        if (isRemoteMode && pairingCode.isNotBlank()) {
            cloudMirrorManager = CloudMirrorManager(
                context = applicationContext,
                onMessageReceived = { payload -> handleRemoteCommand(payload) }
            )
            cloudMirrorManager?.connect(pairingCode)
        }
    }

    private var autoGpsJob: kotlinx.coroutines.Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START

        if (action == ACTION_STOP) {
            autoGpsJob?.cancel()
            cloudMirrorManager?.disconnect()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        if (action == ACTION_SEND_CALL_STATE) {
            val state = intent?.getStringExtra(EXTRA_STATE) ?: ""
            val number = intent?.getStringExtra(EXTRA_NUMBER)
            handleCallStateChange(state, number)
            return START_STICKY
        }

        // Start Foreground Service
        val notification = buildNotification(getString(R.string.notif_tx_text))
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
            isRunning = true
            startCommandListener()
            startOrStopAutoGpsLoop()

            val enableCloudTransmit = prefs.getBoolean("enable_cloud_transmit", true)
            val pairingCode = SecurePrefs.getPairingCode(this)
            if (enableCloudTransmit && pairingCode.isNotBlank() && cloudMirrorManager == null) {
                Log.d(TAG, "Starting CloudMirrorManager for Transmitter")
                cloudMirrorManager = CloudMirrorManager(
                    context = applicationContext,
                    onMessageReceived = { payload -> handleRemoteCommand(payload) }
                )
                cloudMirrorManager?.connect(pairingCode)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not startForeground: ${e.message}")
            isRunning = false
        }

        return START_STICKY
    }

    private fun startOrStopAutoGpsLoop() {
        PqSessionManager.init(applicationContext)
        autoGpsJob?.cancel()
        val enabled = prefs.getBoolean("auto_gps_enabled", false)
        if (!enabled) return
        autoGpsJob = scope.launch {
            AppLogger.i(applicationContext, TAG, "Auto GPS loop started (interval=5m)")
            while (isRunning && prefs.getBoolean("auto_gps_enabled", false)) {
                sendCurrentLocationNow("Auto GPS")
                kotlinx.coroutines.delay(5 * 60 * 1000L)
            }
        }
    }

    private fun sendCurrentLocationNow(label: String) {
        scope.launch {
            val loc = LocationHelper.getLastBestLocation(applicationContext) ?: return@launch
            if (!LocationHelper.isValidCoordinate(loc.latitude, loc.longitude)) return@launch
            val payload = CallPayload(
                status = CallPayload.STATUS_LOCATION,
                text = label,
                lat = loc.latitude,
                lon = loc.longitude
            )
            MessageDispatcher.dispatchNow(applicationContext, payload)
            LocationHistoryDb(applicationContext).record(loc.latitude, loc.longitude, label)
            AppLogger.i(applicationContext, TAG, "Sent automatic GPS location (${payload.id})")
        }
    }

    private fun handleRemoteCommand(payload: CallPayload) {
        if (!OutboxDb.get(applicationContext).markSeenIfNew(payload.id)) return
        when (payload.status) {
            CallPayload.STATUS_PQ_HELLO -> {
                val code = SecurePrefs.getPairingCode(applicationContext)
                val init = PqSessionManager.handleHelloPayload(applicationContext, payload, code)
                if (init != null) {
                    MessageDispatcher.enqueueAndSchedule(applicationContext, init)
                    AppLogger.i(applicationContext, TAG, "PQ Hybrid session established (initiator)")
                }
            }
            CallPayload.STATUS_PQ_INIT -> {
                val code = SecurePrefs.getPairingCode(applicationContext)
                if (PqSessionManager.handleInitPayload(applicationContext, payload, code)) {
                    AppLogger.i(applicationContext, TAG, "PQ Hybrid session established (responder)")
                }
            }
            CallPayload.STATUS_SMS_SEND -> {
                val ok = SmsGateway.sendSms(applicationContext, payload.number, payload.text)
                AppLogger.i(applicationContext, TAG, "Remote SMS_SEND handled: ok=$ok")
            }
            CallPayload.STATUS_REJECT -> {
                Log.d(TAG, "Received authenticated REJECT command")
                AppLogger.i(applicationContext, TAG, "Received remote REJECT command")
                rejectIncomingCall()
            }
            CallPayload.STATUS_CMD_REQUEST_LOCATION -> {
                AppLogger.i(applicationContext, TAG, "Received remote GPS request from Receiver")
                sendCurrentLocationNow(getString(R.string.location_shared_label))
            }
            CallPayload.STATUS_CMD_SET_GPS_TRACKING -> {
                val enable = payload.text.equals("on", ignoreCase = true)
                prefs.edit().putBoolean("auto_gps_enabled", enable).apply()
                AppLogger.i(applicationContext, TAG, "Receiver set auto GPS tracking: $enable")
                startOrStopAutoGpsLoop()
            }
            CallPayload.STATUS_CHAT -> {
                val body = payload.text ?: return
                ChatDb.get(applicationContext).add(payload.id, ChatDb.DIR_IN, body, ts = payload.timestamp)
                AppLogger.i(applicationContext, TAG, "Received CHAT (${payload.id})")
            }
            CallPayload.STATUS_LOCATION -> {
                val lat = payload.lat ?: return
                val lon = payload.lon ?: return
                if (!LocationHelper.isValidCoordinate(lat, lon)) return
                ChatDb.get(applicationContext).add(
                    payload.id, ChatDb.DIR_IN, payload.text ?: getString(R.string.location_shared_label), lat, lon, payload.timestamp
                )
            }
        }
    }

    private var commandServerSocket: java.net.ServerSocket? = null

    private fun startCommandListener() {
        val cmdPort = prefs.getInt("transmitter_cmd_port", 8081)
        scope.launch {
            try {
                commandServerSocket?.close()
                commandServerSocket = java.net.ServerSocket(cmdPort)
                Log.d(TAG, "Transmitter command listener started on port $cmdPort")

                while (isRunning) {
                    val clientSocket = try {
                        commandServerSocket?.accept() ?: break
                    } catch (e: Exception) {
                        break
                    }

                    launch {
                        handleCommandClient(clientSocket)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Command listener exception on port $cmdPort: ${e.message}")
            }
        }
    }

    private fun handleCommandClient(socket: Socket) {
        try {
            val code = SecurePrefs.getPairingCode(this)
            val payload = SecureTransport.receive(socket, code) ?: return
            handleRemoteCommand(payload)
        } catch (e: Exception) {
            Log.e(TAG, "Error handling command: ${e.message}")
        } finally {
            try {
                socket.close()
            } catch (ignored: Exception) {}
        }
    }

    private fun rejectIncomingCall() {
        Log.d(TAG, "Rejecting incoming phone call via TelecomManager...")
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val telecomManager = getSystemService(Context.TELECOM_SERVICE) as? android.telecom.TelecomManager
                if (androidx.core.content.ContextCompat.checkSelfPermission(
                        this,
                        android.Manifest.permission.ANSWER_PHONE_CALLS
                    ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                ) {
                    @Suppress("DEPRECATION")
                    telecomManager?.endCall()
                    Log.d(TAG, "telecomManager.endCall() executed successfully")
                } else {
                    Log.w(TAG, "ANSWER_PHONE_CALLS permission not granted on transmitter")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to end call: ${e.message}")
        }
    }

    private fun handleCallStateChange(stateStr: String, number: String?) {
        scope.launch {
            val transition = callStateMachine.onStateChanged(stateStr) ?: return@launch
            val payload = if (transition.status == CallPayload.STATUS_RINGING) {
                val callerName = if (!number.isNullOrBlank()) {
                    ContactUtils.getContactName(applicationContext, number)
                } else null
                CallPayload(
                    status = CallPayload.STATUS_RINGING,
                    number = number ?: "Unknown",
                    name = callerName ?: number ?: "Unknown Caller",
                    callId = transition.callId
                )
            } else {
                CallPayload(
                    status = transition.status,
                    callId = transition.callId
                )
            }
            MessageDispatcher.dispatchNow(applicationContext, payload)
            Log.d(TAG, "Dispatched ${payload.status} (${transition.callId}) via MessageDispatcher")
        }
    }

    private fun sendPayload(ip: String, port: Int, payload: CallPayload) {
        val code = SecurePrefs.getPairingCode(this)
        SecureTransport.send(ip, port, payload, code)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.channel_tx_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.channel_tx_desc)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = Intent(this, TransmitterService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notif_tx_title))
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentIntent(pendingIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, getString(R.string.notif_tx_stop), stopPendingIntent)
            .setOngoing(true)
            .build()
    }

    fun dispatchNotificationPayload(payload: CallPayload) {
        scope.launch {
            MessageDispatcher.dispatchNow(applicationContext, payload)
            Log.d(TAG, "Dispatched NOTIFICATION (${payload.id}) via MessageDispatcher")
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instance == this) {
            instance = null
        }
        isRunning = false
        try {
            commandServerSocket?.close()
        } catch (ignored: Exception) {}
        job.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
