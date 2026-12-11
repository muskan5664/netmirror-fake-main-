package com.example.service

import android.app.Notification
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.example.ParentalSafetyApplication
import com.example.data.model.NotificationLog
import com.example.data.repository.ParentalSafetyRepository
import com.example.sync.local.LocalSyncRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.Collections

/**
 * Captures child device notifications locally into the encrypted Room sync queue
 * and notifies the active WebRTC P2P session for direct live delivery to the Parent.
 *
 * Strictly Firestore-free: ZERO Firestore writes for notifications.
 */
class PersistenceNotificationListenerService : NotificationListenerService() {
    companion object {
        private const val TAG = "PersistenceListener"
        private const val MAX_BUFFER_SIZE = 50

        @Volatile
        var instance: PersistenceNotificationListenerService? = null

        @Volatile
        var onNewNotificationQueued: (() -> Unit)? = null

        private val recentBuffer: MutableList<NotificationLog> = Collections.synchronizedList(mutableListOf())
        private val listenerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun isNotificationListenerEnabled(context: Context): Boolean {
            if (instance != null) return true
            return try {
                val enabled = Settings.Secure.getString(
                    context.applicationContext.contentResolver,
                    "enabled_notification_listeners"
                ) ?: return false
                enabled.contains(context.applicationContext.packageName)
            } catch (_: Exception) {
                false
            }
        }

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
         * Collects currently active status-bar notifications + recent RAM buffer
         * into the Child's local encrypted Room queue for WebRTC P2P delivery.
         * Zero Firestore writes.
         */
        suspend fun collectActiveNotificationsToQueue(
            context: Context,
            localRepo: LocalSyncRepository
        ): Int {
            val listener = instance
            return try {
                val combined = LinkedHashMap<String, NotificationLog>()
                synchronized(recentBuffer) {
                    recentBuffer.forEach { combined[it.id] = it }
                }
                val sbns = listener?.activeNotifications
                if (sbns != null && listener != null) {
                    for (sbn in sbns.take(50)) {
                        val pkg = sbn.packageName ?: continue
                        if (pkg == listener.packageName || pkg.startsWith("com.example")) continue
                        val log = buildNotificationLog(sbn) ?: continue
                        combined[log.id] = log
                    }
                }
                val list = combined.values.sortedByDescending { it.timestamp }.take(50)
                if (list.isEmpty()) return 0
                localRepo.enqueueChildNotifications(list)
            } catch (e: Exception) {
                Log.w(TAG, "Error collecting active notifications locally: ${e.javaClass.simpleName}")
                0
            }
        }

        /**
         * Legacy entry point preserved for caller compatibility — now queues locally for
         * WebRTC P2P delivery with ZERO Firestore writes.
         */
        fun syncActiveNotifications(childId: String, repository: ParentalSafetyRepository) {
            val listener = instance ?: return
            val container = (listener.applicationContext as? ParentalSafetyApplication)?.container ?: return
            listenerScope.launch {
                val added = collectActiveNotificationsToQueue(listener.applicationContext, container.localSyncRepository)
                if (added > 0) {
                    onNewNotificationQueued?.invoke()
                }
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

            val log = buildNotificationLog(sbn) ?: return
            synchronized(recentBuffer) {
                if (recentBuffer.none { it.id == log.id }) {
                    recentBuffer.add(0, log)
                    while (recentBuffer.size > MAX_BUFFER_SIZE) {
                        recentBuffer.removeAt(recentBuffer.lastIndex)
                    }
                }
            }

            // Persist to local encrypted Room queue and notify live WebRTC P2P channel (zero Firestore)
            listenerScope.launch {
                try {
                    val inserted = appContainer.localSyncRepository.enqueueChildNotifications(listOf(log))
                    if (inserted > 0) {
                        onNewNotificationQueued?.invoke()
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed queuing notification locally: ${e.javaClass.simpleName}")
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
        Log.d(TAG, "Listener connected (local Room queue + direct WebRTC P2P mode, zero Firestore)")
        val appContainer = (applicationContext as? ParentalSafetyApplication)?.container
        if (appContainer != null && appContainer.isChildModeSync()) {
            listenerScope.launch {
                val added = collectActiveNotificationsToQueue(applicationContext, appContainer.localSyncRepository)
                if (added > 0) {
                    onNewNotificationQueued?.invoke()
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instance == this) {
            instance = null
        }
    }
}
