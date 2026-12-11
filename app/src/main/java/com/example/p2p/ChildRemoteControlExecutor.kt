package com.example.p2p

import android.accessibilityservice.AccessibilityService
import android.app.NotificationManager
import android.app.admin.DevicePolicyManager
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.util.Log
import com.example.service.SafetyAccessibilityService
import com.example.service.SafetyDeviceAdminReceiver
import org.json.JSONObject
import java.util.Locale

/**
 * Executes authenticated remote device control commands on the Child device
 * strictly over the existing WebRTC P2P DataChannel (zero Firestore writes).
 *
 * Only implements official, 100%-reliable Android device control APIs and
 * honest system settings shortcuts where Android restricts silent toggles.
 */
class ChildRemoteControlExecutor(context: Context) {

    companion object {
        private const val TAG = "ChildRemoteCtrl"
        private const val FIND_PHONE_AUTO_STOP_MS = 60_000L
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cameraManager: CameraManager? =
        appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager

    @Volatile
    private var torchCameraId: String? = null

    @Volatile
    private var torchOn: Boolean = false

    @Volatile
    private var torchCallbackRegistered: Boolean = false

    private val ringLock = Any()
    private var activeRingtone: Ringtone? = null
    private var savedAlarmVolume: Int? = null

    @Volatile
    private var isFindPhoneRinging: Boolean = false

    private val stopRingRunnable = Runnable { stopFindPhoneRing() }

    private val ttsLock = Any()
    private var textToSpeech: TextToSpeech? = null

    @Volatile
    private var ttsReady: Boolean = false

    @Volatile
    private var pendingTtsMessage: String? = null

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (torchCameraId == null || cameraId == torchCameraId) {
                torchCameraId = cameraId
                torchOn = enabled
            }
        }

        override fun onTorchModeUnavailable(cameraId: String) {
            if (cameraId == torchCameraId) {
                torchOn = false
            }
        }
    }

    fun start() {
        resolveTorchCameraId()
        if (!torchCallbackRegistered) {
            try {
                cameraManager?.registerTorchCallback(torchCallback, mainHandler)
                torchCallbackRegistered = true
            } catch (e: Exception) {
                Log.w(TAG, "TorchCallback registration notice: ${e.message}")
            }
        }
    }

    fun release() {
        stopFindPhoneRing()
        if (torchCallbackRegistered) {
            try {
                cameraManager?.unregisterTorchCallback(torchCallback)
            } catch (_: Exception) {}
            torchCallbackRegistered = false
        }
        synchronized(ttsLock) {
            try {
                textToSpeech?.stop()
                textToSpeech?.shutdown()
            } catch (_: Exception) {}
            textToSpeech = null
            ttsReady = false
            pendingTtsMessage = null
        }
    }

    fun captureState(requestId: String, childId: String): P2pRemoteControlState {
        val camId = resolveTorchCameraId()
        val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val dpm = appContext.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        val wifi = appContext.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

        val ringerModeStr = when (audio?.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> "SILENT"
            AudioManager.RINGER_MODE_VIBRATE -> "VIBRATE"
            else -> "NORMAL"
        }

        val mediaVol = safeStreamVolume(audio, AudioManager.STREAM_MUSIC)
        val mediaMax = safeStreamMax(audio, AudioManager.STREAM_MUSIC, 15)
        val ringVol = safeStreamVolume(audio, AudioManager.STREAM_RING)
        val ringMax = safeStreamMax(audio, AudioManager.STREAM_RING, 7)
        val alarmVol = safeStreamVolume(audio, AudioManager.STREAM_ALARM)
        val alarmMax = safeStreamMax(audio, AudioManager.STREAM_ALARM, 7)

        val dndGranted = nm?.isNotificationPolicyAccessGranted == true
        val dndEnabled = try {
            val filter = nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
            filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
                filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        } catch (_: Exception) {
            false
        }

        val writeSettingsGranted = Settings.System.canWrite(appContext)
        val rawBrightness = try {
            Settings.System.getInt(appContext.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
        } catch (_: Exception) {
            128
        }
        val brightnessPercent = ((rawBrightness.coerceIn(0, 255) * 100f) / 255f).toInt().coerceIn(0, 100)
        val autoBrightness = try {
            Settings.System.getInt(
                appContext.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            ) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
        } catch (_: Exception) {
            false
        }
        val autoRotate = try {
            Settings.System.getInt(appContext.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1
        } catch (_: Exception) {
            false
        }
        val timeoutMs = try {
            Settings.System.getInt(appContext.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, 60_000)
        } catch (_: Exception) {
            60_000
        }

        val wifiEnabled = try {
            @Suppress("DEPRECATION")
            wifi?.isWifiEnabled == true
        } catch (_: Exception) {
            false
        }

        val bluetoothEnabled: Boolean? = try {
            val bm = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            bm?.adapter?.isEnabled
        } catch (_: SecurityException) {
            null
        } catch (_: Exception) {
            null
        }

        val deviceAdminActive = try {
            val adminComp = ComponentName(appContext, SafetyDeviceAdminReceiver::class.java)
            dpm?.isAdminActive(adminComp) == true
        } catch (_: Exception) {
            false
        }

        return P2pRemoteControlState(
            requestId = requestId,
            childId = childId,
            flashlightOn = torchOn,
            flashlightSupported = camId != null,
            ringerMode = ringerModeStr,
            mediaVolume = mediaVol,
            mediaMaxVolume = mediaMax,
            ringVolume = ringVol,
            ringMaxVolume = ringMax,
            alarmVolume = alarmVol,
            alarmMaxVolume = alarmMax,
            dndEnabled = dndEnabled,
            dndPermissionGranted = dndGranted,
            brightnessPercent = brightnessPercent,
            autoBrightness = autoBrightness,
            autoRotate = autoRotate,
            screenTimeoutSec = (timeoutMs / 1000).coerceAtLeast(15),
            writeSettingsPermissionGranted = writeSettingsGranted,
            screenInteractive = pm?.isInteractive == true,
            wifiEnabled = wifiEnabled,
            bluetoothEnabled = bluetoothEnabled,
            deviceAdminActive = deviceAdminActive,
            accessibilityActive = SafetyAccessibilityService.activeInstance != null,
            findPhoneRinging = isFindPhoneRinging,
            timestampMs = System.currentTimeMillis()
        )
    }

    fun executeCommand(
        requestId: String,
        childId: String,
        command: String,
        params: JSONObject
    ): P2pRemoteControlResult {
        val outcome: Pair<Boolean, String> = when (command) {
            P2pFileProtocol.CMD_SET_TORCH -> handleSetTorch(params.optBoolean("on", false))
            P2pFileProtocol.CMD_SET_RINGER_MODE -> handleSetRingerMode(params.optString("mode", "NORMAL"))
            P2pFileProtocol.CMD_SET_VOLUME -> handleSetVolume(
                stream = params.optString("stream", "MEDIA"),
                level = params.optInt("level", 0)
            )
            P2pFileProtocol.CMD_SET_DND -> handleSetDnd(params.optBoolean("enabled", false))
            P2pFileProtocol.CMD_SET_BRIGHTNESS -> handleSetBrightness(
                percent = params.optInt("percent", 50),
                auto = params.optBoolean("auto", false)
            )
            P2pFileProtocol.CMD_SET_AUTO_ROTATE -> handleSetAutoRotate(params.optBoolean("enabled", false))
            P2pFileProtocol.CMD_SET_SCREEN_TIMEOUT -> handleSetScreenTimeout(params.optInt("seconds", 60))
            P2pFileProtocol.CMD_LOCK_SCREEN -> handleLockScreen()
            P2pFileProtocol.CMD_RING_FIND_PHONE -> handleRingFindPhone(params.optBoolean("active", true))
            P2pFileProtocol.CMD_VIBRATE_ONCE -> handleVibrateOnce(params.optLong("durationMs", 700L))
            P2pFileProtocol.CMD_SPEAK_TTS -> handleSpeakTts(params.optString("text", ""))
            P2pFileProtocol.CMD_NAV_ACTION -> handleNavAction(params.optString("action", ""))
            P2pFileProtocol.CMD_OPEN_SETTINGS_PANEL -> handleOpenSettingsPanel(params.optString("panel", ""))
            else -> false to "Unknown remote command: $command"
        }

        val updatedState = captureState(requestId = requestId, childId = childId)
        return P2pRemoteControlResult(
            requestId = requestId,
            command = command,
            success = outcome.first,
            message = outcome.second,
            updatedState = updatedState
        )
    }

    private fun handleSetTorch(on: Boolean): Pair<Boolean, String> {
        val cm = cameraManager ?: return false to "Camera flashlight hardware unavailable."
        val camId = resolveTorchCameraId() ?: return false to "This child device has no flashlight."
        return try {
            cm.setTorchMode(camId, on)
            torchOn = on
            true to if (on) "Flashlight turned ON." else "Flashlight turned OFF."
        } catch (e: Exception) {
            Log.w(TAG, "setTorchMode($on) failed: ${e.message}")
            false to "Unable to toggle flashlight (camera may currently be in use)."
        }
    }

    private fun handleSetRingerMode(mode: String): Pair<Boolean, String> {
        val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return false to "Audio service unavailable."
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val normalized = mode.uppercase(Locale.US)
        val targetMode = when (normalized) {
            "SILENT" -> AudioManager.RINGER_MODE_SILENT
            "VIBRATE" -> AudioManager.RINGER_MODE_VIBRATE
            else -> AudioManager.RINGER_MODE_NORMAL
        }
        if (targetMode == AudioManager.RINGER_MODE_SILENT && nm?.isNotificationPolicyAccessGranted != true) {
            return false to "Grant 'Do Not Disturb Access' on Child device to switch to Silent mode."
        }
        return try {
            audio.ringerMode = targetMode
            true to when (targetMode) {
                AudioManager.RINGER_MODE_SILENT -> "Sound profile set to Silent."
                AudioManager.RINGER_MODE_VIBRATE -> "Sound profile set to Vibrate."
                else -> "Sound profile set to Ring (Normal)."
            }
        } catch (e: SecurityException) {
            false to "Grant 'Do Not Disturb Access' on Child device to change this sound mode."
        } catch (e: Exception) {
            false to "Failed changing sound mode: ${e.message}"
        }
    }

    private fun handleSetVolume(stream: String, level: Int): Pair<Boolean, String> {
        val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return false to "Audio service unavailable."
        val streamType = when (stream.uppercase(Locale.US)) {
            "RING" -> AudioManager.STREAM_RING
            "ALARM" -> AudioManager.STREAM_ALARM
            else -> AudioManager.STREAM_MUSIC
        }
        val maxVol = audio.getStreamMaxVolume(streamType).coerceAtLeast(1)
        val clamped = level.coerceIn(0, maxVol)
        return try {
            audio.setStreamVolume(streamType, clamped, 0)
            val label = when (streamType) {
                AudioManager.STREAM_RING -> "Ring"
                AudioManager.STREAM_ALARM -> "Alarm"
                else -> "Media"
            }
            true to "$label volume set to $clamped / $maxVol."
        } catch (e: SecurityException) {
            false to "Grant 'Do Not Disturb Access' on Child device to mute/unmute Ring volume."
        } catch (e: Exception) {
            false to "Unable to update volume: ${e.message}"
        }
    }

    private fun handleSetDnd(enabled: Boolean): Pair<Boolean, String> {
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return false to "Notification service unavailable."
        if (!nm.isNotificationPolicyAccessGranted) {
            return false to "Enable 'Do Not Disturb Access' in Child Mode setup first."
        }
        return try {
            val filter = if (enabled) {
                NotificationManager.INTERRUPTION_FILTER_PRIORITY
            } else {
                NotificationManager.INTERRUPTION_FILTER_ALL
            }
            nm.setInterruptionFilter(filter)
            true to if (enabled) "Do Not Disturb turned ON." else "Do Not Disturb turned OFF."
        } catch (e: Exception) {
            false to "Unable to change Do Not Disturb: ${e.message}"
        }
    }

    private fun handleSetBrightness(percent: Int, auto: Boolean): Pair<Boolean, String> {
        if (!Settings.System.canWrite(appContext)) {
            return false to "Enable 'Modify System Settings' in Child Mode setup to control display."
        }
        return try {
            if (auto) {
                Settings.System.putInt(
                    appContext.contentResolver,
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
                )
                true to "Auto-Brightness turned ON."
            } else {
                val safePct = percent.coerceIn(5, 100)
                val value255 = ((safePct / 100f) * 255f).toInt().coerceIn(10, 255)
                Settings.System.putInt(
                    appContext.contentResolver,
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                )
                Settings.System.putInt(
                    appContext.contentResolver,
                    Settings.System.SCREEN_BRIGHTNESS,
                    value255
                )
                true to "Screen brightness set to $safePct%."
            }
        } catch (e: Exception) {
            false to "Failed updating brightness: ${e.message}"
        }
    }

    private fun handleSetAutoRotate(enabled: Boolean): Pair<Boolean, String> {
        if (!Settings.System.canWrite(appContext)) {
            return false to "Enable 'Modify System Settings' in Child Mode setup first."
        }
        return try {
            Settings.System.putInt(
                appContext.contentResolver,
                Settings.System.ACCELEROMETER_ROTATION,
                if (enabled) 1 else 0
            )
            true to if (enabled) "Auto-Rotate turned ON." else "Auto-Rotate turned OFF."
        } catch (e: Exception) {
            false to "Failed changing Auto-Rotate: ${e.message}"
        }
    }

    private fun handleSetScreenTimeout(seconds: Int): Pair<Boolean, String> {
        if (!Settings.System.canWrite(appContext)) {
            return false to "Enable 'Modify System Settings' in Child Mode setup first."
        }
        val clampedSec = seconds.coerceIn(15, 600)
        return try {
            Settings.System.putInt(
                appContext.contentResolver,
                Settings.System.SCREEN_OFF_TIMEOUT,
                clampedSec * 1000
            )
            val label = if (clampedSec >= 60) "${clampedSec / 60} min" else "${clampedSec}s"
            true to "Screen timeout set to $label."
        } catch (e: Exception) {
            false to "Failed setting screen timeout: ${e.message}"
        }
    }

    private fun handleLockScreen(): Pair<Boolean, String> {
        try {
            val dpm = appContext.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            val adminComp = ComponentName(appContext, SafetyDeviceAdminReceiver::class.java)
            if (dpm != null && dpm.isAdminActive(adminComp)) {
                dpm.lockNow()
                return true to "Child screen locked immediately."
            }
        } catch (e: Exception) {
            Log.w(TAG, "DevicePolicyManager.lockNow failed, trying Accessibility fallback: ${e.message}")
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val locked = SafetyAccessibilityService.performRemoteGlobalAction(
                AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
            )
            if (locked) {
                return true to "Child screen locked via Accessibility."
            }
        }
        return false to "Activate Device Admin or Accessibility Service on Child device to lock screen."
    }

    private fun handleRingFindPhone(active: Boolean): Pair<Boolean, String> {
        return if (active) {
            startFindPhoneRing()
        } else {
            stopFindPhoneRing()
            true to "Find-Phone loud ring stopped."
        }
    }

    private fun startFindPhoneRing(): Pair<Boolean, String> {
        synchronized(ringLock) {
            stopFindPhoneRingLocked()
            return try {
                val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                if (audio != null) {
                    val maxAlarm = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM).coerceAtLeast(1)
                    savedAlarmVolume = audio.getStreamVolume(AudioManager.STREAM_ALARM)
                    val targetAlarm = ((maxAlarm * 0.9f).toInt()).coerceIn(1, maxAlarm)
                    try {
                        audio.setStreamVolume(AudioManager.STREAM_ALARM, targetAlarm, 0)
                    } catch (_: Exception) {}
                }

                val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                val ringtone = RingtoneManager.getRingtone(appContext, uri)
                    ?: return false to "No alarm ringtone available on Child device."

                ringtone.audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    ringtone.isLooping = true
                }
                ringtone.play()
                activeRingtone = ringtone
                isFindPhoneRinging = true

                startRepeatingVibration()
                mainHandler.removeCallbacks(stopRingRunnable)
                mainHandler.postDelayed(stopRingRunnable, FIND_PHONE_AUTO_STOP_MS)
                true to "Ringing Child phone loudly (overrides silent mode, auto-stops in 60s)."
            } catch (e: Exception) {
                stopFindPhoneRingLocked()
                false to "Unable to start loud ring: ${e.message}"
            }
        }
    }

    private fun stopFindPhoneRing() {
        synchronized(ringLock) {
            stopFindPhoneRingLocked()
        }
    }

    private fun stopFindPhoneRingLocked() {
        mainHandler.removeCallbacks(stopRingRunnable)
        try {
            activeRingtone?.stop()
        } catch (_: Exception) {}
        activeRingtone = null
        isFindPhoneRinging = false
        try {
            getVibrator()?.cancel()
        } catch (_: Exception) {}
        savedAlarmVolume?.let { prev ->
            try {
                val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                audio?.setStreamVolume(AudioManager.STREAM_ALARM, prev, 0)
            } catch (_: Exception) {}
            savedAlarmVolume = null
        }
    }

    private fun handleVibrateOnce(durationMs: Long): Pair<Boolean, String> {
        val vibrator = getVibrator() ?: return false to "Vibrator hardware unavailable."
        val safeDuration = durationMs.coerceIn(150L, 2500L)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(
                    VibrationEffect.createOneShot(safeDuration, VibrationEffect.DEFAULT_AMPLITUDE)
                )
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(safeDuration)
            }
            true to "Vibrated Child phone (${safeDuration}ms)."
        } catch (e: Exception) {
            false to "Vibration failed: ${e.message}"
        }
    }

    private fun startRepeatingVibration() {
        val vibrator = getVibrator() ?: return
        val timings = longArrayOf(0L, 600L, 400L, 600L, 400L)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createWaveform(timings, 0))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(timings, 0)
            }
        } catch (_: Exception) {}
    }

    private fun handleSpeakTts(rawText: String): Pair<Boolean, String> {
        val message = rawText.trim().take(300)
        if (message.isEmpty()) return false to "Enter a message to speak."

        synchronized(ttsLock) {
            if (textToSpeech == null) {
                pendingTtsMessage = message
                textToSpeech = TextToSpeech(appContext) { status ->
                    synchronized(ttsLock) {
                        if (status == TextToSpeech.SUCCESS) {
                            ttsReady = true
                            try {
                                textToSpeech?.language = Locale.getDefault()
                                textToSpeech?.setAudioAttributes(
                                    AudioAttributes.Builder()
                                        .setUsage(AudioAttributes.USAGE_ALARM)
                                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                        .build()
                                )
                            } catch (_: Exception) {}
                            val queued = pendingTtsMessage
                            pendingTtsMessage = null
                            if (!queued.isNullOrBlank()) {
                                speakNowLocked(queued)
                            }
                        } else {
                            ttsReady = false
                            pendingTtsMessage = null
                        }
                    }
                }
                return true to "Speaking voice alert on Child phone..."
            } else if (ttsReady) {
                val ok = speakNowLocked(message)
                return if (ok) {
                    true to "Voice alert spoken on Child phone."
                } else {
                    false to "Text-to-Speech engine failed on Child device."
                }
            } else {
                pendingTtsMessage = message
                return true to "Initializing voice engine and speaking message..."
            }
        }
    }

    private fun speakNowLocked(message: String): Boolean {
        return try {
            val res = textToSpeech?.speak(
                message,
                TextToSpeech.QUEUE_FLUSH,
                null,
                "parent_voice_${System.currentTimeMillis()}"
            )
            res == TextToSpeech.SUCCESS
        } catch (e: Exception) {
            Log.w(TAG, "TTS speak error: ${e.message}")
            false
        }
    }

    private fun handleNavAction(action: String): Pair<Boolean, String> {
        if (SafetyAccessibilityService.activeInstance == null) {
            return false to "Enable Accessibility Service on Child device for remote navigation."
        }
        val normalized = action.uppercase(Locale.US)
        val globalAction = when (normalized) {
            "BACK" -> AccessibilityService.GLOBAL_ACTION_BACK
            "HOME" -> AccessibilityService.GLOBAL_ACTION_HOME
            "RECENTS" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "NOTIFICATIONS" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "QUICK_SETTINGS" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            "LOCK_SCREEN" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
                } else {
                    return handleLockScreen()
                }
            }
            "TAKE_SCREENSHOT" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT
                } else {
                    return false to "Screenshot action requires Android 9 or higher."
                }
            }
            else -> return false to "Unsupported navigation action: $action"
        }
        val ok = SafetyAccessibilityService.performRemoteGlobalAction(globalAction)
        return if (ok) {
            true to "Sent ${normalized.replace('_', ' ').lowercase(Locale.US)} command to Child phone."
        } else {
            false to "Child device rejected navigation action (screen may be locked)."
        }
    }

    private fun handleOpenSettingsPanel(panel: String): Pair<Boolean, String> {
        val normalized = panel.uppercase(Locale.US)
        val intent: Intent = when (normalized) {
            "WIFI" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Intent(Settings.Panel.ACTION_WIFI)
                } else {
                    Intent(Settings.ACTION_WIFI_SETTINGS)
                }
            }
            "BLUETOOTH" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            "HOTSPOT" -> Intent(Settings.ACTION_WIRELESS_SETTINGS)
            "WRITE_SETTINGS" -> Intent(
                Settings.ACTION_MANAGE_WRITE_SETTINGS,
                Uri.parse("package:${appContext.packageName}")
            )
            "DND" -> Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
            else -> return false to "Unknown settings panel: $panel"
        }.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        val launched = SafetyAccessibilityService.launchConsentActivity(intent) || try {
            appContext.startActivity(intent)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed launching settings panel $normalized: ${e.message}")
            false
        }
        return if (launched) {
            true to "Opened ${normalized.replace('_', ' ')} settings on Child screen."
        } else {
            false to "Could not open settings screen on Child device (background launch restricted)."
        }
    }

    private fun resolveTorchCameraId(): String? {
        torchCameraId?.let { return it }
        val cm = cameraManager ?: return null
        return try {
            var fallback: String? = null
            for (id in cm.cameraIdList) {
                val chars = cm.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                if (!hasFlash) continue
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                if (facing == CameraCharacteristics.LENS_FACING_BACK) {
                    torchCameraId = id
                    return id
                }
                if (fallback == null) fallback = id
            }
            torchCameraId = fallback
            fallback
        } catch (e: Exception) {
            Log.w(TAG, "resolveTorchCameraId error: ${e.message}")
            null
        }
    }

    private fun getVibrator(): Vibrator? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun safeStreamVolume(audio: AudioManager?, stream: Int): Int {
        return try {
            audio?.getStreamVolume(stream) ?: 0
        } catch (_: Exception) {
            0
        }
    }

    private fun safeStreamMax(audio: AudioManager?, stream: Int, fallback: Int): Int {
        return try {
            (audio?.getStreamMaxVolume(stream) ?: fallback).coerceAtLeast(1)
        } catch (_: Exception) {
            fallback
        }
    }
}
