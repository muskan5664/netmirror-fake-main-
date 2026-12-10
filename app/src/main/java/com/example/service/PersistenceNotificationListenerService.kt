package com.example.service

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.example.ParentalSafetyApplication
import com.example.data.model.NotificationLog
import com.example.data.repository.ParentalSafetyRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.Collections

/**
 * Captures child device notifications in local RAM with ZERO automatic background Firestore writes.
 * Notifications are synced to Firestore ONLY on-demand when the Parent explicitly taps Sync.
 */
class PersistenceNotificationListenerService : NotificationListenerService() {
    companion object {
        private const val TAG = "PersistenceListener"
        private const val MAX_BUFFER_SIZE = 25

        @Volatile
        var instance: PersistenceNotificationListenerService? = null

        private val recentBuffer: MutableList<NotificationLog> = Collections.synchronizedList(mutableListOf())
        @Volatile
        private var lastUploadedSignature: String = ""

        private fun isNoisyOrOngoing(sbn: StatusBarNotification): Boolean {
            val n = sbn.notification ?: return true
            val flags = n.flags
            if ((flags and Notification.FLAG_ONGOING_EVENT) != 0) return true
            if ((flags and Notification.FLAG_FOREGROUND_SERVICE) != 0) return true
            if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0) return true
            val extras = n.extras
            if (extras != null && extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0) > 0) return true
            val pkg = sbn.packageName ?: return true
            if (pkg == "android" || pkg == "com.android.systemui" || pkg == "com.android.providers.downloads") return true
            return false
        }

        private fun buildNotificationLog(sbn: StatusBarNotification): NotificationLog? {
            val pkg = sbn.packageName ?: return null
            if (isNoisyOrOngoing(sbn)) return null
            val extras = sbn.notification?.extras ?: return null
            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty().take(120)
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty().take(240)
            if (title.isEmpty() && text.isEmpty()) return null
            val timestamp = sbn.postTime.takeIf { it > 0 } ?: System.currentTimeMillis()
            val dedupKey = "${pkg}_${title.hashCode()}_${text.hashCode()}_${timestamp / 60000L}"
            return NotificationLog(
                id = "notif_$dedupKey",
                packageName = pkg,
                title = title,
                text = text,
                timestamp = timestamp
            )
        }

        /**
         * On-demand sync called ONLY when Parent explicitly triggers Sync.
         * Uploads latest 25 notifications in 1 single Firestore write (0 writes if unchanged).
         */
        fun syncActiveNotifications(childId: String, repository: ParentalSafetyRepository) {
            val listener = instance
            try {
                val combined = LinkedHashMap<String, NotificationLog>()
                synchronized(recentBuffer) {
                    recentBuffer.forEach { combined[it.id] = it }
                }
                val sbns = listener?.activeNotifications
                if (sbns != null && listener != null) {
                    for (sbn in sbns.take(25)) {
                        val pkg = sbn.packageName ?: continue
                        if (pkg == listener.packageName || pkg.startsWith("com.example")) continue
                        val log = buildNotificationLog(sbn) ?: continue
                        combined[log.id] = log
                    }
                }

                val latestList = combined.values
                    .sortedByDescending { it.timestamp }
                    .take(25)

                if (latestList.isEmpty()) return

                val signature = latestList.joinToString("|") { it.id }
                if (signature == lastUploadedSignature) return

                val scope = CoroutineScope(Dispatchers.IO)
                scope.launch {
                    try {
                        repository.uploadNotificationLogs(childId, latestList)
                        lastUploadedSignature = signature
                    } catch (e: Exception) {
                        Log.w(TAG, "Single-doc notification sync notice: ${e.message}")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error syncing active notifications: ${e.message}")
            }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        if (sbn == null) return
        try {
            val pkg = sbn.packageName ?: ""
            if (pkg == packageName || pkg.startsWith("com.example")) return

            val appContainer = (applicationContext as? ParentalSafetyApplication)?.container ?: return
            if (!appContainer.isChildModeSync()) return

            // Strictly cache in local RAM (ZERO automatic Firestore writes on every notification)
            val log = buildNotificationLog(sbn) ?: return
            synchronized(recentBuffer) {
                if (recentBuffer.none { it.id == log.id }) {
                    recentBuffer.add(0, log)
                    while (recentBuffer.size > MAX_BUFFER_SIZE) {
                        recentBuffer.removeAt(recentBuffer.lastIndex)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error in onNotificationPosted: ${e.message}")
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        super.onNotificationRemoved(sbn)
        if (sbn?.packageName == packageName) {
            val container = (applicationContext as? ParentalSafetyApplication)?.container
            if (container?.isChildModeSync() == true) {
                Log.d(TAG, "App notification was dismissed! Instantly restoring...")
                try {
                    LocationTrackingService.startService(applicationContext)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to restore LocationTrackingService: ${e.message}")
                }
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        Log.d(TAG, "Listener connected (zero-background-write RAM buffer mode)")
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instance == this) {
            instance = null
        }
    }
}
