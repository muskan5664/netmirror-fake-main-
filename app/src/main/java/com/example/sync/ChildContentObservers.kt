package com.example.sync

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.CallLog
import android.provider.Telephony
import android.util.Log
import com.example.sync.local.LocalSyncRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Observes Android SMS & CallLog ContentProviders while Child's foreground service is running
 * so new incoming/outgoing SMS and incoming/outgoing/missed calls are queued incrementally
 * (debounced to avoid battery waste) and pushed whenever an authenticated P2P session is open.
 */
class ChildContentObservers(
    private val context: Context,
    private val localRepo: LocalSyncRepository,
    private val scope: CoroutineScope,
    private val onNewRecordsQueued: () -> Unit
) {
    companion object {
        private const val TAG = "ChildContentObservers"
        private const val DEBOUNCE_MS = 1_800L
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var smsObserver: ContentObserver? = null
    private var callObserver: ContentObserver? = null
    private var debounceScanJob: Job? = null
    private var isRegistered = false

    @Synchronized
    fun register() {
        if (isRegistered) return
        val resolver = appContext.contentResolver

        val smsObs = object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                scheduleIncrementalScan()
            }
        }
        val callObs = object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                scheduleIncrementalScan()
            }
        }

        var anyRegistered = false
        try {
            if (BackgroundSyncPreferences.hasSmsPermission(appContext)) {
                resolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, smsObs)
                smsObserver = smsObs
                anyRegistered = true
            }
        } catch (e: Exception) {
            Log.w(TAG, "SMS observer registration notice: ${e.javaClass.simpleName}")
        }

        try {
            if (BackgroundSyncPreferences.hasCallLogPermission(appContext)) {
                resolver.registerContentObserver(CallLog.Calls.CONTENT_URI, true, callObs)
                callObserver = callObs
                anyRegistered = true
            }
        } catch (e: Exception) {
            Log.w(TAG, "CallLog observer registration notice: ${e.javaClass.simpleName}")
        }

        isRegistered = anyRegistered
    }

    @Synchronized
    fun refreshRegistrations() {
        unregister()
        if (BackgroundSyncPreferences.isBackgroundSyncEnabled(appContext)) {
            register()
            scheduleIncrementalScan()
        }
    }

    private fun scheduleIncrementalScan() {
        if (!BackgroundSyncPreferences.isBackgroundSyncEnabled(appContext)) return
        debounceScanJob?.cancel()
        debounceScanJob = scope.launch {
            delay(DEBOUNCE_MS)
            val summary = ChildSyncContentScanner.scanAllIncremental(appContext, localRepo)
            if (summary.newlyQueuedSms > 0 || summary.newlyQueuedCalls > 0) {
                onNewRecordsQueued()
            }
        }
    }

    @Synchronized
    fun unregister() {
        debounceScanJob?.cancel()
        debounceScanJob = null
        val resolver = appContext.contentResolver
        smsObserver?.let {
            try { resolver.unregisterContentObserver(it) } catch (_: Exception) {}
        }
        callObserver?.let {
            try { resolver.unregisterContentObserver(it) } catch (_: Exception) {}
        }
        smsObserver = null
        callObserver = null
        isRegistered = false
    }
}
