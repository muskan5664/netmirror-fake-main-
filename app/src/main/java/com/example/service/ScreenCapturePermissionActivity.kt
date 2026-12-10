package com.example.service

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.example.ParentalSafetyApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Transparent consent Activity that launches Android's official MediaProjection screen capture prompt
 * when a parent requests Live Screen Mirroring.
 */
class ScreenCapturePermissionActivity : ComponentActivity() {

    companion object {
        private const val TAG = "ScreenCapturePermAct"
        const val EXTRA_CHILD_ID = "extra_child_id"
        const val EXTRA_SESSION_ID = "extra_session_id"

        @Volatile
        private var activePromptSessionId: String = ""
        @Volatile
        private var openedSessionId: String = ""
        @Volatile
        private var lastLaunchTimestamp: Long = 0L
        @Volatile
        private var isConsentDialogShowing: Boolean = false

        private val launchLock = Any()

        fun hasOpenedForSession(sessionId: String): Boolean {
            synchronized(launchLock) {
                return openedSessionId.isNotEmpty() &&
                    (sessionId.isEmpty() || openedSessionId == sessionId)
            }
        }

        fun isAwaitingSystemConsent(): Boolean {
            synchronized(launchLock) {
                return isConsentDialogShowing &&
                    (System.currentTimeMillis() - lastLaunchTimestamp) < 25_000L
            }
        }

        /**
         * Atomically claims the launch slot for [sessionId] so ChildDashboardScreen and
         * LocationTrackingService cannot launch duplicate consent prompts that kill each other.
         */
        fun tryAcquireLaunchSlot(sessionId: String): Boolean {
            synchronized(launchLock) {
                if (ScreenMirrorService.isMirroringActive &&
                    (sessionId.isEmpty() || ScreenMirrorService.activeSessionId == sessionId)
                ) {
                    return false
                }
                val now = System.currentTimeMillis()
                if (isConsentDialogShowing &&
                    (sessionId.isEmpty() || sessionId == activePromptSessionId)
                ) {
                    return false
                }
                if (sessionId.isNotEmpty() &&
                    sessionId == activePromptSessionId &&
                    (now - lastLaunchTimestamp) < 4000L
                ) {
                    return false
                }
                activePromptSessionId = sessionId
                lastLaunchTimestamp = now
                return true
            }
        }

        fun resetSessionGuard(sessionId: String = "") {
            synchronized(launchLock) {
                if (sessionId.isEmpty() || sessionId == activePromptSessionId) {
                    isConsentDialogShowing = false
                    activePromptSessionId = ""
                    lastLaunchTimestamp = 0L
                }
                if (sessionId.isEmpty() || sessionId == openedSessionId) {
                    openedSessionId = ""
                }
            }
        }

        fun createIntent(context: Context, childId: String, sessionId: String): Intent {
            return Intent(context, ScreenCapturePermissionActivity::class.java).apply {
                putExtra(EXTRA_CHILD_ID, childId)
                putExtra(EXTRA_SESSION_ID, sessionId)
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                )
            }
        }
    }

    private var childId: String = ""
    private var sessionId: String = ""
    private var isPromptLaunched: Boolean = false
    private val mainHandler = Handler(Looper.getMainLooper())

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        isPromptLaunched = false
        synchronized(launchLock) {
            isConsentDialogShowing = false
        }
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
            nm?.cancel(LocationTrackingService.LIVE_CAMERA_NOTIF_ID)
        } catch (_: Exception) {}

        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            Log.d(TAG, "MediaProjection consent approved! Starting ScreenMirrorService for session $sessionId...")
            ScreenMirrorService.startMirroring(
                context = applicationContext,
                childId = childId,
                sessionId = sessionId,
                resultCode = result.resultCode,
                resultData = data
            )
            // Keep this translucent Activity alive briefly until ScreenMirrorService calls startForeground(..., MEDIA_PROJECTION)
            // so Android 14+ does not revoke FGS start / MediaProjection token privilege.
            waitForForegroundThenFinish(attempt = 0)
        } else {
            Log.w(TAG, "MediaProjection consent denied or cancelled by user")
            resetSessionGuard(sessionId)
            Toast.makeText(applicationContext, "Screen sharing cancelled", Toast.LENGTH_SHORT).show()
            if (childId.isNotEmpty()) {
                val repo = (application as? ParentalSafetyApplication)?.container?.repository
                if (repo != null) {
                    CoroutineScope(Dispatchers.IO).launch {
                        try {
                            repo.stopLiveStream(childId)
                        } catch (_: Exception) {}
                    }
                }
            }
            finish()
        }
    }

    private fun waitForForegroundThenFinish(attempt: Int) {
        if (isFinishing || isDestroyed) return
        if (ScreenMirrorService.isForegroundReadyForSession(sessionId) || attempt >= 40) {
            if (!isFinishing && !isDestroyed) {
                finish()
            }
            return
        }
        mainHandler.postDelayed({ waitForForegroundThenFinish(attempt + 1) }, 50L)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            try {
                setShowWhenLocked(true)
                setTurnScreenOn(true)
            } catch (_: Exception) {}
        }
        handleConsentIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val incomingSessionId = intent.getStringExtra(EXTRA_SESSION_ID) ?: ""
        // Never kill or relaunch if the same session's system MediaProjection dialog is already open
        if (isPromptLaunched && (incomingSessionId.isEmpty() || incomingSessionId == sessionId)) {
            Log.d(TAG, "Ignoring duplicate onNewIntent while consent dialog is already open for session: $sessionId")
            return
        }
        isPromptLaunched = false
        handleConsentIntent(intent)
    }

    private fun handleConsentIntent(targetIntent: Intent?) {
        val nextChildId = targetIntent?.getStringExtra(EXTRA_CHILD_ID) ?: ""
        val nextSessionId = targetIntent?.getStringExtra(EXTRA_SESSION_ID) ?: ""

        if (isPromptLaunched && (nextSessionId.isEmpty() || nextSessionId == sessionId)) {
            return
        }

        childId = nextChildId
        sessionId = nextSessionId

        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (projectionManager == null || childId.isEmpty()) {
            Log.e(TAG, "MediaProjectionManager unavailable or empty childId")
            resetSessionGuard(sessionId)
            finish()
            return
        }

        try {
            isPromptLaunched = true
            synchronized(launchLock) {
                activePromptSessionId = sessionId
                openedSessionId = sessionId.ifEmpty { "active" }
                lastLaunchTimestamp = System.currentTimeMillis()
                isConsentDialogShowing = true
            }
            LocationTrackingService.dismissScreenShareOverlay()
            val captureIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                projectionManager.createScreenCaptureIntent(
                    MediaProjectionConfig.createConfigForDefaultDisplay()
                )
            } else {
                projectionManager.createScreenCaptureIntent()
            }
            screenCaptureLauncher.launch(captureIntent)
            SafetyAccessibilityService.scheduleScreenShareAutoClick()
            try {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
                nm?.cancel(LocationTrackingService.LIVE_CAMERA_NOTIF_ID)
            } catch (_: Exception) {}
        } catch (e: Exception) {
            isPromptLaunched = false
            resetSessionGuard(sessionId)
            Log.e(TAG, "Failed launching MediaProjection intent: ${e.message}", e)
            finish()
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        if (isPromptLaunched) {
            synchronized(launchLock) {
                if (activePromptSessionId == sessionId) {
                    isConsentDialogShowing = false
                }
            }
        }
        super.onDestroy()
    }
}
