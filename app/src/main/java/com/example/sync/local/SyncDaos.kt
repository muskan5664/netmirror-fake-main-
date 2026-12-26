package com.example.sync.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ChildSyncQueueDao {

    // -------- SMS QUEUE --------

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSmsRecords(records: List<ChildPendingSmsEntity>): List<Long>

    @Query("SELECT COALESCE(MAX(providerId), 0) FROM child_sms_queue")
    suspend fun getMaxSmsProviderId(): Long

    @Query(
        """
        SELECT * FROM child_sms_queue
        WHERE state = 'PENDING' AND (:sinceTimestamp <= 0 OR timestamp >= :sinceTimestamp)
        ORDER BY timestamp ASC, providerId ASC
        LIMIT :limit
        """
    )
    suspend fun getPendingSmsBatch(sinceTimestamp: Long = 0L, limit: Int = 25): List<ChildPendingSmsEntity>

    @Query("SELECT COUNT(*) FROM child_sms_queue WHERE state != 'SYNCED'")
    suspend fun countPendingSms(): Int

    @Query("SELECT COUNT(*) FROM child_sms_queue WHERE state = 'PENDING'")
    suspend fun countReadyPendingSms(): Int

    @Query("SELECT COUNT(*) FROM child_sms_queue WHERE state != 'SYNCED'")
    fun observePendingSmsCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM child_sms_queue WHERE state = 'SYNCED'")
    suspend fun countSyncedSms(): Int

    @Query("UPDATE child_sms_queue SET state = 'IN_FLIGHT', batchId = :batchId, retryCount = retryCount + 1, updatedAt = :now WHERE recordId IN (:recordIds)")
    suspend fun markSmsInFlight(recordIds: List<String>, batchId: String, now: Long)

    @Query("UPDATE child_sms_queue SET state = 'SYNCED', batchId = NULL, updatedAt = :now WHERE recordId IN (:recordIds)")
    suspend fun markSmsSynced(recordIds: List<String>, now: Long): Int

    @Query("UPDATE child_sms_queue SET state = 'PENDING', batchId = NULL, updatedAt = :now WHERE batchId = :batchId AND state = 'IN_FLIGHT'")
    suspend fun requeueSmsBatch(batchId: String, now: Long): Int

    @Query("UPDATE child_sms_queue SET state = 'PENDING', batchId = NULL, updatedAt = :now WHERE state = 'IN_FLIGHT'")
    suspend fun requeueAllInFlightSms(now: Long): Int

    // -------- CALL LOG QUEUE --------

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCallRecords(records: List<ChildPendingCallEntity>): List<Long>

    @Query("SELECT COALESCE(MAX(providerId), 0) FROM child_call_queue")
    suspend fun getMaxCallProviderId(): Long

    @Query(
        """
        SELECT * FROM child_call_queue
        WHERE state = 'PENDING' AND (:sinceTimestamp <= 0 OR timestamp >= :sinceTimestamp)
        ORDER BY timestamp ASC, providerId ASC
        LIMIT :limit
        """
    )
    suspend fun getPendingCallBatch(sinceTimestamp: Long = 0L, limit: Int = 25): List<ChildPendingCallEntity>

    @Query("SELECT COUNT(*) FROM child_call_queue WHERE state != 'SYNCED'")
    suspend fun countPendingCalls(): Int

    @Query("SELECT COUNT(*) FROM child_call_queue WHERE state = 'PENDING'")
    suspend fun countReadyPendingCalls(): Int

    @Query("SELECT COUNT(*) FROM child_call_queue WHERE state != 'SYNCED'")
    fun observePendingCallCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM child_call_queue WHERE state = 'SYNCED'")
    suspend fun countSyncedCalls(): Int

    @Query("UPDATE child_call_queue SET state = 'IN_FLIGHT', batchId = :batchId, retryCount = retryCount + 1, updatedAt = :now WHERE recordId IN (:recordIds)")
    suspend fun markCallsInFlight(recordIds: List<String>, batchId: String, now: Long)

    @Query("UPDATE child_call_queue SET state = 'SYNCED', batchId = NULL, updatedAt = :now WHERE recordId IN (:recordIds)")
    suspend fun markCallsSynced(recordIds: List<String>, now: Long): Int

    @Query("UPDATE child_call_queue SET state = 'PENDING', batchId = NULL, updatedAt = :now WHERE batchId = :batchId AND state = 'IN_FLIGHT'")
    suspend fun requeueCallBatch(batchId: String, now: Long): Int

    @Query("UPDATE child_call_queue SET state = 'PENDING', batchId = NULL, updatedAt = :now WHERE state = 'IN_FLIGHT'")
    suspend fun requeueAllInFlightCalls(now: Long): Int

    // -------- NOTIFICATION QUEUE --------

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertNotifications(records: List<ChildPendingNotificationEntity>): List<Long>

    @Query(
        """
        SELECT * FROM child_notification_queue
        WHERE state = 'PENDING' AND (:sinceTimestamp <= 0 OR timestamp >= :sinceTimestamp)
        ORDER BY timestamp DESC
        LIMIT :limit
        """
    )
    suspend fun getPendingNotificationBatch(sinceTimestamp: Long = 0L, limit: Int = 25): List<ChildPendingNotificationEntity>

    @Query("SELECT COUNT(*) FROM child_notification_queue WHERE state != 'SYNCED'")
    suspend fun countPendingNotifications(): Int

    @Query("SELECT COUNT(*) FROM child_notification_queue WHERE state = 'PENDING'")
    suspend fun countReadyPendingNotifications(): Int

    @Query("UPDATE child_notification_queue SET state = 'IN_FLIGHT', batchId = :batchId, retryCount = retryCount + 1, updatedAt = :now WHERE recordId IN (:recordIds)")
    suspend fun markNotificationsInFlight(recordIds: List<String>, batchId: String, now: Long)

    @Query("UPDATE child_notification_queue SET state = 'SYNCED', batchId = NULL, updatedAt = :now WHERE recordId IN (:recordIds)")
    suspend fun markNotificationsSynced(recordIds: List<String>, now: Long): Int

    @Query("UPDATE child_notification_queue SET state = 'PENDING', batchId = NULL, updatedAt = :now WHERE batchId = :batchId AND state = 'IN_FLIGHT'")
    suspend fun requeueNotificationBatch(batchId: String, now: Long): Int

    @Query("UPDATE child_notification_queue SET state = 'PENDING', batchId = NULL, updatedAt = :now WHERE state = 'IN_FLIGHT'")
    suspend fun requeueAllInFlightNotifications(now: Long): Int

    @Query("DELETE FROM child_notification_queue WHERE state = 'SYNCED' AND updatedAt < :cutoffMs")
    suspend fun pruneOldSyncedNotifications(cutoffMs: Long): Int
}

@Dao
interface ParentHistoryDao {

    // -------- SMS HISTORY --------

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSmsBatch(records: List<ParentSmsEntity>)

    @Query("SELECT * FROM parent_sms_history WHERE childId = :childId ORDER BY timestamp DESC LIMIT 500")
    fun observeAllSmsForChild(childId: String): Flow<List<ParentSmsEntity>>

    @Query("SELECT * FROM parent_sms_history WHERE childId = :childId ORDER BY timestamp DESC LIMIT :limit OFFSET :offset")
    suspend fun getSmsPage(childId: String, limit: Int, offset: Int): List<ParentSmsEntity>

    @Query("SELECT COUNT(*) FROM parent_sms_history WHERE childId = :childId")
    fun observeSmsCount(childId: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM parent_sms_history WHERE childId = :childId")
    suspend fun countSms(childId: String): Int

    @Query("SELECT COALESCE(MAX(timestamp), 0) FROM parent_sms_history WHERE childId = :childId")
    suspend fun getLatestSmsTimestamp(childId: String): Long

    // -------- CALL LOG HISTORY --------

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCallBatch(records: List<ParentCallEntity>)

    @Query("SELECT * FROM parent_call_history WHERE childId = :childId ORDER BY timestamp DESC LIMIT 500")
    fun observeAllCallsForChild(childId: String): Flow<List<ParentCallEntity>>

    @Query("SELECT * FROM parent_call_history WHERE childId = :childId ORDER BY timestamp DESC LIMIT :limit OFFSET :offset")
    suspend fun getCallsPage(childId: String, limit: Int, offset: Int): List<ParentCallEntity>

    @Query("SELECT COUNT(*) FROM parent_call_history WHERE childId = :childId")
    fun observeCallsCount(childId: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM parent_call_history WHERE childId = :childId")
    suspend fun countCalls(childId: String): Int

    @Query("SELECT COALESCE(MAX(timestamp), 0) FROM parent_call_history WHERE childId = :childId")
    suspend fun getLatestCallTimestamp(childId: String): Long

    // -------- METADATA --------

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMetadata(metadata: SyncMetadataEntity)

    @Query("SELECT * FROM parent_sync_metadata WHERE childId = :childId LIMIT 1")
    fun observeMetadata(childId: String): Flow<SyncMetadataEntity?>

    @Query("SELECT * FROM parent_sync_metadata WHERE childId = :childId LIMIT 1")
    suspend fun getMetadata(childId: String): SyncMetadataEntity?

    // -------- NOTIFICATION HISTORY --------

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertNotificationBatch(records: List<ParentNotificationEntity>)

    @Query("SELECT * FROM parent_notification_history WHERE childId = :childId ORDER BY timestamp DESC LIMIT 200")
    fun observeAllNotificationsForChild(childId: String): Flow<List<ParentNotificationEntity>>

    @Query("SELECT * FROM parent_notification_history WHERE childId = :childId ORDER BY timestamp DESC LIMIT :limit")
    fun observeRecentNotificationsForChild(childId: String, limit: Int = 3): Flow<List<ParentNotificationEntity>>

    @Query("SELECT COUNT(*) FROM parent_notification_history WHERE childId = :childId")
    fun observeNotificationCount(childId: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM parent_notification_history WHERE childId = :childId")
    suspend fun countNotifications(childId: String): Int

    @Query("DELETE FROM parent_notification_history WHERE childId = :childId")
    suspend fun deleteNotificationsForChild(childId: String)

    // -------- APP USAGE CACHE --------

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAppUsageCache(cache: ParentAppUsageCacheEntity)

    @Query("SELECT * FROM parent_app_usage_cache WHERE childId = :childId LIMIT 1")
    suspend fun getAppUsageCache(childId: String): ParentAppUsageCacheEntity?

    @Query("DELETE FROM parent_app_usage_cache WHERE childId = :childId")
    suspend fun deleteAppUsageCache(childId: String)
}

@Dao
interface ParentDeviceStatusDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStatus(status: ParentDeviceStatusEntity)

    @Query("SELECT * FROM parent_device_status WHERE childId = :childId LIMIT 1")
    fun observeStatus(childId: String): Flow<ParentDeviceStatusEntity?>

    @Query("SELECT * FROM parent_device_status")
    fun observeAllStatuses(): Flow<List<ParentDeviceStatusEntity>>

    @Query("SELECT * FROM parent_device_status WHERE childId = :childId LIMIT 1")
    suspend fun getStatus(childId: String): ParentDeviceStatusEntity?

    @Query("DELETE FROM parent_device_status WHERE childId = :childId")
    suspend fun deleteStatus(childId: String)
}

