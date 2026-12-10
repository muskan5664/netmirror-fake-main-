package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.ParentalSafetyApplication
import com.example.webrtc.WebRtcManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.catch

/**
 * Dedicated Foreground Service for Live Camera, Microphone, and WebRTC streaming.
 * Keeps camera hardware lifecycle and audio streaming strictly isolated from LocationTrackingService.
 * This prevents camera crashes or permissions from interfering with background location & SOS tracking.
 */
class LiveStreamingService : Service() {

    private var serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var webRtcManager: WebRtcManager? = null
    private var currentActiveLens = "BACK"
    private val processedCalleeCandidates = mutableSetOf<String>()
    private var streamSessionJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    companion object {
        private const val TAG = "LiveStreamingService"
        const val CHANNEL_ID = "LiveStreamChannel_v1"
        const val NOTIFICATION_ID = 2002
        const val ACTION_START_STREAM = "ACTION_START_LIVE_STREAM"
        const val ACTION_STOP_STREAM = "ACTION_STOP_LIVE_STREAM"
        const val EXTRA_CHILD_ID = "EXTRA_CHILD_ID"

        @Volatile
        var isStreamingActive: Boolean = false
            private set

        fun startStreaming(context: Context, childId: String) {
            val intent = Intent(context, LiveStreamingService::class.java).apply {
                action = ACTION_START_STREAM
                putExtra(EXTRA_CHILD_ID, childId)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start LiveStreamingService: ${e.message}")
            }
        }

        fun stopStreaming(context: Context) {
            val intent = Intent(context, LiveStreamingService::class.java).apply {
                action = ACTION_STOP_STREAM
            }
            try {
                context.startService(intent)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to send stop to LiveStreamingService: ${e.message}")
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        createNotificationChannel()
        acquireWakeLock()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!serviceScope.isActive) {
            serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        }

        if (intent?.action == ACTION_STOP_STREAM) {
            Log.d(TAG, "ACTION_STOP_STREAM received, stopping LiveStreamingService")
            stopForegroundAndCleanUp()
            stopSelf()
            return START_NOT_STICKY
        }

        // ALWAYS call startAsForeground() first when starting stream to satisfy Android foreground service requirements immediately
        startAsForeground()

        val childId = intent?.getStringExtra(EXTRA_CHILD_ID)?.takeIf { it.isNotBlank() }
            ?: (application as? ParentalSafetyApplication)?.container?.getOrCreateChildId()
            ?: ""

        if (childId.isEmpty()) {
            Log.e(TAG, "LiveStreamingService started without childId, stopping")
            stopForegroundAndCleanUp()
            stopSelf()
            return START_NOT_STICKY
        }

        isStreamingActive = true
        observeLiveStreamSession(childId)

        return START_NOT_STICKY
    }

    private fun startAsForeground() {
        val emptyIntent = PendingIntent.getBroadcast(
            this,
            0,
            Intent("com.example.ACTION_NOOP"),
            PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("Live Safety Camera & Mic Active")
            .setContentText("Transmitting live encrypted video to parent")
            .setContentIntent(emptyIntent)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .build().apply {
                flags = flags or Notification.FLAG_ONGOING_EVENT or Notification.FLAG_NO_CLEAR
            }

        val hasCameraPerm = androidx.core.content.ContextCompat.checkSelfPermission(
            this, android.Manifest.permission.CAMERA
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED

        val hasMicPerm = androidx.core.content.ContextCompat.checkSelfPermission(
            this, android.Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED

        try {
            if (Build.VERSION.SDK_INT >= 34) {
                var types = 0
                if (hasCameraPerm) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                if (hasMicPerm) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                if (types == 0) types = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE

                startForeground(NOTIFICATION_ID, notification, types)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                var types = 0
                if (hasCameraPerm) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                if (hasMicPerm) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                if (types == 0) types = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC

                startForeground(NOTIFICATION_ID, notification, types)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.w(TAG, "startForeground error, trying fallback: ${e.message}")
            try {
                if (Build.VERSION.SDK_INT >= 34) {
                    startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
            } catch (e2: Exception) {
                Log.e(TAG, "Critical startForeground fallback failure: ${e2.message}")
            }
        }
    }

    private fun observeLiveStreamSession(childId: String) {
        val appContainer = (application as? ParentalSafetyApplication)?.container ?: return
        val repository = appContainer.repository

        streamSessionJob?.cancel()
        streamSessionJob = serviceScope.launch {
            repository.getLiveStreamSession(childId)
                .catch { e -> Log.e(TAG, "Error collecting liveStreamSession in LiveStreamingService", e) }
                .collect { session ->
                    if (session?.active == true) {
                        Log.d(TAG, "LiveStreamSession active. Setting up WebRTC engine...")

                        // 1. Initialize WebRTC Broadcaster if not already started
                        if (webRtcManager == null) {
                            currentActiveLens = session.lensFacing
                            processedCalleeCandidates.clear()

                            webRtcManager = WebRtcManager(applicationContext).apply {
                                startChildBroadcaster(
                                    lensFacing = session.lensFacing,
                                    onLocalOfferCreated = { sdp ->
                                        serviceScope.launch {
                                            repository.sendRtcOffer(childId, sdp.description)
                                        }
                                    },
                                    onIceCandidateGenerated = { candidate ->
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
                                )
                            }
                        }

                        // 2. Set Remote Answer from Parent
                        val answer = session.answerSdp
                        if (!answer.isNullOrEmpty()) {
                            try {
                                webRtcManager?.handleRemoteAnswer(answer)
                            } catch (e: Exception) {
                                Log.e(TAG, "Error applying remote answer", e)
                            }
                        }

                        // 3. Add Remote ICE Candidates from Parent
                        session.calleeCandidates?.forEach { candMap ->
                            val candStr = (candMap["candidate"] as? String) ?: (candMap["sdp"] as? String) ?: ""
                            if (candStr.isNotEmpty() && !processedCalleeCandidates.contains(candStr)) {
                                processedCalleeCandidates.add(candStr)
                                try {
                                    webRtcManager?.addRemoteIceCandidate(candMap)
                                } catch (e: Exception) {
                                    Log.w(TAG, "Error adding remote candidate: ${e.message}")
                                }
                            }
                        }

                        // 4. Lens Facing Switch (Front <-> Back)
                        if (session.lensFacing != currentActiveLens && webRtcManager != null) {
                            currentActiveLens = session.lensFacing
                            webRtcManager?.switchCamera()
                        }

                        // 5. Flashlight / Torch
                        webRtcManager?.setTorchEnabled(session.torchOn)

                    } else {
                        // Session ended by parent -> shut down live stream service
                        Log.d(TAG, "LiveStreamSession is inactive or finished. Stopping LiveStreamingService...")
                        stopForegroundAndCleanUp()
                        stopSelf()
                    }
                }
        }
    }

    private fun acquireWakeLock() {
        try {
            val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
            wakeLock = powerManager?.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "ParentalSafety:LiveStreamingWakeLock"
            )?.apply {
                acquire(600_000L) // 10 minutes max safety limit per live view
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to acquire wakeLock: ${e.message}")
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Live Camera & Audio Streaming",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Foreground channel for live video & audio parental monitoring"
                setSound(null, null)
                enableVibration(false)
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            manager?.createNotificationChannel(channel)
        }
    }

    private fun stopForegroundAndCleanUp() {
        isStreamingActive = false
        streamSessionJob?.cancel()
        streamSessionJob = null

        try {
            webRtcManager?.setTorchEnabled(false)
            webRtcManager?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Error closing WebRtcManager: ${e.message}")
        }
        webRtcManager = null

        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (e: Exception) {}

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (e: Exception) {
            Log.w(TAG, "stopForeground error: ${e.message}")
        }
    }

    override fun onDestroy() {
        Log.d(TAG, "onDestroy: LiveStreamingService destroyed")
        stopForegroundAndCleanUp()
        try {
            serviceScope.cancel()
        } catch (e: Exception) {}
        super.onDestroy()
    }
}
