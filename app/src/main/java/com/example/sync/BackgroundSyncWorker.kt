package com.example.sync

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.ParentalSafetyApplication
import com.example.p2p.P2pConnectionState
import com.example.p2p.P2pInitialMode
import com.example.p2p.ParentP2pFileClient
import com.example.service.LocationTrackingService
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

/**
 * Child-side WorkManager worker:
 *  - Recovers any unacknowledged IN_FLIGHT records back to PENDING after process death or reboot.
 *  - Performs an incremental ContentProvider scan into the local encrypted Room queue
 *    strictly when the Child user has Background Sync enabled and permissions granted.
 *  - Respects Android background restrictions and battery budgets (never spins continuously).
 */
class ChildSyncQueueWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as? ParentalSafetyApplication)?.container ?: return Result.success()
        if (!container.isChildModeSync()) return Result.success()

        return try {
            val localRepo = container.localSyncRepository
            localRepo.recoverInFlightQueuesAfterDisconnect()

            if (BackgroundSyncPreferences.isBackgroundSyncEnabled(applicationContext)) {
                ChildSyncContentScanner.scanAllIncremental(applicationContext, localRepo)
            }

            // Gently restore foreground service if allowed and not running
            if (!LocationTrackingService.isServiceRunning) {
                try {
                    LocationTrackingService.startService(applicationContext)
                } catch (_: Exception) {
                    // Android 12+ may restrict background FGS start until next allowed trigger; respect OS policy
                }
            }
            Result.success()
        } catch (e: Exception) {
            Log.w(TAG, "ChildSyncQueueWorker retry notice: ${e.javaClass.simpleName}")
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "ChildSyncQueueWorker"
        private const val PERIODIC_WORK_NAME = "ChildSmsCallQueuePeriodicSync"
        private const val IMMEDIATE_WORK_NAME = "ChildSmsCallQueueImmediateScan"

        fun schedulePeriodic(context: Context) {
            try {
                val request = PeriodicWorkRequestBuilder<ChildSyncQueueWorker>(15, TimeUnit.MINUTES)
                    .setConstraints(
                        Constraints.Builder()
                            .setRequiresBatteryNotLow(false)
                            .build()
                    )
                    .build()
                WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                    PERIODIC_WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    request
                )
            } catch (e: Exception) {
                Log.w(TAG, "Failed scheduling periodic child sync work: ${e.javaClass.simpleName}")
            }
        }

        fun enqueueImmediateScan(context: Context) {
            try {
                val request = OneTimeWorkRequestBuilder<ChildSyncQueueWorker>().build()
                WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                    IMMEDIATE_WORK_NAME,
                    ExistingWorkPolicy.REPLACE,
                    request
                )
            } catch (e: Exception) {
                Log.w(TAG, "Failed enqueuing immediate child scan work: ${e.javaClass.simpleName}")
            }
        }

        fun cancelAll(context: Context) {
            try {
                val wm = WorkManager.getInstance(context.applicationContext)
                wm.cancelUniqueWork(PERIODIC_WORK_NAME)
                wm.cancelUniqueWork(IMMEDIATE_WORK_NAME)
            } catch (e: Exception) {
                Log.w(TAG, "Failed cancelling child sync work: ${e.javaClass.simpleName}")
            }
        }
    }
}

/**
 * Parent-side WorkManager worker:
 *  - Periodically connects over the existing WebRTC P2P DataChannel to paired children when
 *    network is available, drains any pending SMS & Call Log batches into Parent's local Room DB,
 *    and cleanly closes the session.
 *  - Respects Android WorkManager battery/Doze limits; never promises continuous real-time sync
 *    when either device is offline or restricted by the OS.
 */
class ParentBackgroundSyncWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as? ParentalSafetyApplication)?.container ?: return Result.success()
        if (container.isChildModeSync()) return Result.success()

        val parentId = container.getOrCreateParentId()
        if (parentId.isBlank()) return Result.success()

        return try {
            val children = withTimeoutOrNull(8_000L) {
                container.repository.getChildren(parentId).firstOrNull()
            }.orEmpty()

            if (children.isEmpty()) return Result.success()

            for (child in children) {
                if (child.id.isBlank()) continue
                syncSingleChildBounded(container, parentId, child.id)
            }
            Result.success()
        } catch (e: Exception) {
            Log.w(TAG, "ParentBackgroundSyncWorker notice: ${e.javaClass.simpleName}")
            Result.retry()
        }
    }

    private suspend fun syncSingleChildBounded(
        container: com.example.di.AppContainer,
        parentId: String,
        childId: String
    ) {
        val existingShared = container.p2pSessionHub.getExistingClient(childId)
        val isTemporary = existingShared == null
        val client = existingShared ?: ParentP2pFileClient(
            context = applicationContext,
            childId = childId,
            parentId = parentId,
            repository = container.repository,
            localSyncRepository = container.localSyncRepository,
            initialMode = P2pInitialMode.SMS_AND_CALL_SYNC
        )
        try {
            if (isTemporary) {
                client.connect(isManualRetry = false)
            } else {
                client.ensureConnected()
            }
            var syncTriggered = isTemporary
            val deadline = System.currentTimeMillis() + 35_000L
            while (System.currentTimeMillis() < deadline) {
                delay(500L)
                val conn = client.connectionState.value
                if (conn == P2pConnectionState.CHILD_OFFLINE || conn == P2pConnectionState.CONNECTION_FAILED) {
                    break
                }
                if (conn == P2pConnectionState.CONNECTED_DIRECT) {
                    if (!syncTriggered) {
                        syncTriggered = true
                        client.requestSmsAndCallSync()
                        client.requestNotificationsSync()
                    } else if (client.isSmsCallSyncFinished()) {
                        break
                    }
                }
            }
        } finally {
            if (isTemporary) {
                client.close()
            }
        }
    }

    companion object {
        private const val TAG = "ParentBgSyncWorker"
        private const val PERIODIC_WORK_NAME = "ParentSmsCallPeriodicP2pSync"

        fun schedulePeriodic(context: Context) {
            try {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .setRequiresBatteryNotLow(true)
                    .build()
                val request = PeriodicWorkRequestBuilder<ParentBackgroundSyncWorker>(15, TimeUnit.MINUTES)
                    .setConstraints(constraints)
                    .build()
                WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                    PERIODIC_WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    request
                )
            } catch (e: Exception) {
                Log.w(TAG, "Failed scheduling periodic parent P2P sync: ${e.javaClass.simpleName}")
            }
        }
    }
}
