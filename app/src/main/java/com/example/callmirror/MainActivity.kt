package com.example.callmirror

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.example.callmirror.databinding.ActivityMainBinding
import com.google.android.material.tabs.TabLayout
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeEncoder
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.IOException

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: SharedPreferences
    private var currentMode = MODE_TRANSMITTER

    private var pendingScreenMode = ScreenShareService.MODE_LOCAL

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) launchQrScanner()
        else Toast.makeText(this, getString(R.string.camera_permission_needed), Toast.LENGTH_LONG).show()
    }

    private val qrScanLauncher = registerForActivityResult(ScanContract()) { result ->
        val contents = result.contents ?: return@registerForActivityResult
        handleScannedQr(contents)
    }

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            val isCloud = pendingScreenMode == ScreenShareService.MODE_CLOUD
            val ip = getCombinedIps().split("[,;\\s]+".toRegex()).firstOrNull { it.isNotBlank() }
            if (!isCloud && ip.isNullOrBlank()) {
                Toast.makeText(this, getString(R.string.toast_enter_ip_or_cloud), Toast.LENGTH_SHORT).show()
            } else {
                val svc = Intent(this, ScreenShareService::class.java).apply {
                    putExtra(ScreenShareService.EXTRA_RESULT_CODE, result.resultCode)
                    putExtra(ScreenShareService.EXTRA_DATA, data)
                    putExtra(ScreenShareService.EXTRA_MODE, pendingScreenMode)
                    putExtra(ScreenShareService.EXTRA_TARGET, ip ?: "")
                }
                ContextCompat.startForegroundService(this, svc)
                val msg = if (isCloud) {
                    getString(R.string.toast_screen_share_started_cloud)
                } else {
                    getString(R.string.toast_screen_share_started_local)
                }
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                binding.root.postDelayed({ updateScreenShareButton() }, 700)
            }
        } else {
            Toast.makeText(this, getString(R.string.toast_screen_share_cancelled), Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        const val MODE_TRANSMITTER = 0
        const val MODE_RECEIVER = 1
        const val MODE_REMOTE = 2

        const val PREFS_KEY_MODE = "app_mode"
        const val PREFS_KEY_RECEIVER_IP = "receiver_ip"
        const val PREFS_KEY_RECEIVER_PORT = "receiver_port"
        const val PREFS_KEY_LISTEN_PORT = "listen_port"
        const val PREFS_KEY_SOUND = "enable_sound"
        const val PREFS_KEY_VIBRATION = "enable_vibration"
        const val PREFS_KEY_PAIRING_CODE = "cloud_pairing_code"
        const val PREFS_KEY_CLOUD_ROLE = "cloud_role" // 0: Transmitter, 1: Receiver
        const val PREFS_KEY_MIRROR_NOTIFICATIONS = "mirror_notifications"
    }

    private val requestPermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val allGranted = permissions.entries.all { it.value }
        if (allGranted) {
            Toast.makeText(this, getString(R.string.toast_perms_granted), Toast.LENGTH_SHORT).show()
            updateUiState()
        } else {
            Toast.makeText(this, getString(R.string.toast_perms_missing), Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyGlassTheme()

        prefs = getSharedPreferences("call_mirror_prefs", Context.MODE_PRIVATE)
        currentMode = prefs.getInt(PREFS_KEY_MODE, MODE_TRANSMITTER)

        setupListeners()
        loadSavedPreferences()
        updateUiState()
    }

    override fun onResume() {
        super.onResume()
        refreshLocalIp()
        updateUiState()
        updateScreenShareButton()
    }

    private fun setupListeners() {
        binding.tabLayoutMode.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                currentMode = tab?.position ?: MODE_TRANSMITTER
                prefs.edit().putInt(PREFS_KEY_MODE, currentMode).apply()
                updateUiState()
            }
            override fun onTabUnselected(tab: TabLayout.Tab?) {}
            override fun onTabReselected(tab: TabLayout.Tab?) {}
        })

        binding.tabLayoutMode.getTabAt(currentMode)?.select()

        binding.btnToggleService.setOnClickListener {
            toggleActiveService()
        }

        binding.btnShareScreen.setOnClickListener {
            if (ScreenShareService.isRunning) {
                startService(Intent(this, ScreenShareService::class.java).setAction(ScreenShareService.ACTION_STOP))
                binding.root.postDelayed({ updateScreenShareButton() }, 700)
            } else {
                if (!requireStrongCode()) return@setOnClickListener
                if (getCombinedIps().isBlank()) {
                    Toast.makeText(this, getString(R.string.toast_screen_share_ip), Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                saveInputs()
                pendingScreenMode = ScreenShareService.MODE_LOCAL
                val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                screenCaptureLauncher.launch(mpm.createScreenCaptureIntent())
            }
        }

        binding.btnShareScreenCloud.setOnClickListener {
            if (ScreenShareService.isRunning) {
                startService(Intent(this, ScreenShareService::class.java).setAction(ScreenShareService.ACTION_STOP))
                binding.root.postDelayed({ updateScreenShareButton() }, 700)
            } else {
                if (!requireStrongCode()) return@setOnClickListener
                saveInputs()
                pendingScreenMode = ScreenShareService.MODE_CLOUD
                val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                screenCaptureLauncher.launch(mpm.createScreenCaptureIntent())
            }
        }

        binding.btnViewScreen.setOnClickListener {
            startActivity(Intent(this, ScreenViewActivity::class.java))
        }

        binding.btnOpenArchive.setOnClickListener {
            startActivity(Intent(this, ArchiveActivity::class.java))
        }

        binding.btnOpenLog.setOnClickListener {
            startActivity(Intent(this, LogActivity::class.java))
        }

        binding.switchArchive.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("enable_archive", isChecked).apply()
        }

        binding.btnTestMirror.setOnClickListener {
            sendTestCallSignal()
        }

        binding.btnOverlayPermission.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            }
        }

        binding.switchSound.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(PREFS_KEY_SOUND, isChecked).apply()
        }

        binding.switchVibration.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(PREFS_KEY_VIBRATION, isChecked).apply()
        }

        binding.switchEnableCloudTransmit.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("enable_cloud_transmit", isChecked).apply()
        }

        binding.switchMirrorNotifications.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(PREFS_KEY_MIRROR_NOTIFICATIONS, isChecked).apply()
            updateUiState()
        }

        binding.switchEnableCloudReceive.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("enable_receiver_cloud", isChecked).apply()
        }

        binding.btnNotificationAccessPermission.setOnClickListener {
            val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            startActivity(intent)
        }

        binding.btnGenerateCode.setOnClickListener {
            val newCode = CryptoUtils.generateStrongCode()
            binding.etPairingCode.setText(newCode)
            binding.etReceiverCloudCode.setText(newCode)
            saveInputs()
            Toast.makeText(this, getString(R.string.toast_code_generated), Toast.LENGTH_LONG).show()
        }

        binding.btnCopyCode.setOnClickListener {
            val code = binding.etPairingCode.text.toString().trim()
            if (code.isNotBlank()) {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                val clip = android.content.ClipData.newPlainText("CallMirror Code", code)
                clipboard.setPrimaryClip(clip)
                Toast.makeText(this, getString(R.string.toast_code_copied), Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnShowPairingQr.setOnClickListener {
            showPairingQrDialog()
        }

        binding.btnScanPairingQr.setOnClickListener {
            val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
            if (granted) launchQrScanner()
            else cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }

        binding.btnDiscoverReceivers.setOnClickListener {
            startMdnsDiscovery()
        }

        binding.btnAdvancedSettings.setOnClickListener {
            showAdvancedSettingsDialog()
        }

        binding.btnOpenChat.setOnClickListener {
            startActivity(Intent(this, ChatActivity::class.java))
        }

        binding.btnThemePicker.setOnClickListener {
            showThemePickerDialog()
        }

        binding.btnPermissionsInfo.setOnClickListener {
            showPermissionsInfoDialog()
        }

        PqSessionManager.init(applicationContext)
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

        binding.btnStartPqHandshake.setOnClickListener {
            if (!requireStrongCode()) return@setOnClickListener
            val hello = PqSessionManager.createHelloPayload(this)
            MessageDispatcher.enqueueAndSchedule(this, hello)
            AppLogger.i(this, "PQ", "Queued STATUS_PQ_HELLO (${hello.id})")
            Toast.makeText(this, getString(R.string.toast_pq_hello_sent), Toast.LENGTH_LONG).show()
        }

        binding.switchSmsGateway.isChecked = SmsGateway.isEnabled(this)
        binding.switchSmsGateway.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(SmsGateway.PREF_SMS_GATEWAY_ENABLED, isChecked).apply()
            if (isChecked) {
                val missing = arrayOf(
                    Manifest.permission.SEND_SMS,
                    Manifest.permission.RECEIVE_SMS
                ).filter {
                    ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
                }
                if (missing.isNotEmpty()) {
                    requestPermissionsLauncher.launch(missing.toTypedArray())
                }
            }
        }

        binding.switchAutoGps.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("auto_gps_enabled", isChecked).apply()
            if (isChecked) {
                val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                if (!fine && !coarse) {
                    requestPermissionsLauncher.launch(
                        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                    )
                }
            }
        }

        binding.switchRemoteGpsTracking.setOnCheckedChangeListener { _, isChecked ->
            val payload = CallPayload(
                status = CallPayload.STATUS_CMD_SET_GPS_TRACKING,
                text = if (isChecked) "on" else "off"
            )
            sendRemoteCommandToTransmitter(payload)
            Toast.makeText(
                this,
                getString(if (isChecked) R.string.toast_gps_tracking_on else R.string.toast_gps_tracking_off),
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.btnRequestLocation.setOnClickListener {
            sendRemoteCommandToTransmitter(CallPayload(status = CallPayload.STATUS_CMD_REQUEST_LOCATION))
            Toast.makeText(this, getString(R.string.toast_gps_request_sent), Toast.LENGTH_SHORT).show()
        }
    }

    private fun sendRemoteCommandToTransmitter(payload: CallPayload) {
        val code = SecurePrefs.getPairingCode(this).ifBlank { currentCode() }
        if (!CryptoUtils.isStrongCode(code)) {
            requireStrongCode()
            return
        }
        val endpoint = CloudConfig.resolve(this)
        val txIp = ReceiverService.lastTransmitterIp
        val cmdPort = prefs.getInt("transmitter_cmd_port", 8081)
        CoroutineScope(Dispatchers.IO).launch {
            if (!txIp.isNullOrBlank()) {
                SecureTransport.send(txIp, cmdPort, payload, code, 2500)
            }
            CloudMirrorManager.publishOnce(code, payload, endpoint)
        }
        AppLogger.i(this, "RemoteCmd", "Sent ${payload.status} (${payload.id})")
    }

    private fun loadSavedPreferences() {
        val detectedClientIp = NetworkUtils.getConnectedHotspotClientIp()
        val savedIp = prefs.getString(PREFS_KEY_RECEIVER_IP, null) ?: detectedClientIp ?: ""
        val savedPort = prefs.getInt(PREFS_KEY_RECEIVER_PORT, 8080)

        // Split saved IP string across the 4 fields
        val ipList = savedIp.split("[,;\\s]+".toRegex()).filter { it.isNotBlank() }
        binding.etIpAddress1.setText(ipList.getOrNull(0) ?: savedIp)
        binding.etIpAddress2.setText(ipList.getOrNull(1) ?: "")
        binding.etIpAddress3.setText(ipList.getOrNull(2) ?: "")
        binding.etIpAddress4.setText(ipList.getOrNull(3) ?: "")

        binding.etPort.setText(savedPort.toString())

        val savedCode = SecurePrefs.getPairingCode(this)
        binding.etPairingCode.setText(savedCode)

        val enableCloudTransmit = prefs.getBoolean("enable_cloud_transmit", true)
        binding.switchEnableCloudTransmit.isChecked = enableCloudTransmit
        binding.layoutCloudTransmitCodeBox.visibility = View.VISIBLE

        binding.switchArchive.isChecked = prefs.getBoolean("enable_archive", true)
        binding.switchAutoGps.isChecked = prefs.getBoolean("auto_gps_enabled", false)
        binding.switchSound.isChecked = prefs.getBoolean(PREFS_KEY_SOUND, true)
        binding.switchVibration.isChecked = prefs.getBoolean(PREFS_KEY_VIBRATION, true)
        binding.switchMirrorNotifications.isChecked = prefs.getBoolean(PREFS_KEY_MIRROR_NOTIFICATIONS, true)

        val enableRecCloud = prefs.getBoolean("enable_receiver_cloud", false)
        binding.switchEnableCloudReceive.isChecked = enableRecCloud
        binding.layoutReceiverCloudCode.visibility = View.VISIBLE
        binding.etReceiverCloudCode.setText(prefs.getString("receiver_cloud_code", savedCode))
    }

    private fun refreshLocalIp() {
        val localIp = NetworkUtils.getLocalIpAddress(this)
        if (localIp != null) {
            binding.tvDeviceIp.text = getString(R.string.ip_label, localIp)
        } else {
            binding.tvDeviceIp.text = getString(R.string.ip_offline)
        }
    }

    private fun getCombinedIps(): String {
        return listOf(
            binding.etIpAddress1.text.toString().trim(),
            binding.etIpAddress2.text.toString().trim(),
            binding.etIpAddress3.text.toString().trim(),
            binding.etIpAddress4.text.toString().trim()
        ).filter { it.isNotBlank() }.joinToString(", ")
    }

    private fun saveInputs() {
        val combinedIps = getCombinedIps()
        val port = binding.etPort.text.toString().trim().toIntOrNull() ?: 8080
        val code = binding.etPairingCode.text.toString().trim().uppercase()
        val recCloudCode = binding.etReceiverCloudCode.text.toString().trim().uppercase()

        val editor = prefs.edit()
        SecurePrefs.setPairingCode(this, code)
        editor.putString("receiver_cloud_code", recCloudCode.ifBlank { code })
        editor.putBoolean("enable_cloud_transmit", binding.switchEnableCloudTransmit.isChecked)
        editor.putBoolean("enable_receiver_cloud", binding.switchEnableCloudReceive.isChecked)

        if (currentMode == MODE_TRANSMITTER) {
            editor.putString(PREFS_KEY_RECEIVER_IP, combinedIps)
            editor.putInt(PREFS_KEY_RECEIVER_PORT, port)
        } else if (currentMode == MODE_RECEIVER) {
            editor.putInt(PREFS_KEY_LISTEN_PORT, port)
        }
        editor.apply()
    }

    private fun updateUiState() {
        refreshLocalIp()

        when (currentMode) {
            MODE_TRANSMITTER -> {
                binding.tvModeHeader.text = getString(R.string.tx_mode_header)
                binding.tvModeDescription.text = getString(R.string.tx_mode_desc)
                binding.tilIpAddress.visibility = View.VISIBLE
                binding.tilPort.visibility = View.VISIBLE
                binding.layoutCloudSettings.visibility = View.VISIBLE
                binding.layoutReceiverToggles.visibility = View.GONE
                binding.btnTestMirror.visibility = View.VISIBLE
                binding.btnShareScreen.visibility = View.VISIBLE
                binding.btnShareScreenCloud.visibility = View.VISIBLE
                binding.btnOverlayPermission.visibility = View.GONE

                val isRunning = TransmitterService.isRunning
                if (isRunning) {
                    binding.viewStatusDot.backgroundTintList = ContextCompat.getColorStateList(this, R.color.accent_green)
                    binding.tvStatusTitle.text = getString(R.string.tx_active_title)
                    binding.tvStatusSubtitle.text = getString(R.string.tx_active_subtitle)
                    binding.btnToggleService.text = getString(R.string.btn_stop_tx)
                    binding.btnToggleService.backgroundTintList = ContextCompat.getColorStateList(this, R.color.accent_red)
                } else {
                    binding.viewStatusDot.backgroundTintList = ContextCompat.getColorStateList(this, R.color.accent_amber)
                    binding.tvStatusTitle.text = getString(R.string.tx_stopped_title)
                    binding.tvStatusSubtitle.text = getString(R.string.tx_stopped_subtitle)
                    binding.btnToggleService.text = getString(R.string.btn_start_tx)
                    binding.btnToggleService.backgroundTintList = android.content.res.ColorStateList.valueOf(ThemePrefs.getCurrent(this).accent)
                }
            }
            MODE_RECEIVER -> {
                binding.tvModeHeader.text = getString(R.string.rx_mode_header)
                binding.tvModeDescription.text = getString(R.string.rx_mode_desc)
                binding.tilIpAddress.visibility = View.GONE
                binding.tilPort.visibility = View.VISIBLE
                binding.layoutCloudSettings.visibility = View.GONE
                binding.layoutReceiverToggles.visibility = View.VISIBLE
                binding.btnTestMirror.visibility = View.GONE
                binding.btnShareScreen.visibility = View.GONE
                binding.btnShareScreenCloud.visibility = View.GONE

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    val hasOverlay = Settings.canDrawOverlays(this)
                    binding.btnOverlayPermission.visibility = if (hasOverlay) View.GONE else View.VISIBLE
                }

                val isRunning = ReceiverService.isRunning
                val listenPort = prefs.getInt(PREFS_KEY_LISTEN_PORT, 8080)
                if (isRunning) {
                    binding.viewStatusDot.backgroundTintList = ContextCompat.getColorStateList(this, R.color.accent_green)
                    binding.tvStatusTitle.text = getString(R.string.rx_active_title)
                    val isCloudActive = prefs.getBoolean("enable_receiver_cloud", false)
                    binding.tvStatusSubtitle.text = if (isCloudActive) {
                        getString(R.string.rx_active_subtitle_cloud, listenPort)
                    } else {
                        getString(R.string.rx_active_subtitle_local, listenPort)
                    }
                    binding.btnToggleService.text = getString(R.string.btn_stop_rx)
                    binding.btnToggleService.backgroundTintList = ContextCompat.getColorStateList(this, R.color.accent_red)
                } else {
                    binding.viewStatusDot.backgroundTintList = ContextCompat.getColorStateList(this, R.color.accent_amber)
                    binding.tvStatusTitle.text = getString(R.string.rx_stopped_title)
                    binding.tvStatusSubtitle.text = getString(R.string.rx_stopped_subtitle)
                    binding.btnToggleService.text = getString(R.string.btn_start_rx)
                    binding.btnToggleService.backgroundTintList = android.content.res.ColorStateList.valueOf(ThemePrefs.getCurrent(this).accent)
                }
            }
        }

        updateNotificationSyncUi()
    }

    private fun updateNotificationSyncUi() {
        val isTransmitter = currentMode == MODE_TRANSMITTER
        if (isTransmitter) {
            binding.switchMirrorNotifications.text = getString(R.string.switch_mirror_tx)
            binding.tvNotificationSyncHint.text = getString(R.string.hint_mirror_tx)

            val hasNotificationAccess = isNotificationServiceEnabled()
            val isChecked = binding.switchMirrorNotifications.isChecked
            if (isChecked && !hasNotificationAccess) {
                binding.btnNotificationAccessPermission.visibility = View.VISIBLE
            } else {
                binding.btnNotificationAccessPermission.visibility = View.GONE
            }
        } else {
            binding.switchMirrorNotifications.text = getString(R.string.switch_mirror_rx)
            binding.tvNotificationSyncHint.text = getString(R.string.hint_mirror_rx)
            binding.btnNotificationAccessPermission.visibility = View.GONE
        }
    }

    private fun isNotificationServiceEnabled(): Boolean {
        val pkgName = packageName
        val flat = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
        return flat != null && flat.contains(pkgName)
    }

    private fun updateScreenShareButton() {
        val running = ScreenShareService.isRunning
        val cloud = ScreenShareService.isCloudMode
        binding.btnShareScreen.text = if (running && !cloud) getString(R.string.btn_stop_share_screen) else getString(R.string.btn_share_screen)
        binding.btnShareScreenCloud.text = if (running && cloud) getString(R.string.btn_stop_share_screen_cloud) else getString(R.string.btn_share_screen_cloud)
        binding.btnShareScreen.isEnabled = !(running && cloud)
        binding.btnShareScreenCloud.isEnabled = !(running && !cloud)
    }

    private fun currentCode(): String {
        val txCode = binding.etPairingCode.text.toString().trim()
        val rxCode = binding.etReceiverCloudCode.text.toString().trim()
        return if (currentMode == MODE_RECEIVER) rxCode.ifBlank { txCode } else txCode
    }

    private fun requireStrongCode(): Boolean {
        if (CryptoUtils.isStrongCode(currentCode())) return true
        Toast.makeText(
            this,
            getString(R.string.toast_code_required, CryptoUtils.MIN_CODE_LENGTH),
            Toast.LENGTH_LONG
        ).show()
        return false
    }

    private fun toggleActiveService() {
        val isRunningNow = if (currentMode == MODE_TRANSMITTER) TransmitterService.isRunning else ReceiverService.isRunning
        if (!isRunningNow && !requireStrongCode()) return
        saveInputs()

        if (currentMode == MODE_TRANSMITTER) {
            if (TransmitterService.isRunning) {
                prefs.edit().putBoolean("service_auto_start", false).apply()
                val intent = Intent(this, TransmitterService::class.java).apply {
                    action = TransmitterService.ACTION_STOP
                }
                startService(intent)
            } else {
                prefs.edit().putBoolean("service_auto_start", true).apply()
                checkAndRequestTransmitterPermissions()
            }
        } else {
            if (ReceiverService.isRunning) {
                prefs.edit().putBoolean("service_auto_start", false).apply()
                val intent = Intent(this, ReceiverService::class.java).apply {
                    action = ReceiverService.ACTION_STOP
                }
                startService(intent)
            } else {
                prefs.edit().putBoolean("service_auto_start", true).apply()
                checkAndRequestReceiverPermissions()
            }
        }

        binding.root.postDelayed({ updateUiState() }, 300)
    }

    private fun checkAndRequestTransmitterPermissions() {
        val permissions = mutableListOf(
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.READ_CONTACTS
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            permissions.add(Manifest.permission.ANSWER_PHONE_CALLS)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        val missing = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missing.isNotEmpty()) {
            requestPermissionsLauncher.launch(missing.toTypedArray())
            return
        }

        if (binding.switchMirrorNotifications.isChecked && !isNotificationServiceEnabled()) {
            Toast.makeText(this, getString(R.string.toast_notif_access_needed), Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            return
        }

        val intent = Intent(this, TransmitterService::class.java).apply {
            action = TransmitterService.ACTION_START
        }
        ContextCompat.startForegroundService(this, intent)
        Toast.makeText(this, getString(R.string.toast_tx_started), Toast.LENGTH_SHORT).show()
    }

    private fun checkAndRequestReceiverPermissions() {
        val permissions = mutableListOf<String>()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        val missing = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missing.isNotEmpty()) {
            requestPermissionsLauncher.launch(missing.toTypedArray())
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            Toast.makeText(this, getString(R.string.toast_overlay_needed), Toast.LENGTH_LONG).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val nm = getSystemService(android.app.NotificationManager::class.java)
            if (nm != null && !nm.canUseFullScreenIntent()) {
                Toast.makeText(this, getString(R.string.fullscreen_intent_prompt), Toast.LENGTH_LONG).show()
                AppLogger.w(this, "Perms", "Full-screen intent permission not granted on Android 14+")
                val fsiIntent = Intent(
                    Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                    Uri.parse("package:$packageName")
                )
                runCatching { startActivity(fsiIntent) }
            }
        }

        val intent = Intent(this, ReceiverService::class.java).apply {
            action = ReceiverService.ACTION_START
        }
        ContextCompat.startForegroundService(this, intent)
        Toast.makeText(this, getString(R.string.toast_rx_started), Toast.LENGTH_SHORT).show()
    }

    private fun showPairingQrDialog() {
        var code = binding.etPairingCode.text.toString().trim().uppercase()
        if (!CryptoUtils.isStrongCode(code)) {
            code = CryptoUtils.generateStrongCode()
            binding.etPairingCode.setText(code)
            binding.etReceiverCloudCode.setText(code)
        }
        saveInputs()
        val localIp = NetworkUtils.getLocalIpAddress(this)
        val port = binding.etPort.text.toString().trim().toIntOrNull() ?: 8080
        val senderKeyTag = PqSessionManager.localPublicKeyTag(this)
        val uri = QrPairingCodec.encode(code = code, ip = localIp, port = port, keyTag = senderKeyTag)
        val parsed = QrPairingCodec.decode(uri) ?: return

        try {
            val bitmap = BarcodeEncoder().encodeBitmap(uri, BarcodeFormat.QR_CODE, 640, 640)
            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(48, 32, 48, 24)
            }
            val image = ImageView(this).apply {
                setImageBitmap(bitmap)
                adjustViewBounds = true
            }
            val desc = TextView(this).apply {
                text = getString(R.string.qr_dialog_desc, parsed.shortConfirmCode(parsed.keyTag))
                gravity = Gravity.CENTER
                setPadding(0, 24, 0, 0)
            }
            container.addView(image)
            container.addView(desc)

            AppLogger.i(this, "QR", "Displayed pairing QR code")
            AlertDialog.Builder(this)
                .setTitle(R.string.qr_dialog_title)
                .setView(container)
                .setPositiveButton(R.string.btn_close, null)
                .show()
        } catch (e: Exception) {
            AppLogger.e(this, "QR", "Failed to render QR bitmap")
            Toast.makeText(this, getString(R.string.qr_generate_error), Toast.LENGTH_SHORT).show()
        }
    }

    private fun launchQrScanner() {
        val options = ScanOptions().apply {
            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            setPrompt(getString(R.string.qr_scan_prompt))
            setBeepEnabled(true)
            setOrientationLocked(false)
        }
        qrScanLauncher.launch(options)
    }

    private fun handleScannedQr(raw: String) {
        val parsed = QrPairingCodec.decode(raw)
        if (parsed == null) {
            AppLogger.w(this, "QR", "Rejected invalid or expired QR code")
            Toast.makeText(this, getString(R.string.qr_invalid_or_expired), Toast.LENGTH_LONG).show()
            return
        }

        val input = android.widget.EditText(this).apply {
            hint = getString(R.string.qr_confirm_input_hint)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            setPadding(48, 24, 48, 24)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.qr_confirm_title)
            .setMessage(getString(R.string.qr_confirm_input_hint))
            .setView(input)
            .setPositiveButton(R.string.qr_confirm_accept) { _, _ ->
                val entered = input.text?.toString().orEmpty()
                try {
                    val accepted = QrPairingCodec.verifyAndConsume(parsed, entered) {
                        val savedCode = SecurePrefs.setPairingCode(this, parsed.code)
                        if (!savedCode) {
                            throw IOException("Failed to encrypt/commit pairing code")
                        }
                        val savedPrefs = prefs.edit()
                            .putString("receiver_cloud_code", parsed.code)
                            .putInt(PREFS_KEY_LISTEN_PORT, parsed.port)
                            .commit()
                        if (!savedPrefs) {
                            throw IOException("Failed to commit pairing metadata")
                        }
                        binding.etPairingCode.setText(parsed.code)
                        binding.etReceiverCloudCode.setText(parsed.code)
                        binding.etPort.setText(parsed.port.toString())
                        if (!parsed.ip.isNullOrBlank()) {
                            binding.etIpAddress1.setText(parsed.ip)
                        }
                    }
                    if (accepted) {
                        AppLogger.i(this, "QR", "Pairing completed via verified QR")
                        Toast.makeText(this, getString(R.string.qr_paired_success), Toast.LENGTH_LONG).show()
                    } else {
                        AppLogger.w(this, "QR", "Rejected QR pairing: confirm code mismatch or replayed nonce")
                        Toast.makeText(this, getString(R.string.qr_confirm_mismatch), Toast.LENGTH_LONG).show()
                    }
                } catch (e: Exception) {
                    AppLogger.e(this, "QR", "Failed to save or persist QR pairing: ${e.message}")
                    Toast.makeText(this, getString(R.string.qr_save_failed), Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton(R.string.qr_confirm_cancel, null)
            .show()
    }

    private fun sendTestCallSignal() {
        if (!requireStrongCode()) return
        saveInputs()
        val ipRaw = getCombinedIps()
        val port = binding.etPort.text.toString().trim().toIntOrNull() ?: 8080
        val isCloudEnabled = binding.switchEnableCloudTransmit.isChecked
        val pairingCode = binding.etPairingCode.text.toString().trim()

        val targetIps = if (ipRaw.isNotBlank()) {
            ipRaw.split("[,;\\s]+".toRegex())
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .take(4)
        } else {
            emptyList()
        }

        if (targetIps.isEmpty() && !isCloudEnabled) {
            Toast.makeText(this, getString(R.string.toast_enter_ip_or_cloud), Toast.LENGTH_SHORT).show()
            return
        }

        val destinations = mutableListOf<String>()
        if (targetIps.isNotEmpty()) destinations.add(targetIps.joinToString(", "))
        if (isCloudEnabled) destinations.add("Cloud")
        Toast.makeText(this, getString(R.string.toast_testing, destinations.joinToString(" + ")), Toast.LENGTH_SHORT).show()

        CoroutineScope(Dispatchers.IO).launch {
            val testCallId = "test-${System.currentTimeMillis() % 100000}"
            val payload = CallPayload(
                status = CallPayload.STATUS_RINGING,
                number = "+1 (555) 019-2834",
                name = "CallMirror Test Call",
                callId = testCallId
            )

            var anySuccess = false
            var lastError = ""

            if (isCloudEnabled) {
                if (CloudMirrorManager.publishOnce(pairingCode, payload)) anySuccess = true
                else lastError = getString(R.string.err_cloud_publish)
            }

            targetIps.forEach { ip ->
                if (SecureTransport.send(ip, port, payload, pairingCode)) {
                    anySuccess = true
                } else if (!anySuccess) {
                    lastError = "Local IP ($ip) unreachable"
                }
            }

            if (anySuccess) {
                AppLogger.i(this@MainActivity, "Test", "Test ringing signal sent ($testCallId)")
                kotlinx.coroutines.delay(10_000L)
                val endPayload = CallPayload(status = CallPayload.STATUS_ENDED, callId = testCallId)
                if (isCloudEnabled) CloudMirrorManager.publishOnce(pairingCode, endPayload)
                targetIps.forEach { ip -> SecureTransport.send(ip, port, endPayload, pairingCode) }
                AppLogger.i(this@MainActivity, "Test", "Test call auto-ended ($testCallId)")
            } else {
                AppLogger.w(this@MainActivity, "Test", "Test signal failed: $lastError")
            }

            runOnUiThread {
                if (anySuccess) {
                    Toast.makeText(this@MainActivity, getString(R.string.test_signal_sent), Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this@MainActivity, getString(R.string.toast_failed, lastError), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private var discoveryManager: DiscoveryManager? = null

    private fun startMdnsDiscovery() {
        val dm = discoveryManager ?: DiscoveryManager(applicationContext).also { discoveryManager = it }
        Toast.makeText(this, getString(R.string.mdns_searching), Toast.LENGTH_SHORT).show()
        var found = false
        dm.discoverReceivers { host, port, name ->
            if (found) return@discoverReceivers
            found = true
            runOnUiThread {
                dm.stopDiscovery()
                AlertDialog.Builder(this)
                    .setTitle(R.string.mdns_found_title)
                    .setMessage("$name\n$host:$port")
                    .setPositiveButton(R.string.qr_confirm_accept) { _, _ ->
                        binding.etIpAddress1.setText(host)
                        binding.etPort.setText(port.toString())
                        saveInputs()
                        Toast.makeText(this, getString(R.string.mdns_applied, host, port), Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton(R.string.qr_confirm_cancel, null)
                    .show()
            }
        }
        binding.root.postDelayed({
            if (!found) {
                dm.stopDiscovery()
                Toast.makeText(this, getString(R.string.mdns_none), Toast.LENGTH_LONG).show()
            }
        }, 6_000L)
    }

    private fun showAdvancedSettingsDialog() {
        val current = CloudConfig.resolve(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        val etUrl = android.widget.EditText(this).apply {
            hint = getString(R.string.settings_ntfy_url_hint)
            setText(if (current.httpBase == CloudConfig.DEFAULT_HTTP_BASE) "" else current.httpBase)
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI
        }
        val etToken = android.widget.EditText(this).apply {
            hint = getString(R.string.settings_ntfy_token_hint)
            setText(current.bearerToken ?: "")
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val swQuiet = android.widget.CheckBox(this).apply {
            text = getString(R.string.settings_quiet_hours)
            isChecked = prefs.getBoolean("notif_quiet_enabled", false)
        }
        val existingBlock = prefs.getStringSet("notif_blocklist", emptySet()) ?: emptySet()
        val etBlock = android.widget.EditText(this).apply {
            hint = getString(R.string.settings_blocklist_hint)
            setText(existingBlock.joinToString(", "))
        }
        container.addView(etUrl)
        container.addView(etToken)
        container.addView(swQuiet)
        container.addView(etBlock)

        AlertDialog.Builder(this)
            .setTitle(R.string.settings_title)
            .setView(container)
            .setPositiveButton(R.string.btn_save) { _, _ ->
                if (!CloudConfig.saveCustomServer(this, etUrl.text.toString(), etToken.text.toString())) {
                    Toast.makeText(this, getString(R.string.settings_invalid_url), Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                val blocked = etBlock.text.toString()
                    .split("[,;\\s]+".toRegex())
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .toSet()
                prefs.edit()
                    .putBoolean("notif_quiet_enabled", swQuiet.isChecked)
                    .putStringSet("notif_blocklist", blocked)
                    .apply()
                AppLogger.i(this, "Settings", "Updated cloud server and notification filter settings")
                Toast.makeText(this, getString(R.string.settings_saved), Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.qr_confirm_cancel, null)
            .show()
    }

    private fun applyGlassTheme() {
        val theme = ThemePrefs.getCurrent(this)
        binding.root.background = ThemePrefs.backgroundDrawable(theme)
        binding.tabLayoutMode.setSelectedTabIndicatorColor(theme.accent)
        binding.tvDeviceIp.setTextColor(theme.accent)
        window.statusBarColor = theme.bgTop
        window.navigationBarColor = theme.bgBottom
        val accentList = android.content.res.ColorStateList.valueOf(theme.accent)
        binding.btnShowPairingQr.backgroundTintList = accentList
        binding.btnScanPairingQr.backgroundTintList = accentList
        binding.btnViewScreen.backgroundTintList = accentList
    }

    private fun showThemePickerDialog() {
        val themes = ThemePrefs.GlassTheme.values()
        val labels = themes.map { getString(it.labelResId) }.toTypedArray()
        val currentIdx = themes.indexOf(ThemePrefs.getCurrent(this)).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(R.string.theme_dialog_title)
            .setSingleChoiceItems(labels, currentIdx) { dialog, which ->
                ThemePrefs.setCurrent(this, themes[which])
                dialog.dismiss()
                recreate()
            }
            .setNegativeButton(R.string.qr_confirm_cancel, null)
            .show()
    }

    private fun showPermissionsInfoDialog() {
        fun mark(granted: Boolean) = if (granted) "✓" else "✗"
        val phoneOk = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED
        val contactsOk = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        val cameraOk = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val locOk = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val smsOk = ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED
        val overlayOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) Settings.canDrawOverlays(this) else true
        val notifOk = isNotificationServiceEnabled()

        val body = getString(
            R.string.permissions_dialog_body,
            mark(phoneOk),
            mark(contactsOk),
            mark(cameraOk),
            mark(locOk),
            mark(smsOk),
            mark(notifOk && overlayOk)
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.permissions_dialog_title)
            .setMessage(body)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    override fun onDestroy() {
        discoveryManager?.stopDiscovery()
        super.onDestroy()
    }
}
