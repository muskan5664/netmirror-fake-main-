package com.example.sync.local

import android.content.Context
import com.example.data.model.CallLogEntry
import com.example.data.model.NotificationLog
import com.example.data.model.SmsLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

data class DecryptedSmsRecord(
    val recordId: String,
    val providerId: Long,
    val address: String,
    val body: String,
    val timestamp: Long,
    val smsType: String
)

data class DecryptedCallRecord(
    val recordId: String,
    val providerId: Long,
    val number: String,
    val contactName: String,
    val callType: String,
    val durationSec: Long,
    val timestamp: Long
)

/**
 * Repository abstracting encrypted Room persistence for both:
 *  - Child-side incremental pending sync queues (SMS & Call Log)
 *  - Parent-side local SMS & Call Log history and sync metadata
 *
 * Strictly device-local: ZERO Firestore or cloud storage reads/writes.
 */
class LocalSyncRepository(
    private val db: SyncLocalDatabase,
    private val crypto: LocalCryptoHelper
) {
    constructor(context: Context) : this(
        db = SyncLocalDatabase.getInstance(context),
        crypto = LocalCryptoHelper(context)
    )

    private val childDao get() = db.childSyncQueueDao()
    private val parentDao get() = db.parentHistoryDao()
    private val deviceStatusDao get() = db.parentDeviceStatusDao()

    // ==================== CHILD QUEUE API ====================

    suspend fun getMaxSmsProviderId(): Long = childDao.getMaxSmsProviderId()

    suspend fun getMaxCallProviderId(): Long = childDao.getMaxCallProviderId()

    suspend fun enqueueChildSms(records: List<DecryptedSmsRecord>): Int {
        if (records.isEmpty()) return 0
        val now = System.currentTimeMillis()
        val entities = records.map { r ->
            ChildPendingSmsEntity(
                recordId = r.recordId,
                providerId = r.providerId,
                addressEnc = crypto.encrypt(r.address),
                bodyEnc = crypto.encrypt(r.body),
                timestamp = r.timestamp,
                smsType = r.smsType,
                state = QueueRecordState.PENDING,
                batchId = null,
                retryCount = 0,
                updatedAt = now
            )
        }
        return childDao.insertSmsRecords(entities).count { it != -1L }
    }

    suspend fun enqueueChildCalls(records: List<DecryptedCallRecord>): Int {
        if (records.isEmpty()) return 0
        val now = System.currentTimeMillis()
        val entities = records.map { r ->
            ChildPendingCallEntity(
                recordId = r.recordId,
                providerId = r.providerId,
                numberEnc = crypto.encrypt(r.number),
                contactNameEnc = crypto.encrypt(r.contactName),
                callType = r.callType,
                durationSec = r.durationSec,
                timestamp = r.timestamp,
                state = QueueRecordState.PENDING,
                batchId = null,
                retryCount = 0,
                updatedAt = now
            )
        }
        return childDao.insertCallRecords(entities).count { it != -1L }
    }

    suspend fun checkoutNextSmsBatch(
        batchId: String,
        sinceTimestamp: Long = 0L,
        batchSize: Int = 25
    ): Pair<List<DecryptedSmsRecord>, Int> {
        val safeLimit = batchSize.coerceIn(1, 50)
        val pending = childDao.getPendingSmsBatch(sinceTimestamp = sinceTimestamp, limit = safeLimit)
        if (pending.isNotEmpty()) {
            childDao.markSmsInFlight(pending.map { it.recordId }, batchId, System.currentTimeMillis())
        }
        val remaining = childDao.countReadyPendingSms()
        val decrypted = pending.map { e ->
            DecryptedSmsRecord(
                recordId = e.recordId,
                providerId = e.providerId,
                address = crypto.decrypt(e.addressEnc),
                body = crypto.decrypt(e.bodyEnc),
                timestamp = e.timestamp,
                smsType = e.smsType
            )
        }
        return decrypted to remaining
    }

    suspend fun checkoutNextCallBatch(
        batchId: String,
        sinceTimestamp: Long = 0L,
        batchSize: Int = 25
    ): Pair<List<DecryptedCallRecord>, Int> {
        val safeLimit = batchSize.coerceIn(1, 50)
        val pending = childDao.getPendingCallBatch(sinceTimestamp = sinceTimestamp, limit = safeLimit)
        if (pending.isNotEmpty()) {
            childDao.markCallsInFlight(pending.map { it.recordId }, batchId, System.currentTimeMillis())
        }
        val remaining = childDao.countReadyPendingCalls()
        val decrypted = pending.map { e ->
            DecryptedCallRecord(
                recordId = e.recordId,
                providerId = e.providerId,
                number = crypto.decrypt(e.numberEnc),
                contactName = crypto.decrypt(e.contactNameEnc),
                callType = e.callType,
                durationSec = e.durationSec,
                timestamp = e.timestamp
            )
        }
        return decrypted to remaining
    }

    suspend fun acknowledgeSmsRecords(recordIds: List<String>): Int {
        if (recordIds.isEmpty()) return 0
        return childDao.markSmsSynced(recordIds, System.currentTimeMillis())
    }

    suspend fun acknowledgeCallRecords(recordIds: List<String>): Int {
        if (recordIds.isEmpty()) return 0
        return childDao.markCallsSynced(recordIds, System.currentTimeMillis())
    }

    suspend fun requeueSmsBatch(batchId: String): Int =
        childDao.requeueSmsBatch(batchId, System.currentTimeMillis())

    suspend fun requeueCallBatch(batchId: String): Int =
        childDao.requeueCallBatch(batchId, System.currentTimeMillis())

    suspend fun recoverInFlightQueuesAfterDisconnect(): Pair<Int, Int> {
        val now = System.currentTimeMillis()
        val smsRequeued = childDao.requeueAllInFlightSms(now)
        val callsRequeued = childDao.requeueAllInFlightCalls(now)
        childDao.requeueAllInFlightNotifications(now)
        return smsRequeued to callsRequeued
    }

    // ==================== CHILD NOTIFICATION QUEUE API ====================

    suspend fun enqueueChildNotifications(records: List<NotificationLog>): Int {
        if (records.isEmpty()) return 0
        val now = System.currentTimeMillis()
        val entities = records.mapNotNull { r ->
            if (r.id.isBlank()) return@mapNotNull null
            ChildPendingNotificationEntity(
                recordId = r.id,
                packageName = r.packageName,
                titleEnc = crypto.encrypt(r.title.take(120)),
                textEnc = crypto.encrypt(r.text.take(240)),
                timestamp = r.timestamp,
                state = QueueRecordState.PENDING,
                batchId = null,
                retryCount = 0,
                updatedAt = now
            )
        }
        if (entities.isEmpty()) return 0
        val inserted = childDao.insertNotifications(entities).count { it != -1L }
        // Keep synced queue tidy (prune entries synced over 7 days ago)
        childDao.pruneOldSyncedNotifications(now - 7L * 24L * 3_600_000L)
        return inserted
    }

    suspend fun checkoutNextNotificationBatch(
        batchId: String,
        sinceTimestamp: Long = 0L,
        batchSize: Int = 25
    ): Pair<List<NotificationLog>, Int> {
        val safeLimit = batchSize.coerceIn(1, 50)
        val pending = childDao.getPendingNotificationBatch(sinceTimestamp = sinceTimestamp, limit = safeLimit)
        if (pending.isNotEmpty()) {
            childDao.markNotificationsInFlight(pending.map { it.recordId }, batchId, System.currentTimeMillis())
        }
        val remaining = childDao.countReadyPendingNotifications()
        val decrypted = pending.map { e ->
            NotificationLog(
                id = e.recordId,
                packageName = e.packageName,
                title = crypto.decrypt(e.titleEnc),
                text = crypto.decrypt(e.textEnc),
                timestamp = e.timestamp
            )
        }
        return decrypted to remaining
    }

    suspend fun acknowledgeNotificationRecords(recordIds: List<String>): Int {
        if (recordIds.isEmpty()) return 0
        return childDao.markNotificationsSynced(recordIds, System.currentTimeMillis())
    }

    suspend fun requeueNotificationBatch(batchId: String): Int =
        childDao.requeueNotificationBatch(batchId, System.currentTimeMillis())

    suspend fun countPendingNotifications(): Int = childDao.countPendingNotifications()

    suspend fun getChildPendingCounts(): Pair<Int, Int> =
        childDao.countPendingSms() to childDao.countPendingCalls()

    fun observeChildPendingSmsCount(): Flow<Int> = childDao.observePendingSmsCount()

    fun observeChildPendingCallCount(): Flow<Int> = childDao.observePendingCallCount()

    // ==================== PARENT HISTORY API ====================

    suspend fun saveParentSmsBatch(childId: String, records: List<DecryptedSmsRecord>) {
        if (childId.isBlank() || records.isEmpty()) return
        val now = System.currentTimeMillis()
        val entities = records.map { r ->
            ParentSmsEntity(
                childId = childId,
                recordId = r.recordId,
                addressEnc = crypto.encrypt(r.address),
                bodyEnc = crypto.encrypt(r.body),
                timestamp = r.timestamp,
                smsType = r.smsType,
                receivedAt = now
            )
        }
        parentDao.upsertSmsBatch(entities)
    }

    suspend fun saveParentCallBatch(childId: String, records: List<DecryptedCallRecord>) {
        if (childId.isBlank() || records.isEmpty()) return
        val now = System.currentTimeMillis()
        val entities = records.map { r ->
            ParentCallEntity(
                childId = childId,
                recordId = r.recordId,
                numberEnc = crypto.encrypt(r.number),
                contactNameEnc = crypto.encrypt(r.contactName),
                callType = r.callType,
                durationSec = r.durationSec,
                timestamp = r.timestamp,
                receivedAt = now
            )
        }
        parentDao.upsertCallBatch(entities)
    }

    fun observeParentSms(childId: String): Flow<List<SmsLog>> =
        parentDao.observeAllSmsForChild(childId).map { list ->
            list.map { e ->
                SmsLog(
                    id = e.recordId,
                    sender = crypto.decrypt(e.addressEnc),
                    body = crypto.decrypt(e.bodyEnc),
                    timestamp = e.timestamp,
                    type = e.smsType
                )
            }
        }.flowOn(Dispatchers.IO)

    fun observeParentCalls(childId: String): Flow<List<CallLogEntry>> =
        parentDao.observeAllCallsForChild(childId).map { list ->
            list.map { e ->
                CallLogEntry(
                    id = e.recordId,
                    number = crypto.decrypt(e.numberEnc),
                    name = crypto.decrypt(e.contactNameEnc),
                    type = e.callType,
                    duration = e.durationSec,
                    timestamp = e.timestamp
                )
            }
        }.flowOn(Dispatchers.IO)

    suspend fun getParentSmsPage(childId: String, limit: Int, offset: Int): List<SmsLog> =
        parentDao.getSmsPage(childId, limit, offset).map { e ->
            SmsLog(
                id = e.recordId,
                sender = crypto.decrypt(e.addressEnc),
                body = crypto.decrypt(e.bodyEnc),
                timestamp = e.timestamp,
                type = e.smsType
            )
        }

    suspend fun getParentCallsPage(childId: String, limit: Int, offset: Int): List<CallLogEntry> =
        parentDao.getCallsPage(childId, limit, offset).map { e ->
            CallLogEntry(
                id = e.recordId,
                number = crypto.decrypt(e.numberEnc),
                name = crypto.decrypt(e.contactNameEnc),
                type = e.callType,
                duration = e.durationSec,
                timestamp = e.timestamp
            )
        }

    fun observeParentSmsCount(childId: String): Flow<Int> = parentDao.observeSmsCount(childId)

    fun observeParentCallsCount(childId: String): Flow<Int> = parentDao.observeCallsCount(childId)

    suspend fun getLatestParentSmsTimestamp(childId: String): Long = parentDao.getLatestSmsTimestamp(childId)

    suspend fun getLatestParentCallTimestamp(childId: String): Long = parentDao.getLatestCallTimestamp(childId)

    fun observeSyncMetadata(childId: String): Flow<SyncMetadataEntity?> = parentDao.observeMetadata(childId)

    suspend fun getSyncMetadata(childId: String): SyncMetadataEntity? = parentDao.getMetadata(childId)

    suspend fun updateSyncMetadata(
        childId: String,
        transform: (SyncMetadataEntity) -> SyncMetadataEntity
    ) {
        if (childId.isBlank()) return
        val existing = parentDao.getMetadata(childId) ?: SyncMetadataEntity(childId = childId)
        parentDao.upsertMetadata(transform(existing).copy(updatedAt = System.currentTimeMillis()))
    }

    // ==================== PARENT DEVICE STATUS (BATTERY & LAST SEEN) ====================

    fun observeParentDeviceStatus(childId: String): Flow<ParentDeviceStatusEntity?> =
        deviceStatusDao.observeStatus(childId)

    fun observeAllParentDeviceStatuses(): Flow<Map<String, ParentDeviceStatusEntity>> =
        deviceStatusDao.observeAllStatuses()
            .map { list -> list.associateBy { it.childId } }
            .flowOn(Dispatchers.IO)

    suspend fun getParentDeviceStatus(childId: String): ParentDeviceStatusEntity? =
        deviceStatusDao.getStatus(childId)

    suspend fun saveParentDeviceStatus(
        childId: String,
        batteryLevel: Int,
        isCharging: Boolean,
        chargingState: String,
        plugType: String,
        seenAt: Long = System.currentTimeMillis()
    ) {
        if (childId.isBlank()) return
        val existing = deviceStatusDao.getStatus(childId)
        val clampedBattery = if (batteryLevel in 0..100) batteryLevel else (existing?.batteryLevel ?: -1)
        val effectiveSeen = maxOf(seenAt, existing?.lastSeenAt ?: 0L)
        val now = System.currentTimeMillis()
        deviceStatusDao.upsertStatus(
            ParentDeviceStatusEntity(
                childId = childId,
                batteryLevel = clampedBattery,
                isCharging = isCharging,
                chargingState = chargingState.ifBlank { existing?.chargingState ?: "UNKNOWN" },
                plugType = plugType.ifBlank { existing?.plugType ?: "NONE" },
                lastSeenAt = effectiveSeen,
                batteryUpdatedAt = now,
                updatedAt = now
            )
        )
    }

    suspend fun updateParentLastSeen(childId: String, seenAt: Long = System.currentTimeMillis()) {
        if (childId.isBlank() || seenAt <= 0L) return
        val existing = deviceStatusDao.getStatus(childId)
        val effectiveSeen = maxOf(seenAt, existing?.lastSeenAt ?: 0L)
        val now = System.currentTimeMillis()
        deviceStatusDao.upsertStatus(
            (existing ?: ParentDeviceStatusEntity(childId = childId)).copy(
                lastSeenAt = effectiveSeen,
                updatedAt = now
            )
        )
    }

    suspend fun deleteParentDeviceStatus(childId: String) {
        if (childId.isBlank()) return
        deviceStatusDao.deleteStatus(childId)
    }

    // ==================== PARENT NOTIFICATION HISTORY (ZERO FIRESTORE) ====================

    suspend fun saveParentNotificationBatch(childId: String, records: List<NotificationLog>) {
        if (childId.isBlank() || records.isEmpty()) return
        val now = System.currentTimeMillis()
        val entities = records.mapNotNull { r ->
            if (r.id.isBlank()) return@mapNotNull null
            ParentNotificationEntity(
                childId = childId,
                recordId = r.id,
                packageName = r.packageName,
                titleEnc = crypto.encrypt(r.title.take(120)),
                textEnc = crypto.encrypt(r.text.take(240)),
                timestamp = r.timestamp,
                receivedAt = now
            )
        }
        if (entities.isEmpty()) return
        parentDao.upsertNotificationBatch(entities)
    }

    fun observeParentNotifications(childId: String): Flow<List<NotificationLog>> =
        parentDao.observeAllNotificationsForChild(childId).map { list ->
            list.map { e ->
                NotificationLog(
                    id = e.recordId,
                    packageName = e.packageName,
                    title = crypto.decrypt(e.titleEnc),
                    text = crypto.decrypt(e.textEnc),
                    timestamp = e.timestamp
                )
            }
        }.flowOn(Dispatchers.IO)

    fun observeRecentParentNotifications(childId: String, limit: Int = 3): Flow<List<NotificationLog>> =
        parentDao.observeRecentNotificationsForChild(childId, limit).map { list ->
            list.map { e ->
                NotificationLog(
                    id = e.recordId,
                    packageName = e.packageName,
                    title = crypto.decrypt(e.titleEnc),
                    text = crypto.decrypt(e.textEnc),
                    timestamp = e.timestamp
                )
            }
        }.flowOn(Dispatchers.IO)

    fun observeParentNotificationCount(childId: String): Flow<Int> =
        parentDao.observeNotificationCount(childId).flowOn(Dispatchers.IO)

    suspend fun deleteParentNotifications(childId: String) {
        if (childId.isBlank()) return
        parentDao.deleteNotificationsForChild(childId)
    }

    // ==================== PARENT APP USAGE LOCAL CACHE (ZERO FIRESTORE) ====================

    suspend fun saveParentAppUsageCache(childId: String, payloadJson: String) {
        if (childId.isBlank() || payloadJson.isBlank()) return
        parentDao.upsertAppUsageCache(
            ParentAppUsageCacheEntity(
                childId = childId,
                payloadJson = payloadJson,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun getParentAppUsageCache(childId: String): Pair<String, Long>? {
        if (childId.isBlank()) return null
        val row = parentDao.getAppUsageCache(childId) ?: return null
        if (row.payloadJson.isBlank()) return null
        return row.payloadJson to row.updatedAt
    }

    suspend fun deleteParentAppUsageCache(childId: String) {
        if (childId.isBlank()) return
        parentDao.deleteAppUsageCache(childId)
    }
}



