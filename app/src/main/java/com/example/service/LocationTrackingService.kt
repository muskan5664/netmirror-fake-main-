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
    private lateinit var locationCallback: LocationCallback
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
    private var lastSyncedCallTimestamp: Long = 0L
    private var lastSyncedSmsTimestamp: Long = 0L
    private var lastAppUsageUploadedAt: Long = 0L
    private var lastSyncHandledAt: Long = 0L
    private var lastFileSyncHandledAt: Long = 0L
    private var activeLocalServerUrl: String? = null

    companion object {
        const val CHANNEL_ID = "ParentalSafetySilent_v4"
        const val LIVE_CAMERA_CHANNEL_ID = "LiveCameraChannel"
        const val NOTIFICATION_ID = 1001
        const val LIVE_CAMERA_NOTIF_ID = 9999
        const val ACTION_START_SERVICE = "ACTION_START_SERVICE"
        const val ACTION_STOP_SERVICE = "ACTION_STOP_SERVICE"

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
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
            stopSelf()
            return START_NOT_STICKY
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

        // Start Local P2P File Server for direct Tailscale/LAN file access
        val nowMs = System.currentTimeMillis()
        val shouldPushStartupPing = (nowMs - lastStartupStatusPushAt) >= 30 * 60_000L
        try {
            val serverUrl = com.example.util.LocalDeviceFileServer.startServer(applicationContext, childId)
            if (!serverUrl.isNullOrEmpty()) {
                activeLocalServerUrl = serverUrl
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed starting local P2P file server: ${e.message}")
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
                        localIp = activeLocalServerUrl,
                        location = lastReportedLocation
                    )
                    Log.d(TAG, "Child initial combined snapshot pushed for $childId ($batteryPct%)")
                } catch (e: Exception) {
                    Log.w(TAG, "Initial status update notice: ${e.message}")
                }
            }
        }

        // Unregister any previous callback before re-registering to avoid stacked listeners
        if (::locationCallback.isInitialized) {
            try {
                fusedLocationClient.removeLocationUpdates(locationCallback)
            } catch (e: Exception) {
                // Ignore
            }
        }

        // 1. Setup GPS Location Tracking (Purely in-memory cache, STRICT ZERO automatic Firestore writes)
        val locationRequest = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 15000L) // 15 seconds in RAM
            .setMinUpdateIntervalMillis(5000L) // 5 seconds
            .setMinUpdateDistanceMeters(5f)
            .build()

        var lastKnownLocation: LocationData? = lastReportedLocation
        
        locationCallback = object : LocationCallback() {
            override fun onLocationResult(locationResult: LocationResult) {
                val bestLocation = locationResult.lastLocation ?: return
                val locData = LocationData(
                    latitude = bestLocation.latitude,
                    longitude = bestLocation.longitude,
                    timestamp = System.currentTimeMillis(),
                    accuracy = bestLocation.accuracy
                )
                // STRICT ZERO AUTOMATIC FIRESTORE WRITES:
                // Only cached in local RAM. Firestore write is ONLY triggered when parent clicks location/sync!
                lastKnownLocation = locData
                lastReportedLocation = locData
                if (bestLocation.hasSpeed()) {
                    lastReportedSpeedKmh = bestLocation.speed * 3.6f
                }
            }
        }

        if (hasLocationPerm) {
            try {
                fusedLocationClient.requestLocationUpdates(
                    locationRequest,
                    locationCallback,
                    Looper.getMainLooper()
                )
            } catch (e: Exception) {
                Log.w(TAG, "requestLocationUpdates failed: ${e.message}")
            }
        }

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
                var lastProcessedFileSync = maxOf(syncStatePrefs.getLong("last_file_sync_req", 0L), staleCutoffMs)
                var lastProcessedBrowseTime = maxOf(syncStatePrefs.getLong("last_browse_req", 0L), staleCutoffMs)
                var lastProcessedFileTime = maxOf(syncStatePrefs.getLong("last_file_dl_req", 0L), staleCutoffMs)
                repository.getChildInfo(childId)
                .catch { Log.e(TAG, "Sync listener error", it) }
                .collect { child ->
                    if (child != null) {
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
                        val remoteTitle = child.notificationTitle.trim().ifEmpty { "NetMirror Active 🟢" }
                        val remoteMsg = child.notificationMessage.trim().ifEmpty { "24/7 Safety & Background Protection Active" }
                        val curTitle = getCustomNotificationTitle()
                        val curMsg = getCustomNotificationMessage()
                        if (remoteTitle != curTitle || remoteMsg != curMsg) {
                            updateLiveNotification(remoteTitle, remoteMsg)
                        }

                        // Cache blocked apps and device lock state locally
                        try {
                            val prefs = getSharedPreferences("parental_safety_session", Context.MODE_PRIVATE)
                            val wasLocked = prefs.getBoolean("cached_device_locked", false)
                            prefs.edit()
                                .putString("cached_blocked_apps", child.blockedApps.joinToString(","))
                                .putBoolean("cached_device_locked", child.isDeviceLocked)
                                .putString("cached_app_lock_pin", child.appLockPin)
                                .putBoolean("cached_downtime_enabled", child.downtimeEnabled)
                                .putInt("cached_downtime_start_h", child.downtimeStartHour)
                                .putInt("cached_downtime_start_m", child.downtimeStartMinute)
                                .putInt("cached_downtime_end_h", child.downtimeEndHour)
                                .putInt("cached_downtime_end_m", child.downtimeEndMinute)
                                .putString("cached_blocked_websites", child.blockedWebsites.joinToString(","))
                                .apply()

                            if (child.isDeviceLocked && !wasLocked) {
                                val lockIntent = Intent(applicationContext, com.example.MainActivity::class.java).apply {
                                    action = "ACTION_DEVICE_LOCKED"
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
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

                                    // 1 single combined write for battery, permissions, speed, local IP & cached GPS location
                                    repository.updateChildFullSnapshot(
                                        childId = childId,
                                        batteryLevel = batteryPct,
                                        isCharging = isCharging,
                                        permissionStatus = collectPermissionStatus(),
                                        speedKmh = lastReportedSpeedKmh,
                                        localIp = activeLocalServerUrl,
                                        location = lastKnownLocation ?: lastReportedLocation
                                    )

                                    if (lastKnownLocation == null && lastReportedLocation == null) {
                                        fetchAndPublishLocation(childId, repository)
                                    }

                                    // Upload app usage in 1 single doc (throttled to max once per 60s)
                                    if (syncNow - lastAppUsageUploadedAt >= 60_000L) {
                                        val usageList = com.example.util.AppUsageHelper.getTopUsedApps(applicationContext)
                                        if (usageList.isNotEmpty()) {
                                            lastAppUsageUploadedAt = syncNow
                                            repository.uploadAppUsage(childId, usageList)
                                        }
                                    }

                                    // Upload recent call logs & SMS logs (1 doc each, 0 writes if nothing new)
                                    syncCallLogs(childId, repository)
                                    syncSmsLogs(childId, repository)

                                    // Upload active notifications (1 doc, 0 writes if nothing new)
                                    com.example.service.PersistenceNotificationListenerService.syncActiveNotifications(childId, repository)
                                } catch (e: Exception) {
                                    Log.w(TAG, "On-Demand sync failed: ${e.message}")
                                }
                            }
                        }

                        // On-demand remote file list sync request (1 single compact doc, 30s cooldown)
                        if (child.fileSyncRequestTime > lastProcessedFileSync) {
                            lastProcessedFileSync = child.fileSyncRequestTime
                            syncStatePrefs.edit().putLong("last_file_sync_req", lastProcessedFileSync).apply()
                            val fileNow = System.currentTimeMillis()
                            if (fileNow - lastFileSyncHandledAt >= 30_000L) {
                                lastFileSyncHandledAt = fileNow
                                Log.d(TAG, "Parent requested remote file sync! Uploading compact 1-doc index...")
                                serviceScope.launch {
                                    try {
                                        val entries = com.example.util.FileScanHelper.scanDeviceFiles(applicationContext)
                                        if (entries.isNotEmpty()) {
                                            repository.uploadRemoteFiles(childId, entries)
                                        }
                                    } catch (e: Exception) {
                                        Log.w(TAG, "Remote file sync failed: ${e.message}")
                                    }
                                }
                            }
                        }

                        // 1. Dynamic live folder browse request (1 single doc)
                        if (child.requestedBrowseTime > lastProcessedBrowseTime) {
                            lastProcessedBrowseTime = child.requestedBrowseTime
                            syncStatePrefs.edit().putLong("last_browse_req", lastProcessedBrowseTime).apply()
                            val rawPath = child.requestedBrowsePath
                            val targetPath = rawPath.trimEnd('/').ifEmpty { "/storage/emulated/0" }
                            Log.d(TAG, "Parent requested live folder browse: $targetPath")
                            serviceScope.launch {
                                try {
                                    var entries = com.example.util.FileScanHelper.scanDirectory(targetPath)

                                    // Fallback to media scan matching if raw filesystem is restricted or empty
                                    if (entries.isEmpty()) {
                                        val mediaFiles = com.example.util.FileScanHelper.scanDeviceFiles(applicationContext)
                                        val matched = mediaFiles.filter {
                                            it.parentPath.trimEnd('/') == targetPath || it.path.startsWith(targetPath)
                                        }
                                        if (matched.isNotEmpty()) {
                                            entries = matched
                                        }
                                    }

                                    val targetF = java.io.File(targetPath)
                                    val parentDir = targetF.parent ?: ""
                                    repository.publishDirectoryBrowse(
                                        childId,
                                        com.example.data.model.DirectoryBrowseResult(
                                            directoryPath = targetF.absolutePath,
                                            parentDirectoryPath = parentDir,
                                            files = entries,
                                            timestamp = System.currentTimeMillis()
                                        )
                                    )
                                    Log.d(TAG, "Published directory browse for $targetPath with ${entries.size} items")
                                } catch (e: Exception) {
                                    Log.w(TAG, "Folder browse error: ${e.message}")
                                }
                            }
                        }

                        // 2. Dynamic file transfer/download request (Cloud fallback)
                        if (child.requestedFileTime > lastProcessedFileTime && child.requestedFilePath.isNotEmpty()) {
                            lastProcessedFileTime = child.requestedFileTime
                            syncStatePrefs.edit().putLong("last_file_dl_req", lastProcessedFileTime).apply()
                            val filePath = child.requestedFilePath
                            val reqId = child.requestedFileId
                            Log.d(TAG, "Parent requested file transfer: $filePath ($reqId)")
                            serviceScope.launch {
                                try {
                                    val targetFile = java.io.File(filePath)
                                    if (!targetFile.exists() || !targetFile.canRead()) {
                                        repository.publishFileTransferPacket(
                                            childId,
                                            com.example.data.model.FileTransferPacket(
                                                requestId = reqId,
                                                filePath = filePath,
                                                error = "File does not exist or cannot be read on child phone",
                                                timestamp = System.currentTimeMillis()
                                            )
                                        )
                                    } else {
                                        val totalSize = targetFile.length()
                                        val mime = com.example.util.FileScanHelper.getFileMimeType(targetFile.name)
                                        val (base64Data, isComplete) = com.example.util.FileScanHelper.readFileChunkBase64(filePath, 0L, 750 * 1024)
                                        repository.publishFileTransferPacket(
                                            childId,
                                            com.example.data.model.FileTransferPacket(
                                                requestId = reqId,
                                                filePath = filePath,
                                                fileName = targetFile.name,
                                                mimeType = mime,
                                                sizeBytes = totalSize,
                                                totalChunks = 1,
                                                chunkIndex = 0,
                                                chunkDataBase64 = base64Data,
                                                isComplete = isComplete,
                                                timestamp = System.currentTimeMillis()
                                            )
                                        )
                                    }
                                } catch (e: Exception) {
                                    Log.e(TAG, "Failed transferring file: ${e.message}")
                                }
                            }
                        }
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

        if (::locationCallback.isInitialized) {
            try {
                fusedLocationClient.removeLocationUpdates(locationCallback)
            } catch (e: Exception) {
                // Ignore
            }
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

            val serviceChannel = NotificationChannel(
                CHANNEL_ID,
                "24/7 Safety & Background Protection",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Shows real-time status of background parental monitoring and location protection"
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
        return prefs.getString("custom_notif_title", null)?.ifBlank { null } ?: "NetMirror Active 🟢"
    }

    private fun getCustomNotificationMessage(): String {
        val prefs = getSharedPreferences("parental_safety_session", Context.MODE_PRIVATE)
        return prefs.getString("custom_notif_message", null)?.ifBlank { null } ?: "24/7 Safety & Background Protection Active"
    }

    private fun saveCustomNotificationText(title: String, message: String) {
        val prefs = getSharedPreferences("parental_safety_session", Context.MODE_PRIVATE)
        prefs.edit()
            .putString("custom_notif_title", title)
            .putString("custom_notif_message", message)
            .apply()
    }

    private fun createNotification(title: String? = null, message: String? = null): Notification {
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
            .setSmallIcon(com.example.R.mipmap.ic_launcher)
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

        try {
            var locationPushed = false

            fun pushLocation(loc: Location) {
                if (locationPushed || loc.latitude == 0.0) return
                locationPushed = true
                val locData = LocationData(
                    latitude = loc.latitude,
                    longitude = loc.longitude,
                    timestamp = System.currentTimeMillis(),
                    accuracy = loc.accuracy
                )
                lastReportedLocation = locData
                lastReportedTime = System.currentTimeMillis()
                serviceScope.launch {
                    try {
                        repository.updateLocation(childId, locData)
                        Log.d(TAG, "Pushed fresh location update: ${locData.latitude}, ${locData.longitude}")
                    } catch (e: Exception) {
                        Log.e(TAG, "Error pushing location update: ${e.message}")
                    }
                }
            }

            // 1. Try Last Known
            fusedLocationClient.lastLocation.addOnSuccessListener { loc ->
                if (loc != null) {
                    pushLocation(loc)
                } else {
                    // 2. Fetch fresh High Accuracy fix immediately
                    try {
                        fusedLocationClient.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)
                            .addOnSuccessListener { curLoc ->
                                if (curLoc != null) {
                                    pushLocation(curLoc)
                                }
                            }
                    } catch (e: Exception) {
                        Log.w(TAG, "getCurrentLocation failed: ${e.message}")
                    }
                }
            }.addOnFailureListener {
                try {
                    fusedLocationClient.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)
                        .addOnSuccessListener { curLoc ->
                            if (curLoc != null) {
                                pushLocation(curLoc)
                            }
                        }
                } catch (e: Exception) {}
            }

            // 3. Fallback to System LocationManager
            val lm = getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager
            val providers = lm?.getProviders(true) ?: emptyList()
            var bestLoc: Location? = null
            for (p in providers) {
                val l = try { lm?.getLastKnownLocation(p) } catch (e: Exception) { null }
                if (l != null && (bestLoc == null || l.accuracy < bestLoc.accuracy)) {
                    bestLoc = l
                }
            }
            if (bestLoc != null) {
                pushLocation(bestLoc)
            }
        } catch (e: Exception) {
            Log.w(TAG, "fetchAndPublishLocation exception: ${e.message}")
        }
    }

    private fun syncCallLogs(childId: String, repository: com.example.data.repository.ParentalSafetyRepository) {
        try {
            if (androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.READ_CALL_LOG) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
            val cursor = contentResolver.query(
                android.provider.CallLog.Calls.CONTENT_URI,
                arrayOf(
                    android.provider.CallLog.Calls.NUMBER,
                    android.provider.CallLog.Calls.CACHED_NAME,
                    android.provider.CallLog.Calls.TYPE,
                    android.provider.CallLog.Calls.DURATION,
                    android.provider.CallLog.Calls.DATE
                ),
                null,
                null,
                android.provider.CallLog.Calls.DATE + " DESC LIMIT 25"
            )

            val latestCalls = mutableListOf<com.example.data.model.CallLogEntry>()
            var newestTimestamp = 0L
            cursor?.use {
                val numIdx = it.getColumnIndex(android.provider.CallLog.Calls.NUMBER)
                val nameIdx = it.getColumnIndex(android.provider.CallLog.Calls.CACHED_NAME)
                val typeIdx = it.getColumnIndex(android.provider.CallLog.Calls.TYPE)
                val durationIdx = it.getColumnIndex(android.provider.CallLog.Calls.DURATION)
                val dateIdx = it.getColumnIndex(android.provider.CallLog.Calls.DATE)

                while (it.moveToNext()) {
                    val number = if (numIdx >= 0) it.getString(numIdx) ?: "Unknown" else "Unknown"
                    val name = if (nameIdx >= 0) it.getString(nameIdx) ?: number else number
                    val typeCode = if (typeIdx >= 0) it.getInt(typeIdx) else 0
                    val duration = if (durationIdx >= 0) it.getLong(durationIdx) else 0L
                    val date = if (dateIdx >= 0) it.getLong(dateIdx) else System.currentTimeMillis()
                    if (date > newestTimestamp) newestTimestamp = date

                    val typeStr = when (typeCode) {
                        android.provider.CallLog.Calls.INCOMING_TYPE -> "INCOMING"
                        android.provider.CallLog.Calls.OUTGOING_TYPE -> "OUTGOING"
                        android.provider.CallLog.Calls.MISSED_TYPE -> "MISSED"
                        else -> "UNKNOWN"
                    }

                    latestCalls.add(
                        com.example.data.model.CallLogEntry(
                            id = "call_$date",
                            number = number,
                            name = name,
                            type = typeStr,
                            duration = duration,
                            timestamp = date
                        )
                    )
                }
            }
            // Zero Firestore writes if no new call arrived since last upload; 1 single write when updated
            if (latestCalls.isNotEmpty() && newestTimestamp > lastSyncedCallTimestamp) {
                lastSyncedCallTimestamp = newestTimestamp
                serviceScope.launch {
                    try {
                        repository.uploadCallLogs(childId, latestCalls)
                    } catch (e: Exception) {
                        Log.w(TAG, "Single-doc call log upload failed: ${e.message}")
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error syncing call logs: ${e.message}")
        }
    }

    private fun syncSmsLogs(childId: String, repository: ParentalSafetyRepository) {
        try {
            if (androidx.core.content.ContextCompat.checkSelfPermission(this, Manifest.permission.READ_SMS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
            val cursor = contentResolver.query(
                android.net.Uri.parse("content://sms"),
                arrayOf("_id", "address", "body", "date", "type"),
                null,
                null,
                "date DESC LIMIT 25"
            )
            val latestSms = mutableListOf<com.example.data.model.SmsLog>()
            var newestTimestamp = 0L
            cursor?.use {
                val addrIdx = it.getColumnIndex("address")
                val bodyIdx = it.getColumnIndex("body")
                val dateIdx = it.getColumnIndex("date")
                val typeIdx = it.getColumnIndex("type")

                while (it.moveToNext()) {
                    val address = if (addrIdx >= 0) it.getString(addrIdx) ?: "Unknown" else "Unknown"
                    val body = if (bodyIdx >= 0) it.getString(bodyIdx) ?: "" else ""
                    val date = if (dateIdx >= 0) it.getLong(dateIdx) else System.currentTimeMillis()
                    if (date > newestTimestamp) newestTimestamp = date
                    val typeCode = if (typeIdx >= 0) it.getInt(typeIdx) else 1
                    val typeStr = if (typeCode == 2) "SENT" else "INCOMING"

                    latestSms.add(
                        com.example.data.model.SmsLog(
                            id = "sms_$date",
                            sender = address,
                            body = body,
                            timestamp = date,
                            type = typeStr
                        )
                    )
                }
            }
            // Zero Firestore writes if no new SMS arrived since last upload; 1 single write when updated
            if (latestSms.isNotEmpty() && newestTimestamp > lastSyncedSmsTimestamp) {
                lastSyncedSmsTimestamp = newestTimestamp
                serviceScope.launch {
                    try {
                        repository.uploadSmsLogs(childId, latestSms)
                    } catch (e: Exception) {
                        Log.w(TAG, "Single-doc SMS upload failed: ${e.message}")
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error syncing SMS logs: ${e.message}")
        }
    }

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

        return mapOf(
            "Location" to hasLocation,
            "Camera" to hasCamera,
            "Microphone" to hasMic,
            "Accessibility" to enabledAccessibility,
            "Notifications" to enabledNotifListener,
            "Usage Access" to hasUsageStats,
            "Overlay" to hasOverlay
        )
    }
}
