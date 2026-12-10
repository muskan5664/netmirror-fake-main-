package com.example.service

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Base64
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.ParentalSafetyApplication
import com.example.webrtc.WebRtcManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dedicated Foreground Service for MediaProjection Screen Mirroring over WebRTC.
 * Started strictly after Android's system MediaProjection consent dialog is approved.
 */
class ScreenMirrorService : Service() {

    private var serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var webRtcManager: WebRtcManager? = null
    private var sessionJob: Job? = null
    private val processedCalleeCandidates = mutableSetOf<String>()
    private var activeChildId: String = ""
    private val isUploadingFallbackFrame = AtomicBoolean(false)

    companion object {
        private const val TAG = "ScreenMirrorService"
        const val CHANNEL_ID = "ScreenMirrorChannel_v1"
        const val NOTIFICATION_ID = 2026
        const val ACTION_START_MIRROR = "ACTION_START_SCREEN_MIRROR"
        const val ACTION_STOP_MIRROR = "ACTION_STOP_SCREEN_MIRROR"
        const val EXTRA_CHILD_ID = "extra_child_id"
        const val EXTRA_SESSION_ID = "extra_session_id"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"

        @Volatile
        var isMirroringActive: Boolean = false
            private set

        @Volatile
        var activeSessionId: String? = null
            private set

        @Volatile
        var foregroundReadySessionId: String? = null
            private set

        @Volatile
        private var pendingResultCode: Int = Activity.RESULT_CANCELED

        @Volatile
        private var pendingResultData: Intent? = null

        @Volatile
        private var pendingSessionId: String = ""

        fun isForegroundReadyForSession(sessionId: String): Boolean {
            return isMirroringActive && (sessionId.isEmpty() || foregroundReadySessionId == sessionId)
        }

        fun startMirroring(
            context: Context,
            childId: String,
            sessionId: String,
            resultCode: Int,
            resultData: Intent
        ) {
            // Preserve the live IMediaProjection IBinder in-process so Android 14/15/16 OEMs never drop it during Intent parceling
            pendingResultCode = resultCode
            pendingResultData = resultData
            pendingSessionId = sessionId

            val intent = Intent(context, ScreenMirrorService::class.java).apply {
                action = ACTION_START_MIRROR
                putExtra(EXTRA_CHILD_ID, childId)
                putExtra(EXTRA_SESSION_ID, sessionId)
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, resultData)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed starting ScreenMirrorService: ${e.message}", e)
            }
        }

        fun stopMirroring(context: Context, expectedSessionId: String? = null) {
            if (!isMirroringActive) return
            val intent = Intent(context, ScreenMirrorService::class.java).apply {
                action = ACTION_STOP_MIRROR
                if (!expectedSessionId.isNullOrEmpty()) {
                    putExtra(EXTRA_SESSION_ID, expectedSessionId)
                }
            }
            try {
                context.startService(intent)
            } catch (e: Exception) {
                Log.w(TAG, "stopMirroring error: ${e.message}")
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!serviceScope.isActive) {
            serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        }

        if (intent?.action == ACTION_STOP_MIRROR) {
            val stopSessionId = intent.getStringExtra(EXTRA_SESSION_ID).orEmpty()
            val currentSid = activeSessionId.orEmpty()
            if (stopSessionId.isNotEmpty() && currentSid.isNotEmpty() && stopSessionId != currentSid) {
                Log.d(TAG, "Ignoring stale ACTION_STOP_MIRROR for $stopSessionId (active=$currentSid)")
                return START_NOT_STICKY
            }
            Log.d(TAG, "Stopping ScreenMirrorService via ACTION_STOP_MIRROR")
            stopMirrorAndCleanup()
            stopSelf()
            return START_NOT_STICKY
        }

        val childId = intent?.getStringExtra(EXTRA_CHILD_ID) ?: ""
        val sessionId = intent?.getStringExtra(EXTRA_SESSION_ID) ?: ""
        val extraResultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val inMemoryData = if (pendingResultData != null && (pendingSessionId.isEmpty() || pendingSessionId == sessionId)) {
            val d = pendingResultData
            pendingResultData = null
            d
        } else null
        val resultCode = if (inMemoryData != null && pendingResultCode == Activity.RESULT_OK) {
            pendingResultCode
        } else {
            extraResultCode
        }
        val resultData: Intent? = inMemoryData ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (childId.isEmpty() || resultCode != Activity.RESULT_OK || resultData == null) {
            Log.e(TAG, "Invalid MediaProjection parameters, stopping ScreenMirrorService")
            stopMirrorAndCleanup()
            stopSelf()
            return START_NOT_STICKY
        }

        if (!startForegroundProjection()) {
            val repo = (application as? ParentalSafetyApplication)?.container?.repository
            if (repo != null) {
                serviceScope.launch {
                    try {
                        repo.pushLivePacket(childId, null, null, "Screen error: Foreground projection blocked by system")
                    } catch (_: Exception) {}
                }
            }
            stopMirrorAndCleanup()
            stopSelf()
            return START_NOT_STICKY
        }

        activeChildId = childId
        activeSessionId = sessionId
        isMirroringActive = true

        // Initialize MediaProjection & ScreenCapturerAndroid BEFORE signaling ScreenCapturePermissionActivity to finish
        startScreenStream(childId, sessionId, resultData)
        foregroundReadySessionId = sessionId
        return START_NOT_STICKY
    }

    private fun startForegroundProjection(): Boolean {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("Screen Mirroring Active")
            .setContentText("Sharing live screen with Parent Dashboard")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()

        return try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed startForeground with MEDIA_PROJECTION: ${e.message}", e)
            false
        }
    }

    private fun startScreenStream(childId: String, expectedSessionId: String, resultData: Intent) {
        val repository = (application as? ParentalSafetyApplication)?.container?.repository ?: return

        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.cancel(LocationTrackingService.LIVE_CAMERA_NOTIF_ID)
        } catch (_: Exception) {}

        try {
            webRtcManager?.close()
        } catch (_: Exception) {}
        processedCalleeCandidates.clear()

        webRtcManager = WebRtcManager(applicationContext).apply {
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
            startScreenBroadcaster(
                mediaProjectionPermissionResultData = resultData,
                includeAudio = false,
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
                },
                // Zero Firestore JPEG writes: video streams strictly over WebRTC P2P
                onFallbackFrameJpeg = null,
                onError = { errMsg ->
                    Log.e(TAG, "WebRTC screen broadcaster error: $errMsg")
                    serviceScope.launch {
                        try {
                            repository.pushLivePacket(childId, null, null, "Screen error: $errMsg")
                        } catch (_: Exception) {}
                    }
                },
                onProjectionStopped = {
                    serviceScope.launch {
                        try {
                            repository.stopLiveStream(childId)
                        } catch (_: Exception) {}
                        stopMirrorAndCleanup()
                        stopSelf()
                    }
                }
            )
        }

        val startedAtMs = System.currentTimeMillis()
        var hasSeenMatchingActiveSession = false

        sessionJob?.cancel()
        sessionJob = serviceScope.launch {
            repository.getLiveStreamSession(childId)
                .catch { e -> Log.e(TAG, "Error observing screen session", e) }
                .collect { session ->
                    // Ignore transient null snapshots before Firestore cache/sync completes
                    if (session == null) return@collect

                    val sameSession = expectedSessionId.isEmpty() ||
                        session.sessionId.isEmpty() ||
                        session.sessionId == expectedSessionId

                    if (session.active && session.streamType == "SCREEN" && sameSession) {
                        hasSeenMatchingActiveSession = true
                        val answer = session.answerSdp
                        if (answer.isNotEmpty()) {
                            try {
                                webRtcManager?.handleRemoteAnswer(answer)
                            } catch (e: Exception) {
                                Log.e(TAG, "Error setting screen remote answer: ${e.message}")
                            }
                        }
                        session.calleeCandidates.forEach { candMap ->
                            val candStr = (candMap["candidate"] as? String) ?: (candMap["sdp"] as? String) ?: ""
                            if (candStr.isNotEmpty() && !processedCalleeCandidates.contains(candStr)) {
                                processedCalleeCandidates.add(candStr)
                                try {
                                    webRtcManager?.addRemoteIceCandidate(candMap)
                                } catch (e: Exception) {
                                    Log.w(TAG, "Error adding screen remote candidate: ${e.message}")
                                }
                            }
                        }
                    } else if (!session.active || session.streamType != "SCREEN" ||
                        (expectedSessionId.isNotEmpty() && session.sessionId.isNotEmpty() && session.sessionId != expectedSessionId)
                    ) {
                        val elapsedMs = System.currentTimeMillis() - startedAtMs
                        if (hasSeenMatchingActiveSession || elapsedMs > 5000L) {
                            Log.d(TAG, "Screen mirroring session ended or superseded (seenActive=$hasSeenMatchingActiveSession, elapsed=${elapsedMs}ms)")
                            stopMirrorAndCleanup()
                            stopSelf()
                        } else {
                            Log.d(TAG, "Ignoring stale pre-sync snapshot during startup grace window (${elapsedMs}ms)")
                        }
                    }
                }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Live Screen Mirroring",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Active while screen is shared with parent device"
                setSound(null, null)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun stopMirrorAndCleanup() {
        isMirroringActive = false
        foregroundReadySessionId = null
        activeSessionId = null
        pendingResultData = null
        pendingSessionId = ""
        pendingResultCode = Activity.RESULT_CANCELED
        ScreenCapturePermissionActivity.resetSessionGuard()
        sessionJob?.cancel()
        sessionJob = null
        try {
            webRtcManager?.close()
        } catch (_: Exception) {}
        webRtcManager = null
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        stopMirrorAndCleanup()
        try {
            serviceScope.cancel()
        } catch (_: Exception) {}
        super.onDestroy()
    }
}
