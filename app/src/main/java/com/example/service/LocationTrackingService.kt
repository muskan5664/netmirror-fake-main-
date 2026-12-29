package com.example.service
import com.example.webrtc.WebRtcManager
import org.webrtc.DataChannel

import android.Manifest
import android.annotation.SuppressLint
import com.example.data.repository.ParentalSafetyRepository
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.location.Location
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.ParentalSafetyApplication
import com.example.data.model.LocationData
import com.google.android.gms.location.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

class LocationTrackingService : Service() {

    private val TAG = "LocationTrackingService"
    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wakeLock: PowerManager.WakeLock? = null
    private var liveStreamJob: Job? = null
    private var childSyncJob: Job? = null
    private var isExplicitlyStopped = false
    private var lastReportedLocation: LocationData? = null
    private var lastReportedSpeedKmh: Float = 0f
    private var lastReportedTime: Long = 0L
    private var webRtcBroadcaster: com.example.webrtc.WebRtcManager? = null
    private var currentLiveSessionId: String? = null
    private var currentLiveStreamType: String = "CAMERA"
    private var currentActiveLens: String = "BACK"
    private val processedCalleeCandidates = mutableSetOf<String>()
    private val isUploadingCameraFallback = java.util.concurrent.atomic.AtomicBoolean(false)
    private var lastStartupStatusPushAt: Long = 0L
    private var lastSyncHandledAt: Long = 0L
    private var p2pFileSessionManager: com.example.p2p.ChildP2pFileSessionManager? = null
    private var childContentObservers: com.example.sync.ChildContentObservers? = null
    private val isFetchingLocationBurst = java.util.concurrent.atomic.AtomicBoolean(false)

    companion object {
        const val CHANNEL_ID = "ParentalSafetySilent_v4"
        const val LIVE_CAMERA_CHANNEL_ID = "LiveCameraChannel"
        const val NOTIFICATION_ID = 1001
        const val LIVE_CAMERA_NOTIF_ID = 9999
        const val ACTION_START_SERVICE = "ACTION_START_SERVICE"
        const val ACTION_STOP_SERVICE = "ACTION_STOP_SERVICE"
        const val ACTION_REFRESH_NOTIFICATION = "ACTION_REFRESH_NOTIFICATION"
        const val ACTION_REFRESH_BG_SYNC = "ACTION_REFRESH_BG_SYNC"

        fun refreshNotification(context: Context) {
            if (!isServiceRunning) return
            try {
                val intent = Intent(context, LocationTrackingService::class.java).apply {
                    action = ACTION_REFRESH_NOTIFICATION
                }
                context.startService(intent)
            } catch (e: Exception) {
                Log.w("LocationTrackingService", "refreshNotification skipped: ${e.message}")
            }
        }

        fun refreshBackgroundSync(context: Context) {
            if (!isServiceRunning) return
            try {
                val intent = Intent(context, LocationTrackingService::class.java).apply {
                    action = ACTION_REFRESH_BG_SYNC
                }
                context.startService(intent)
            } catch (e: Exception) {
                Log.w("LocationTrackingService", "refreshBackgroundSync skipped: ${e.message}")
            }
        }

        @Volatile
        var isServiceRunning: Boolean = false
            private set

        @Volatile
        private var sirenPlayer: android.media.MediaPlayer? = null

        @Volatile
        private var activeScreenShareOverlay: android.view.View? = null

        @Volatile
        private var activeOverlayWindowManager: android.view.WindowManager? = null

        fun dismissScreenShareOverlay() {
            val view = activeScreenShareOverlay ?: return
            val wm = activeOverlayWindowManager
            activeScreenShareOverlay = null
            activeOverlayWindowManager = null
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                try {
                    wm?.removeViewImmediate(view)
                } catch (_: Exception) {
                    try {
                        wm?.removeView(view)
                    } catch (_: Exception) {}
                }
            }
        }

        @Synchronized
        fun stopSirenSound() {
            try {
                if (sirenPlayer?.isPlaying == true) {
                    sirenPlayer?.stop()
                }
            } catch (e: Exception) {}
            try {
                sirenPlayer?.release()
            } catch (e: Exception) {}
            sirenPlayer = null
            Log.d("LocationTrackingService", "stopSirenSound: Alarm audio completely released")
        }

        fun startService(context: Context) {
            val intent = Intent(context, LocationTrackingService::class.java).apply {
                action = ACTION_START_SERVICE
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                Log.e("LocationTrackingService", "startService failed: ${e.message}", e)
            }
        }

        fun stopService(context: Context) {
            val intent = Intent(context, LocationTrackingService::class.java).apply {
                action = ACTION_STOP_SERVICE
            }
            try {
                context.stopService(intent)
            } catch (e: Exception) {
                Log.e("LocationTrackingService", "stopService failed: ${e.message}", e)
            }
        }
    }

    private fun getEffectiveChildId(): String {
        val prefs = getSharedPreferences("parental_safety_session", Context.MODE_PRIVATE)
        var localId = prefs.getString("unique_child_id", null)
        if (localId.isNullOrEmpty()) {
            val appContainer = (application as? ParentalSafetyApplication)?.container
            val fbUid = appContainer?.auth?.currentUser?.uid
            localId = if (!fbUid.isNullOrEmpty()) "child_$fbUid" else "child_" + java.util.UUID.randomUUID().toString().replace("-", "").take(10)
            prefs.edit().putString("unique_child_id", localId).apply()
        }
        return localId
    }

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "onCreate: Initializing background safety service")
        isServiceRunning = true
        isExplicitlyStopped = false
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
        createNotificationChannel()

        // Acquire partial wake lock so CPU does not sleep when screen is off
        try {
            val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
            wakeLock = powerManager?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ParentalSafety:TrackingWakeLock")?.apply {
                setReferenceCounted(false)
                acquire(24 * 60 * 60 * 1000L) // 24 hours max
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to acquire wake lock: ${e.message}")
        }

        // Schedule OS-level JobScheduler keep-alive
        SafetyKeepAliveJobService.schedulePeriodicJob(this)
    }

    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_SERVICE) {
            Log.d(TAG, "Stopping service via ACTION_STOP_SERVICE")
            isExplicitlyStopped = true
            isServiceRunning = false
            childContentObservers?.unregister()
            p2pFileSessionManager?.stop()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
            stopSelf()
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_REFRESH_NOTIFICATION) {
            createNotificationChannel()
            val refreshed = createNotification()
            try {
                val notifManager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                notifManager?.notify(NOTIFICATION_ID, refreshed)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to refresh notification: ${e.message}")
            }
            return START_STICKY
        }

        if (intent?.action == ACTION_REFRESH_BG_SYNC) {
            childContentObservers?.refreshRegistrations()
            p2pFileSessionManager?.notifyNewPendingRecordsAvailable()
            return START_STICKY
        }

        isExplicitlyStopped = false
        isServiceRunning = true
        val notification = createNotification()
        var isForegroundStarted = false

        val hasFineLoc = androidx.core.content.ContextCompat.checkSelfPermission(
            this, android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val hasCoarseLoc = androidx.core.content.ContextCompat.checkSelfPermission(
            this, android.Manifest.permission.ACCESS_COARSE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val hasLocationPerm = hasFineLoc || hasCoarseLoc

        val hasCameraPerm = androidx.core.content.ContextCompat.checkSelfPermission(
            this, android.Manifest.permission.CAMERA
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val hasMicPerm = androidx.core.content.ContextCompat.checkSelfPermission(
            this, android.Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED

        // Handle Android versions safely - includes location, camera, mic for background safety streaming
        try {
            if (Build.VERSION.SDK_INT >= 34) { // Android 14+
                var types = android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                if (hasLocationPerm) {
                    types = types or android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                }
                if (hasCameraPerm) {
                    types = types or android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                }
                if (hasMicPerm) {
                    types = types or android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                }
                startForeground(NOTIFICATION_ID, notification, types)
                isForegroundStarted = true
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) { // Android 11, 12, 13
                var types = android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                if (hasLocationPerm) {
                    types = types or android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                }
                if (hasCameraPerm) {
                    types = types or android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                }
                if (hasMicPerm) {
                    types = types or android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                }
                startForeground(NOTIFICATION_ID, notification, types)
                isForegroundStarted = true
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) { // Android 10
                var types = 0
                if (hasLocationPerm) types = types or android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                if (hasCameraPerm) types = types or android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                if (hasMicPerm) types = types or android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                if (types != 0) {
                    startForeground(NOTIFICATION_ID, notification, types)
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
                isForegroundStarted = true
            } else {
                startForeground(NOTIFICATION_ID, notification)
                isForegroundStarted = true
            }
        } catch (e: Exception) {
            Log.w(TAG, "Primary startForeground failed: ${e.message}. Attempting fallback...")
            try {
                if (Build.VERSION.SDK_INT >= 34) {
                    startForeground(NOTIFICATION_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
                isForegroundStarted = true
            } catch (e2: Exception) {
                Log.e(TAG, "Fallback startForeground failed: ${e2.message}", e2)
            }
        }

        if (!isForegroundStarted) {
            Log.e(TAG, "Failed to start foreground. Retrying standard notification display...")
            try {
                val notifManager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                notifManager?.notify(NOTIFICATION_ID, notification)
            } catch (e: Exception) {
                Log.e(TAG, "Standard notification display failed: ${e.message}")
            }
        }

        val appContainer = (application as? ParentalSafetyApplication)?.container
        if (appContainer == null) {
            return START_STICKY
        }
        val repository = appContainer.repository
        val childId = getEffectiveChildId()

        // Start WebRTC DataChannel P2P File Explorer Responder (STUN-only direct P2P; Firestore used only for signaling)
        val nowMs = System.currentTimeMillis()
        val shouldPushStartupPing = (nowMs - lastStartupStatusPushAt) >= 30 * 60_000L
        if (childId.isNotEmpty()) {
            try {
                if (p2pFileSessionManager == null) {
                    p2pFileSessionManager = com.example.p2p.ChildP2pFileSessionManager(
                        context = applicationContext,
                        repository = repository,
                        localSyncRepository = appContainer.localSyncRepository
                    )
                }
                p2pFileSessionManager?.start(childId)
            } catch (e: Exception) {
                Log.w(TAG, "Failed starting ChildP2pFileSessionManager: ${e.message}")
            }

            try {
                if (childContentObservers == null) {
                    childContentObservers = com.example.sync.ChildContentObservers(
                        context = applicationContext,
                        localRepo = appContainer.localSyncRepository,
                        scope = serviceScope,
                        onNewRecordsQueued = {
                            p2pFileSessionManager?.notifyNewPendingRecordsAvailable()
                        }
                    )
                }
                childContentObservers?.refreshRegistrations()
            } catch (e: Exception) {
                Log.w(TAG, "Failed initializing ChildContentObservers: ${e.message}")
            }
        }

        // Throttled startup online status ping (1 combined write max once every 30 mins)
        if (shouldPushStartupPing) {
            lastStartupStatusPushAt = nowMs
            serviceScope.launch {
                try {
                    val bm = getSystemService(Context.BATTERY_SERVICE) as? android.os.BatteryManager
                    val batteryPct = bm?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 100
                    val isCharging = bm?.isCharging == true
                    repository.updateChildFullSnapshot(
                        childId = childId,
                        batteryLevel = batteryPct,
                        isCharging = isCharging,
                        permissionStatus = collectPermissionStatus(),
                        speedKmh = lastReportedSpeedKmh,
                        localIp = null,
                        location = lastReportedLocation
                    )
                    Log.d(TAG, "Child initial combined snapshot pushed for $childId ($batteryPct%)")
                } catch (e: Exception) {
                    Log.w(TAG, "Initial status update notice: ${e.message}")
                }
            }
        }

        // 1. On-demand location only: do NOT run continuous background GPS polling on startup.
        // Continuous PRIORITY_HIGH_ACCURACY polling keeps the hardware GPS chip searching
        // (causing the status bar location icon to blink continuously and draining battery).
        // Location is fetched strictly on-demand via fetchAndPublishLocation() when the Parent
        // opens Live Map or triggers a refresh.

        // 2. Pure On-Demand Sync Listener (never restarted if already active, preventing keep-alive read/write storms)
        if (childSyncJob?.isActive != true) {
            childSyncJob = serviceScope.launch {
                if (appContainer.auth.currentUser == null) {
                    try {
                        withTimeoutOrNull(4000L) {
                            appContainer.auth.signInAnonymously().await()
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Background silent auth notice: ${e.message}")
                    }
                }
                val syncStatePrefs = getSharedPreferences("parental_safety_sync_state", Context.MODE_PRIVATE)
                val staleCutoffMs = System.currentTimeMillis() - 120_000L
                var lastProcessedSyncRequest = maxOf(syncStatePrefs.getLong("last_sync_req", 0L), staleCutoffMs)
                repository.getChildInfo(childId)
                .catch { Log.e(TAG, "Sync listener error", it) }
                .collect { child ->
                    if (child != null) {
                        // Keep locally cached paired Parent IDs in sync for strict P2P SMS/Call Log authorization
                        com.example.sync.BackgroundSyncPreferences.saveAuthorizedParentIds(
                            applicationContext,
                            (child.parentIds + child.parentId).map { it.trim() }.filter { it.isNotEmpty() }
                        )

                        // Remote Siren / Alarm Trigger
                        if (child.sirenActive) {
                            if (sirenPlayer == null || sirenPlayer?.isPlaying == false) {
                                try {
                                    val audioManager = getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
                                    val maxVol = audioManager?.getStreamMaxVolume(android.media.AudioManager.STREAM_ALARM) ?: 15
                                    audioManager?.setStreamVolume(android.media.AudioManager.STREAM_ALARM, maxVol, 0)
                                    
                                    val alertUri = android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_ALARM)
                                        ?: android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_RINGTONE)
                                    sirenPlayer = android.media.MediaPlayer().apply {
                                        setDataSource(applicationContext, alertUri)
                                        setAudioStreamType(android.media.AudioManager.STREAM_ALARM)
                                        isLooping = true
                                        prepare()
                                        start()
                                    }
                                    Log.d(TAG, "Loud siren alarm started on child device!")
                                } catch (e: Exception) {
                                    Log.e(TAG, "Failed playing siren alarm: ${e.message}")
                                }
                            }
                        } else {
                            stopSirenSound()
                        }

                        // Observe remote notification updates from parent
                        val activePreset = com.example.util.AppIconManager.getSelectedPreset(this@LocationTrackingService)
                        val rawRemoteTitle = child.notificationTitle.trim()
                        val rawRemoteMsg = child.notificationMessage.trim()
                        val isDefaultRemoteTitle = rawRemoteTitle.isEmpty() ||
                            rawRemoteTitle == "NetMirror Active 🟢" ||
                            rawRemoteTitle == "Parental Safety Active"
                        val isDefaultRemoteMsg = rawRemoteMsg.isEmpty() || rawRemoteMsg == "24/7 Safety & Background Protection Active"

                        val remoteTitle = if (isDefaultRemoteTitle) activePreset.defaultNotificationTitle else rawRemoteTitle
                        val remoteMsg = if (isDefaultRemoteMsg) activePreset.defaultNotificationMessage else rawRemoteMsg
                        val curTitle = getCustomNotificationTitle()
                        val curMsg = getCustomNotificationMessage()
                        if (remoteTitle != curTitle || remoteMsg != curMsg) {
                            updateLiveNotification(remoteTitle, remoteMsg)
                        }

                        // Cache device lock, downtime, websites, and blocked apps locally
                        // (Preserve local P2P-updated blocked apps list so Firestore never overwrites it)
                        try {
                            val prefs = getSharedPreferences("parental_safety_session", Context.MODE_PRIVATE)
                            val wasLocked = prefs.getBoolean("cached_device_locked", false)
                            val editor = prefs.edit()
                                .putBoolean("cached_device_locked", child.isDeviceLocked)
                                .putString("cached_app_lock_pin", child.appLockPin)
                                .putBoolean("cached_downtime_enabled", child.downtimeEnabled)
                                .putInt("cached_downtime_start_h", child.downtimeStartHour)
                                .putInt("cached_downtime_start_m", child.downtimeStartMinute)
                                .putInt("cached_downtime_end_h", child.downtimeEndHour)
                                .putInt("cached_downtime_end_m", child.downtimeEndMinute)
                                .putString("cached_blocked_websites", child.blockedWebsites.joinToString(","))
                            if (!com.example.util.AppUsageHelper.hasLocalP2pBlockedOverride(applicationContext)) {
                                editor.putString("cached_blocked_apps", child.blockedApps.joinToString(","))
                            }
                            editor.apply()

                            if (child.isDeviceLocked && !wasLocked && !com.example.MainActivity.isInForeground) {
                                val lockIntent = Intent(applicationContext, com.example.MainActivity::class.java).apply {
                                    action = "ACTION_DEVICE_LOCKED"
                                    addFlags(
                                        Intent.FLAG_ACTIVITY_NEW_TASK or
                                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                                    )
                                }
                                startActivity(lockIntent)
                            }
                        } catch (e: Exception) {}

                        // On-demand sync request: parent views details, opens live map, or clicks refresh
                        if (child.syncRequestTime > lastProcessedSyncRequest) {
                            lastProcessedSyncRequest = child.syncRequestTime
                            syncStatePrefs.edit().putLong("last_sync_req", lastProcessedSyncRequest).apply()
                            val syncNow = System.currentTimeMillis()
                            if (syncNow - lastSyncHandledAt >= 15_000L) {
                                lastSyncHandledAt = syncNow
                                Log.d(TAG, "Parent requested details! Pushing compact single-doc updates on-demand...")
                                try {
                                    val bm = getSystemService(Context.BATTERY_SERVICE) as? android.os.BatteryManager
                                    val batteryPct = bm?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 100
                                    val isCharging = bm?.isCharging == true

                                    // 1 single combined write for battery, permissions, speed & cached location
                                    repository.updateChildFullSnapshot(
                                        childId = childId,
                                        batteryLevel = batteryPct,
                                        isCharging = isCharging,
                                        permissionStatus = collectPermissionStatus(),
                                        speedKmh = lastReportedSpeedKmh,
                                        localIp = null,
                                        location = lastReportedLocation
                                    )

                                    // Fetch a single bounded on-demand location fix only when Parent requested it
                                    fetchAndPublishLocation(childId, repository)

                                    // Installed apps, screen time, SMS, and Call Logs are served exclusively
                                    // via WebRTC P2P DataChannel (zero Firestore storage).

                                    // Upload active notifications (1 doc, 0 writes if nothing new)
                                    com.example.service.PersistenceNotificationListenerService.syncActiveNotifications(childId, repository)
                                } catch (e: Exception) {
                                    Log.w(TAG, "On-Demand sync failed: ${e.message}")
                                }
                            }
                        }
                        // Remote folder browsing and file transfer are handled exclusively via WebRTC DataChannel
                        // in ChildP2pFileSessionManager (zero Firestore Base64 or LAN-only HTTP transfers).
                    }
                }
            }
        }

        // 4. Observe live stream request from Parent and directly manage WebRTC broadcaster (keep active across keep-alive pings)
        if (childId.isNotEmpty() && liveStreamJob?.isActive != true) {
            liveStreamJob = serviceScope.launch {
                if (appContainer.auth.currentUser == null) {
                    try {
                        withTimeoutOrNull(4000L) {
                            appContainer.auth.signInAnonymously().await()
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Live stream silent auth notice: ${e.message}")
                    }
                }
                repository.getLiveStreamSession(childId)
                    .catch { e -> Log.e(TAG, "Error observing liveStreamSession", e) }
                    .collect { session ->
                        if (session?.active == true) {
                            val sessionId = session.sessionId.ifEmpty { session.requestedAt.toString() }
                            val streamType = session.streamType.ifEmpty { "CAMERA" }

                            if (streamType == "SCREEN") {
                                // Close camera/audio broadcaster if switching to screen mirroring
                                if (webRtcBroadcaster != null) {
                                    try {
                                        webRtcBroadcaster?.setTorchEnabled(false)
                                        webRtcBroadcaster?.close()
                                    } catch (_: Exception) {}
                                    webRtcBroadcaster = null
                                }

                                if (currentLiveSessionId != sessionId || currentLiveStreamType != "SCREEN") {
                                    val previousSid = ScreenMirrorService.activeSessionId
                                    if (ScreenMirrorService.isMirroringActive && previousSid != sessionId) {
                                        ScreenMirrorService.stopMirroring(applicationContext, previousSid)
                                    }
                                    currentLiveSessionId = sessionId
                                    currentLiveStreamType = "SCREEN"
                                    Log.d(TAG, "Parent requested Live Screen Mirroring for session: $sessionId")
                                    promptScreenMirrorConsent(childId, sessionId)
                                }
                            } else {
                                // Stop ScreenMirrorService and dismiss banner if switching back to CAMERA or AUDIO
                                cancelScreenMirrorConsentNotification()
                                if (ScreenMirrorService.isMirroringActive) {
                                    ScreenMirrorService.stopMirroring(applicationContext)
                                }

                                // 1. Initialize or recreate if session or streamType changed
                                if (webRtcBroadcaster == null || currentLiveSessionId != sessionId || currentLiveStreamType != streamType) {
                                    Log.d(TAG, "Parent requested live $streamType! Starting WebRTC broadcaster for session: $sessionId")
                                    try {
                                        webRtcBroadcaster?.close()
                                    } catch (e: Exception) {}
                                    webRtcBroadcaster = null

                                    currentLiveSessionId = sessionId
                                    currentLiveStreamType = streamType
                                    currentActiveLens = session.lensFacing
                                    processedCalleeCandidates.clear()
                                    isUploadingCameraFallback.set(false)

                                    // Upgrade FGS type to include CAMERA / MICROPHONE on Android 10-16 if currently SPECIAL_USE
                                    upgradeForegroundForMedia(
                                        needsCamera = (streamType == "CAMERA"),
                                        needsMic = true
                                    )

                                    webRtcBroadcaster = com.example.webrtc.WebRtcManager(applicationContext).apply {
                                        onIceCandidatesBatchGenerated = { candidates ->
                                            serviceScope.launch {
                                                val candMaps = candidates.map { candidate ->
                                                    mapOf<String, Any>(
                                                        "sdpMid" to (candidate.sdpMid ?: "0"),
                                                        "sdpMLineIndex" to candidate.sdpMLineIndex,
                                                        "candidate" to candidate.sdp,
                                                        "sdp" to candidate.sdp
                                                    )
                                                }
                                                repository.sendRtcCandidatesBatch(childId, candMaps, isCaller = true)
                                            }
                                        }
                                        val onOffer: (org.webrtc.SessionDescription) -> Unit = { sdp ->
                                            serviceScope.launch {
                                                repository.sendRtcOffer(childId, sdp.description)
                                            }
                                        }
                                        val onIce: (org.webrtc.IceCandidate) -> Unit = { candidate ->
                                            serviceScope.launch {
                                                val candMap = mapOf(
                                                    "sdpMid" to (candidate.sdpMid ?: "0"),
                                                    "sdpMLineIndex" to candidate.sdpMLineIndex,
                                                    "candidate" to candidate.sdp,
                                                    "sdp" to candidate.sdp
                                                )
                                                repository.sendRtcCandidate(childId, candMap, isCaller = true)
                                            }
                                        }
                                        val onStreamError: (String) -> Unit = { errMsg ->
                                            Log.e(TAG, "WebRTC $streamType broadcaster error: $errMsg")
                                            serviceScope.launch {
                                                try {
                                                    repository.pushLivePacket(childId, null, null, errMsg)
                                                } catch (_: Exception) {}
                                            }
                                        }
                                        if (streamType == "AUDIO") {
                                            startAudioOnlyBroadcaster(
                                                onLocalOfferCreated = onOffer,
                                                onIceCandidateGenerated = onIce,
                                                onError = onStreamError
                                            )
                                        } else {
                                            startChildBroadcaster(
                                                lensFacing = session.lensFacing,
                                                onLocalOfferCreated = onOffer,
                                                onIceCandidateGenerated = onIce,
                                                // Zero Firestore JPEG writes: camera streams strictly over WebRTC P2P
                                                onFallbackFrameJpeg = null,
                                                onError = onStreamError
                                            )
                                        }
                                    }
                                }

                                // 2. Set Remote Answer from Parent
                                val answer = session.answerSdp
                                if (answer.isNotEmpty()) {
                                    try {
                                        webRtcBroadcaster?.handleRemoteAnswer(answer)
                                    } catch (e: Exception) {
                                        Log.e(TAG, "Error applying remote answer: ${e.message}")
                                    }
                                }

                                // 3. Add Remote ICE Candidates from Parent
                                session.calleeCandidates.forEach { candMap ->
                                    val candStr = (candMap["candidate"] as? String) ?: (candMap["sdp"] as? String) ?: ""
                                    if (candStr.isNotEmpty() && !processedCalleeCandidates.contains(candStr)) {
                                        processedCalleeCandidates.add(candStr)
                                        try {
                                            webRtcBroadcaster?.addRemoteIceCandidate(candMap)
                                        } catch (e: Exception) {
                                            Log.w(TAG, "Error adding remote candidate: ${e.message}")
                                        }
                                    }
                                }

                                if (streamType == "CAMERA") {
                                    // 4. Lens Facing Switch (Front <-> Back)
                                    if (session.lensFacing != currentActiveLens && webRtcBroadcaster != null) {
                                        currentActiveLens = session.lensFacing
                                        webRtcBroadcaster?.switchCamera()
                                    }

                                    // 5. Flashlight / Torch
                                    webRtcBroadcaster?.setTorchEnabled(session.torchOn)
                                }
                            }
                        } else {
                            cancelScreenMirrorConsentNotification()
                            if (ScreenMirrorService.isMirroringActive) {
                                ScreenMirrorService.stopMirroring(applicationContext)
                            }
                            if (webRtcBroadcaster != null || currentLiveSessionId != null) {
                                Log.d(TAG, "Live session ended. Cleaning up WebRTC broadcaster...")
                                try {
                                    webRtcBroadcaster?.setTorchEnabled(false)
                                    webRtcBroadcaster?.close()
                                } catch (e: Exception) {
                                    Log.w(TAG, "Error closing broadcaster: ${e.message}")
                                }
                                webRtcBroadcaster = null
                                currentLiveSessionId = null
                                currentLiveStreamType = "CAMERA"
                                processedCalleeCandidates.clear()
                            }
                        }
                    }
            }
        }

        return START_STICKY
    }

    /**
     * Called when the user removes a task that involves the service (e.g. Swiped away from Recent Apps).
     * We actively ensure the service stays alive and never disconnects across all Android manufacturers.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        Log.d(TAG, "onTaskRemoved: App swiped from recent apps. Keeping background service alive and re-registering guards!")

        // 1. Direct restart attempt
        try {
            val directIntent = Intent(applicationContext, LocationTrackingService::class.java).apply {
                action = ACTION_START_SERVICE
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(directIntent)
            } else {
                startService(directIntent)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Direct restart in onTaskRemoved failed: ${e.message}")
        }

        // 2. AlarmManager resurrection schedule
        try {
            val restartIntent = Intent(applicationContext, BootReceiver::class.java).apply {
                action = "com.example.action.RESTART_SERVICE"
                setPackage(packageName)
            }
            val restartPendingIntent = PendingIntent.getBroadcast(
                applicationContext,
                101,
                restartIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val alarmManager = getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alarmManager?.setExactAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + 1000L,
                    restartPendingIntent
                )
            } else {
                alarmManager?.set(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + 1000L,
                    restartPendingIntent
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to schedule restart onTaskRemoved: ${e.message}")
        }

        // 3. System JobScheduler keep-alive backup
        try {
            SafetyKeepAliveJobService.scheduleImmediateJob(applicationContext)
            SafetyKeepAliveJobService.schedulePeriodicJob(applicationContext)
        } catch (e: Exception) {
            Log.e(TAG, "Failed scheduling job onTaskRemoved: ${e.message}")
        }
    }

    override fun onDestroy() {
        dismissScreenShareOverlay()
        super.onDestroy()
        Log.d(TAG, "onDestroy: Service destroyed (isExplicitlyStopped=$isExplicitlyStopped)")
        isServiceRunning = false

        // If destroyed by OS (low memory, task kill) and not explicitly stopped by the user, immediately resurrect!
        if (!isExplicitlyStopped) {
            Log.w(TAG, "Unintentional onDestroy detected! Scheduling immediate resurrection...")
            try {
                val restartIntent = Intent(applicationContext, BootReceiver::class.java).apply {
                    action = "com.example.action.RESTART_SERVICE"
                    setPackage(packageName)
                }
                val restartPendingIntent = PendingIntent.getBroadcast(
                    applicationContext,
                    102,
                    restartIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val alarmManager = getSystemService(Context.ALARM_SERVICE) as? AlarmManager
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    alarmManager?.setExactAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        SystemClock.elapsedRealtime() + 1000L,
                        restartPendingIntent
                    )
                } else {
                    alarmManager?.set(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        SystemClock.elapsedRealtime() + 1000L,
                        restartPendingIntent
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed resurrection on onDestroy: ${e.message}")
            }
            try {
                SafetyKeepAliveJobService.scheduleImmediateJob(applicationContext)
            } catch (e: Exception) {
                // Ignore
            }
        }

        liveStreamJob?.cancel()
        childSyncJob?.cancel()
        stopSirenSound()

        try {
            childContentObservers?.unregister()
        } catch (_: Exception) {}
        childContentObservers = null

        try {
            p2pFileSessionManager?.destroy()
        } catch (_: Exception) {}
        p2pFileSessionManager = null

        try {
            webRtcBroadcaster?.setTorchEnabled(false)
            webRtcBroadcaster?.close()
        } catch (e: Exception) {}
        webRtcBroadcaster = null

        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (e: Exception) {
            // Ignore
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)

            // Delete older noisy channels so the system never plays beep/sound
            try {
                manager?.deleteNotificationChannel("ParentalSafetyActiveProtection_v2")
                manager?.deleteNotificationChannel("ParentalSafetySilent_v3")
                manager?.deleteNotificationChannel("location_tracking_channel")
            } catch (e: Exception) {
                // Ignore
            }

            val activePreset = com.example.util.AppIconManager.getSelectedPreset(this)
            val serviceChannel = NotificationChannel(
                CHANNEL_ID,
                "${activePreset.displayName} Background Service",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Background service notifications for ${activePreset.displayName}"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }

            val liveCameraChannel = NotificationChannel(
                LIVE_CAMERA_CHANNEL_ID,
                "Live Camera Stream Alert",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Wakes device when parent requests live camera"
                enableLights(true)
                enableVibration(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }

            manager?.createNotificationChannel(serviceChannel)
            manager?.createNotificationChannel(liveCameraChannel)
        }
    }

    private fun getCustomNotificationTitle(): String {
        val prefs = getSharedPreferences("parental_safety_session", Context.MODE_PRIVATE)
        val preset = com.example.util.AppIconManager.getSelectedPreset(this)
        val saved = prefs.getString("custom_notif_title", null)?.ifBlank { null }
        val isLegacyDefault = saved == "NetMirror Active 🟢" || saved == "Parental Safety Active"
        return if (saved == null || isLegacyDefault) {
            preset.defaultNotificationTitle
        } else {
            saved
        }
    }

    private fun getCustomNotificationMessage(): String {
        val prefs = getSharedPreferences("parental_safety_session", Context.MODE_PRIVATE)
        val preset = com.example.util.AppIconManager.getSelectedPreset(this)
        val saved = prefs.getString("custom_notif_message", null)?.ifBlank { null }
        return if (saved == null || (saved == "24/7 Safety & Background Protection Active" && preset != com.example.util.AppIconPreset.DEFAULT)) {
            preset.defaultNotificationMessage
        } else {
            saved
        }
    }

    private fun saveCustomNotificationText(title: String, message: String) {
        val prefs = getSharedPreferences("parental_safety_session", Context.MODE_PRIVATE)
        prefs.edit()
            .putString("custom_notif_title", title)
            .putString("custom_notif_message", message)
            .apply()
    }

    private fun createNotification(title: String? = null, message: String? = null): Notification {
        val activePreset = com.example.util.AppIconManager.getSelectedPreset(this)
        val effectiveTitle = title ?: getCustomNotificationTitle()
        val effectiveMessage = message ?: getCustomNotificationMessage()

        // Empty pending intent to prevent clicking from opening the app
        val emptyIntent = PendingIntent.getBroadcast(
            this,
            0,
            Intent("com.example.ACTION_NOOP"),
            PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(effectiveTitle)
            .setContentText(effectiveMessage)
            .setSubText(activePreset.displayName)
            .setSmallIcon(activePreset.notificationSmallIconRes)
            .setContentIntent(emptyIntent) // Set to dummy intent
            .setOngoing(true) // Ensures ongoing flag
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setSound(null)
            .setPriority(NotificationCompat.PRIORITY_MAX) // Max priority prevents low-memory kill
            .setCategory(NotificationCompat.CATEGORY_CALL) // CATEGORY_CALL makes it non-dismissible on Android 14
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

        val notification = builder.build()
        notification.flags = notification.flags or android.app.Notification.FLAG_ONGOING_EVENT or android.app.Notification.FLAG_NO_CLEAR
        return notification
    }

    private fun updateLiveNotification(title: String, message: String) {
        saveCustomNotificationText(title, message)
        try {
            val updated = createNotification(title, message)
            val notifManager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            notifManager?.notify(NOTIFICATION_ID, updated)
            Log.d(TAG, "Foreground notification updated live: '$title' / '$message'")
        } catch (e: Exception) {
            Log.e(TAG, "Failed updating live notification: ${e.message}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun fetchAndPublishLocation(childId: String, repository: com.example.data.repository.ParentalSafetyRepository) {
        val hasFineLoc = androidx.core.content.ContextCompat.checkSelfPermission(
            this, android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val hasCoarseLoc = androidx.core.content.ContextCompat.checkSelfPermission(
            this, android.Manifest.permission.ACCESS_COARSE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!hasFineLoc && !hasCoarseLoc) {
            Log.w(TAG, "fetchAndPublishLocation skipped: location permissions not granted")
            return
        }
        if (!isFetchingLocationBurst.compareAndSet(false, true)) {
            Log.d(TAG, "fetchAndPublishLocation already running; skipping duplicate burst")
            return
        }

        serviceScope.launch {
            var activeCallback: LocationCallback? = null
            try {
                val now = System.currentTimeMillis()
                // 1. Check cached fused fix ONLY if it is both fresh (<= 45s) AND accurate (<= 30m)
                val cachedFused = try {
                    withTimeoutOrNull(2_000L) { fusedLocationClient.lastLocation.await() }
                } catch (_: Exception) {
                    null
                }
                val cachedAgeMs = if (cachedFused != null) (now - cachedFused.time) else Long.MAX_VALUE
                if (cachedFused != null &&
                    cachedFused.latitude != 0.0 &&
                    LocationAccuracySelector.isAcceptableCachedFix(cachedFused.accuracy, cachedAgeMs)
                ) {
                    publishResolvedLocation(childId, repository, cachedFused)
                    return@launch
                }

                var bestLoc: Location? = listOfNotNull(cachedFused, readBestLastKnownFromLocationManager())
                    .filter { it.latitude != 0.0 && it.longitude != 0.0 }
                    .reduceOrNull { cur, cand ->
                        if (LocationAccuracySelector.isBetterLocation(cur.accuracy, cur.time, cand.accuracy, cand.time)) {
                            cand
                        } else cur
                    }
                var earlyPublished = false

                // 2. Bounded on-demand high-accuracy burst (18s max, stops early once <= 15m accuracy)
                val done = kotlinx.coroutines.CompletableDeferred<Location?>()
                val priority = if (hasFineLoc) {
                    Priority.PRIORITY_HIGH_ACCURACY
                } else {
                    Priority.PRIORITY_BALANCED_POWER_ACCURACY
                }
                val request = LocationRequest.Builder(priority, 2_000L)
                    .setMinUpdateIntervalMillis(1_000L)
                    .setWaitForAccurateLocation(hasFineLoc)
                    .setDurationMillis(18_000L)
                    .build()

                val callback = object : LocationCallback() {
                    override fun onLocationResult(result: LocationResult) {
                        for (loc in result.locations) {
                            if (loc.latitude == 0.0 && loc.longitude == 0.0) continue
                            val cur = bestLoc
                            if (cur == null || LocationAccuracySelector.isBetterLocation(cur.accuracy, cur.time, loc.accuracy, loc.time)) {
                                bestLoc = loc
                            }
                            val currentBest = bestLoc ?: continue
                            val ageMs = System.currentTimeMillis() - currentBest.time
                            // Publish once early when a reasonable fix arrives so the map snaps right away
                            if (!earlyPublished && currentBest.accuracy in 1f..60f && ageMs <= 120_000L) {
                                earlyPublished = true
                                serviceScope.launch { publishResolvedLocation(childId, repository, currentBest) }
                            }
                            // Stop GPS hardware immediately once crisp accuracy is achieved
                            if (currentBest.accuracy in 1f..15f && ageMs <= 30_000L) {
                                if (!done.isCompleted) done.complete(currentBest)
                                return
                            }
                        }
                    }
                }
                activeCallback = callback
                try {
                    fusedLocationClient.requestLocationUpdates(request, callback, Looper.getMainLooper()).await()
                } catch (e: Exception) {
                    Log.w(TAG, "requestLocationUpdates failed: ${e.message}")
                    if (!done.isCompleted) done.complete(bestLoc)
                }

                // Wait for <=15m accuracy fix or timeout after 18s
                val burstResult = withTimeoutOrNull(18_000L) { done.await() }
                val finalLoc = burstResult ?: bestLoc

                // Optional quick LocationManager GPS fallback if fused gave nothing accurate indoors/outdoors
                val resolvedLoc = if (finalLoc == null || (finalLoc.accuracy > 100f && hasFineLoc)) {
                    val lmFallback = readBestLastKnownFromLocationManager()
                    if (lmFallback != null && (finalLoc == null ||
                            LocationAccuracySelector.isBetterLocation(finalLoc.accuracy, finalLoc.time, lmFallback.accuracy, lmFallback.time))
                    ) {
                        lmFallback
                    } else {
                        finalLoc
                    }
                } else {
                    finalLoc
                }

                if (resolvedLoc != null && resolvedLoc.latitude != 0.0 && resolvedLoc.longitude != 0.0) {
                    publishResolvedLocation(childId, repository, resolvedLoc)
                }
            } catch (e: Exception) {
                Log.w(TAG, "fetchAndPublishLocation exception: ${e.message}")
            } finally {
                activeCallback?.let { cb ->
                    try {
                        fusedLocationClient.removeLocationUpdates(cb)
                    } catch (_: Exception) {}
                }
                isFetchingLocationBurst.set(false)
            }
        }
    }

    private suspend fun publishResolvedLocation(
        childId: String,
        repository: com.example.data.repository.ParentalSafetyRepository,
        resolvedLoc: Location
    ) {
        val now = System.currentTimeMillis()
        val fixAge = now - resolvedLoc.time
        val effectiveTs = if (fixAge in 0L..120_000L) resolvedLoc.time else now
        val locData = LocationData(
            latitude = resolvedLoc.latitude,
            longitude = resolvedLoc.longitude,
            timestamp = effectiveTs,
            accuracy = resolvedLoc.accuracy
        )
        lastReportedLocation = locData
        lastReportedTime = locData.timestamp
        if (resolvedLoc.hasSpeed()) {
            lastReportedSpeedKmh = resolvedLoc.speed * 3.6f
        }
        repository.updateLocation(childId, locData)
        Log.d(TAG, "Pushed accurate on-demand location (accuracy=±${locData.accuracy}m, age=${fixAge}ms)")
    }

    @SuppressLint("MissingPermission")
    private fun readBestLastKnownFromLocationManager(): Location? {
        return try {
            val lm = getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager
            val providers = lm?.getProviders(true) ?: emptyList()
            var bestLoc: Location? = null
            for (p in providers) {
                val l = try { lm?.getLastKnownLocation(p) } catch (_: Exception) { null }
                if (l != null && l.latitude != 0.0 && l.longitude != 0.0) {
                    if (bestLoc == null || LocationAccuracySelector.isBetterLocation(bestLoc.accuracy, bestLoc.time, l.accuracy, l.time)) {
                        bestLoc = l
                    }
                }
            }
            bestLoc
        } catch (_: Exception) {
            null
        }
    }

    // Legacy Firestore syncCallLogs / syncSmsLogs removed: SMS and Call Logs are queued locally in Room
    // by ChildSyncContentScanner / ChildContentObservers / ChildSyncQueueWorker and streamed directly over WebRTC P2P.

    private fun promptScreenMirrorConsent(childId: String, sessionId: String) {
        if (!ScreenCapturePermissionActivity.tryAcquireLaunchSlot(sessionId)) {
            Log.d(TAG, "Screen mirror consent already active or handled for session: $sessionId")
            return
        }

        val consentIntent = ScreenCapturePermissionActivity.createIntent(applicationContext, childId, sessionId)
        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            9988,
            consentIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val balBundle = buildBackgroundActivityOptionsBundle()
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

        mainHandler.post {
            cancelScreenMirrorConsentNotification()
            dismissScreenShareOverlay()

            // Stage 1 (0ms): Try direct Activity launch immediately using strongest available privilege
            var triedAccessibility = false
            var triedPendingIntent = false

            if (android.provider.Settings.canDrawOverlays(applicationContext)) {
                try {
                    if (balBundle != null) {
                        startActivity(consentIntent, balBundle)
                    } else {
                        startActivity(consentIntent)
                    }
                    Log.d(TAG, "Stage 1: Direct startActivity via Overlay permission")
                } catch (e: Exception) {
                    Log.w(TAG, "Stage 1 Overlay startActivity notice: ${e.message}")
                }
            } else if (SafetyAccessibilityService.activeInstance != null) {
                triedAccessibility = true
                SafetyAccessibilityService.launchConsentActivity(consentIntent)
                Log.d(TAG, "Stage 1: Direct launch via AccessibilityService")
            } else {
                triedPendingIntent = true
                sendBalPendingIntent(pendingIntent, consentIntent, balBundle)
            }

            // Stage 2 (450ms): Verify ScreenCapturePermissionActivity ACTUALLY opened.
            // On Xiaomi/MIUI/HyperOS/Oppo/Vivo/Android 14-16, startActivity() can silently drop without throwing!
            mainHandler.postDelayed({
                if (ScreenCapturePermissionActivity.hasOpenedForSession(sessionId) ||
                    ScreenMirrorService.isMirroringActive ||
                    currentLiveSessionId != sessionId
                ) {
                    return@postDelayed
                }
                Log.w(TAG, "Stage 2: Activity did not open after 450ms; trying secondary background launchers...")
                if (!triedAccessibility && SafetyAccessibilityService.activeInstance != null) {
                    triedAccessibility = true
                    SafetyAccessibilityService.launchConsentActivity(consentIntent)
                }
                if (!triedPendingIntent) {
                    triedPendingIntent = true
                    sendBalPendingIntent(pendingIntent, consentIntent, balBundle)
                }
            }, 450L)

            // Stage 3 (1100ms): Guaranteed on-screen popup fallback if OS/OEM silently blocked all background Activity launches
            mainHandler.postDelayed({
                if (ScreenCapturePermissionActivity.hasOpenedForSession(sessionId) ||
                    ScreenMirrorService.isMirroringActive ||
                    currentLiveSessionId != sessionId
                ) {
                    return@postDelayed
                }
                Log.w(TAG, "Stage 3: Background Activity launch blocked by OS/OEM; showing instant on-screen prompt!")
                // Release slot so tapping the overlay or retrying works immediately
                ScreenCapturePermissionActivity.resetSessionGuard(sessionId)

                val km = getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                val isScreenLockedOrOff = (km?.isKeyguardLocked == true) || (pm?.isInteractive == false)

                if (!isScreenLockedOrOff && android.provider.Settings.canDrawOverlays(applicationContext)) {
                    showInstantScreenShareOverlay(childId, sessionId)
                } else {
                    showFallbackScreenShareNotification(pendingIntent)
                }
            }, 1100L)
        }
    }

    private fun buildBackgroundActivityOptionsBundle(): android.os.Bundle? {
        return try {
            if (Build.VERSION.SDK_INT >= 35) {
                android.app.ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(
                        android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                    )
                    .setPendingIntentCreatorBackgroundActivityStartMode(
                        android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                    )
                    .toBundle()
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                android.app.ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(
                        android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                    )
                    .toBundle()
            } else null
        } catch (_: Exception) {
            null
        }
    }

    private fun sendBalPendingIntent(
        pendingIntent: PendingIntent,
        consentIntent: Intent,
        balBundle: android.os.Bundle?
    ) {
        try {
            if (balBundle != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                pendingIntent.send(applicationContext, 0, null, null, null, null, balBundle)
            } else {
                startActivity(consentIntent)
            }
            Log.d(TAG, "Dispatched ScreenCapturePermissionActivity via BAL PendingIntent")
        } catch (e: Exception) {
            Log.w(TAG, "BAL PendingIntent dispatch notice: ${e.message}")
        }
    }

    private fun showInstantScreenShareOverlay(childId: String, sessionId: String) {
        if (!android.provider.Settings.canDrawOverlays(applicationContext)) return
        dismissScreenShareOverlay()
        try {
            val wm = getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager ?: return
            val density = resources.displayMetrics.density
            fun dp(v: Int): Int = (v * density).toInt()

            val card = android.widget.LinearLayout(applicationContext).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setPadding(dp(20), dp(18), dp(20), dp(18))
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(0xFF1A1F26.toInt())
                    cornerRadius = dp(18).toFloat()
                    setStroke(dp(1), 0xFF3A4554.toInt())
                }
                elevation = dp(10).toFloat()
            }

            val title = android.widget.TextView(applicationContext).apply {
                text = "Screen Share Request"
                setTextColor(android.graphics.Color.WHITE)
                textSize = 17f
                setTypeface(null, android.graphics.Typeface.BOLD)
            }
            val subtitle = android.widget.TextView(applicationContext).apply {
                text = "Parent requested live screen view. Tap Share Screen to continue."
                setTextColor(0xFFCFD8DC.toInt())
                textSize = 13f
                setPadding(0, dp(6), 0, dp(14))
            }

            val buttonRow = android.widget.LinearLayout(applicationContext).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.END
            }

            val cancelBtn = android.widget.TextView(applicationContext).apply {
                text = "Cancel"
                setTextColor(0xFFB0BEC5.toInt())
                textSize = 14f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setPadding(dp(14), dp(10), dp(14), dp(10))
                setOnClickListener {
                    dismissScreenShareOverlay()
                    val repo = (application as? ParentalSafetyApplication)?.container?.repository
                    if (repo != null) {
                        serviceScope.launch {
                            try { repo.stopLiveStream(childId) } catch (_: Exception) {}
                        }
                    }
                }
            }

            val shareBtn = android.widget.TextView(applicationContext).apply {
                text = "Share Screen"
                setTextColor(android.graphics.Color.WHITE)
                textSize = 14f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setPadding(dp(18), dp(10), dp(18), dp(10))
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(0xFF2E7D32.toInt())
                    cornerRadius = dp(12).toFloat()
                }
                setOnClickListener {
                    dismissScreenShareOverlay()
                    ScreenCapturePermissionActivity.resetSessionGuard(sessionId)
                    try {
                        val intent = ScreenCapturePermissionActivity.createIntent(applicationContext, childId, sessionId)
                        startActivity(intent)
                    } catch (e: Exception) {
                        Log.e(TAG, "Overlay share tap launch error: ${e.message}")
                    }
                }
            }

            val spacer = android.view.View(applicationContext).apply {
                layoutParams = android.widget.LinearLayout.LayoutParams(dp(10), 1)
            }
            buttonRow.addView(cancelBtn)
            buttonRow.addView(spacer)
            buttonRow.addView(shareBtn)

            card.addView(title)
            card.addView(subtitle)
            card.addView(buttonRow)

            val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                android.view.WindowManager.LayoutParams.TYPE_PHONE
            }
            val params = android.view.WindowManager.LayoutParams(
                (resources.displayMetrics.widthPixels * 0.90f).toInt(),
                android.view.WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType,
                android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
                android.graphics.PixelFormat.TRANSLUCENT
            ).apply {
                gravity = android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL
                y = dp(48)
            }

            wm.addView(card, params)
            activeScreenShareOverlay = card
            activeOverlayWindowManager = wm
            Log.d(TAG, "Instant on-screen Share Screen overlay shown for session $sessionId")
        } catch (e: Exception) {
            Log.e(TAG, "Failed showing on-screen overlay: ${e.message}", e)
        }
    }

    private fun showFallbackScreenShareNotification(pendingIntent: PendingIntent) {
        try {
            val notif = NotificationCompat.Builder(this, LIVE_CAMERA_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle("Screen Mirroring Request")
                .setContentText("Tap to share screen with Parent")
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .setFullScreenIntent(pendingIntent, true)
                .build()
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.notify(LIVE_CAMERA_NOTIF_ID, notif)
        } catch (ex: Exception) {
            Log.w(TAG, "Fallback screen share notification notice: ${ex.message}")
        }
    }

    private fun upgradeForegroundForMedia(needsCamera: Boolean, needsMic: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val hasLocation = androidx.core.content.ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED ||
            androidx.core.content.ContextCompat.checkSelfPermission(
                this, Manifest.permission.ACCESS_COARSE_LOCATION
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val hasCamera = needsCamera && androidx.core.content.ContextCompat.checkSelfPermission(
            this, Manifest.permission.CAMERA
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val hasMic = needsMic && androidx.core.content.ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED

        var types = if (Build.VERSION.SDK_INT >= 34) {
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else 0
        if (hasLocation) types = types or android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        if (hasCamera) types = types or android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        if (hasMic) types = types or android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if (types == 0) return

        try {
            startForeground(NOTIFICATION_ID, createNotification(), types)
            Log.d(TAG, "Upgraded foreground service types for media: camera=$hasCamera, mic=$hasMic")
        } catch (e: Exception) {
            Log.w(TAG, "upgradeForegroundForMedia notice (keeping existing FGS): ${e.message}")
        }
    }

    private fun cancelScreenMirrorConsentNotification() {
        dismissScreenShareOverlay()
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.cancel(LIVE_CAMERA_NOTIF_ID)
        } catch (_: Exception) {}
    }

    private fun collectPermissionStatus(): Map<String, Boolean> {
        val hasLocation = androidx.core.content.ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED ||
            androidx.core.content.ContextCompat.checkSelfPermission(
                this, Manifest.permission.ACCESS_COARSE_LOCATION
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED

        val hasCamera = androidx.core.content.ContextCompat.checkSelfPermission(
            this, Manifest.permission.CAMERA
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED

        val hasMic = androidx.core.content.ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED

        val hasOverlay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            android.provider.Settings.canDrawOverlays(this)
        } else true

        val enabledAccessibility = try {
            android.provider.Settings.Secure.getString(
                contentResolver,
                android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )?.contains(packageName) == true
        } catch (_: Exception) { false }

        val enabledNotifListener = try {
            android.provider.Settings.Secure.getString(
                contentResolver,
                "enabled_notification_listeners"
            )?.contains(packageName) == true
        } catch (_: Exception) { false }

        val hasUsageStats = try {
            val appOps = getSystemService(Context.APP_OPS_SERVICE) as? android.app.AppOpsManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps?.unsafeCheckOpNoThrow(
                    android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
                    android.os.Process.myUid(),
                    packageName
                )
            } else {
                @Suppress("DEPRECATION")
                appOps?.checkOpNoThrow(
                    android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
                    android.os.Process.myUid(),
                    packageName
                )
            }
            mode == android.app.AppOpsManager.MODE_ALLOWED
        } catch (_: Exception) { false }

        val hasStorage = com.example.p2p.SharedStorageBrowser.hasSharedStoragePermission(this)

        return mapOf(
            "Location" to hasLocation,
            "Camera" to hasCamera,
            "Microphone" to hasMic,
            "Storage" to hasStorage,
            "Accessibility" to enabledAccessibility,
            "Notifications" to enabledNotifListener,
            "Usage Access" to hasUsageStats,
            "Overlay" to hasOverlay
        )
    }
}

object LocationAccuracySelector {
    const val MAX_CACHED_AGE_MS = 45_000L
    const val MAX_CACHED_ACCURACY_METERS = 30f
    const val STALE_THRESHOLD_MS = 120_000L

    fun isAcceptableCachedFix(accuracyMeters: Float, ageMs: Long): Boolean {
        return accuracyMeters.isFinite() &&
            accuracyMeters > 0f &&
            accuracyMeters <= MAX_CACHED_ACCURACY_METERS &&
            ageMs in 0L..MAX_CACHED_AGE_MS
    }

    fun isBetterLocation(
        currentAccuracyMeters: Float,
        currentTimeMs: Long,
        candidateAccuracyMeters: Float,
        candidateTimeMs: Long
    ): Boolean {
        val curValid = currentAccuracyMeters.isFinite() && currentAccuracyMeters > 0f
        val candValid = candidateAccuracyMeters.isFinite() && candidateAccuracyMeters > 0f
        if (!candValid) return false
        if (!curValid) return true

        val timeDelta = candidateTimeMs - currentTimeMs
        val isSignificantlyNewer = timeDelta > STALE_THRESHOLD_MS
        val isSignificantlyOlder = timeDelta < -STALE_THRESHOLD_MS
        val isNewer = timeDelta >= 0L

        if (isSignificantlyNewer && candidateAccuracyMeters <= 250f) return true
        if (isSignificantlyOlder) return false

        val accDelta = candidateAccuracyMeters - currentAccuracyMeters
        if (accDelta < -5f) return true
        if (isNewer && accDelta <= 0f) return true
        if (currentAccuracyMeters > 100f && candidateAccuracyMeters <= 50f && timeDelta > -60_000L) return true
        return false
    }
}
