package com.example.sync.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

object QueueRecordState {
    const val PENDING = "PENDING"
    const val IN_FLIGHT = "IN_FLIGHT"
    const val SYNCED = "SYNCED"
}

object SyncStatusState {
    const val IDLE = "IDLE"
    const val SYNCING = "SYNCING"
    const val COMPLETED = "COMPLETED"
    const val FAILED = "FAILED"
    const val PAUSED = "PAUSED"
    const val PERMISSION_DENIED = "PERMISSION_DENIED"
}

/**
 * Child-side local queue for incremental SMS synchronization over WebRTC DataChannel.
 * Sensitive address and message body fields are stored AES-256-GCM encrypted at rest.
 */
@Entity(
    tableName = "child_sms_queue",
    indices = [
        Index(value = ["state", "timestamp"]),
        Index(value = ["providerId"]),
        Index(value = ["batchId"])
    ]
)
data class ChildPendingSmsEntity(
    @PrimaryKey
    val recordId: String,
    val providerId: Long,
    val addressEnc: String,
    val bodyEnc: String,
    val timestamp: Long,
    val smsType: String,
    val state: String = QueueRecordState.PENDING,
    val batchId: String? = null,
    val retryCount: Int = 0,
    val updatedAt: Long = System.currentTimeMillis()
)

/**
 * Child-side local queue for incremental Call Log synchronization over WebRTC DataChannel.
 * Sensitive phone number and contact name fields are stored AES-256-GCM encrypted at rest.
 */
@Entity(
    tableName = "child_call_queue",
    indices = [
        Index(value = ["state", "timestamp"]),
        Index(value = ["providerId"]),
        Index(value = ["batchId"])
    ]
)
data class ChildPendingCallEntity(
    @PrimaryKey
    val recordId: String,
    val providerId: Long,
    val numberEnc: String,
    val contactNameEnc: String,
    val callType: String,
    val durationSec: Long,
    val timestamp: Long,
    val state: String = QueueRecordState.PENDING,
    val batchId: String? = null,
    val retryCount: Int = 0,
    val updatedAt: Long = System.currentTimeMillis()
)

/**
 * Parent-side local Room table for SMS records received directly over WebRTC P2P DataChannel.
 * Composite primary key (childId, recordId) strictly prevents duplicate records after reconnects.
 */
@Entity(
    tableName = "parent_sms_history",
    primaryKeys = ["childId", "recordId"],
    indices = [
        Index(value = ["childId", "timestamp"]),
        Index(value = ["childId", "smsType"])
    ]
)
data class ParentSmsEntity(
    val childId: String,
    val recordId: String,
    val addressEnc: String,
    val bodyEnc: String,
    val timestamp: Long,
    val smsType: String,
    val receivedAt: Long = System.currentTimeMillis()
)

/**
 * Parent-side local Room table for Call Log records received directly over WebRTC P2P DataChannel.
 * Composite primary key (childId, recordId) strictly prevents duplicate records after reconnects.
 */
@Entity(
    tableName = "parent_call_history",
    primaryKeys = ["childId", "recordId"],
    indices = [
        Index(value = ["childId", "timestamp"]),
        Index(value = ["childId", "callType"])
    ]
)
data class ParentCallEntity(
    val childId: String,
    val recordId: String,
    val numberEnc: String,
    val contactNameEnc: String,
    val callType: String,
    val durationSec: Long,
    val timestamp: Long,
    val receivedAt: Long = System.currentTimeMillis()
)

/**
 * Parent-side local metadata tracking last sync timestamps, pending counts, and last error state per Child.
 */
@Entity(tableName = "parent_sync_metadata")
data class SyncMetadataEntity(
    @PrimaryKey
    val childId: String,
    val lastSmsSyncAt: Long = 0L,
    val lastCallSyncAt: Long = 0L,
    val lastSmsRecordTimestamp: Long = 0L,
    val lastCallRecordTimestamp: Long = 0L,
    val pendingSmsCount: Int = 0,
    val pendingCallCount: Int = 0,
    val childSyncEnabled: Boolean = true,
    val smsPermissionGranted: Boolean = true,
    val callLogPermissionGranted: Boolean = true,
    val lastSyncState: String = SyncStatusState.IDLE,
    val lastErrorMessage: String? = null,
    val updatedAt: Long = System.currentTimeMillis()
)

/**
 * Parent-side local Room table storing the latest authenticated WebRTC P2P battery status
 * and last-seen heartbeat timestamp for each Child device.
 *
 * Strictly device-local: NEVER written to Firestore or cloud storage.
 * batteryLevel = -1 indicates no battery reading has been received yet (never faked as 100%).
 */
@Entity(tableName = "parent_device_status")
data class ParentDeviceStatusEntity(
    @PrimaryKey
    val childId: String,
    val batteryLevel: Int = -1,
    val isCharging: Boolean = false,
    val chargingState: String = "UNKNOWN",
    val plugType: String = "NONE",
    val lastSeenAt: Long = 0L,
    val batteryUpdatedAt: Long = 0L,
    val updatedAt: Long = System.currentTimeMillis()
)

/**
 * Child-side local encrypted queue for captured notifications awaiting WebRTC P2P sync.
 * Title and text are AES-256-GCM encrypted at rest. Zero Firestore writes.
 */
@Entity(
    tableName = "child_notification_queue",
    indices = [
        Index(value = ["state", "timestamp"]),
        Index(value = ["batchId"])
    ]
)
data class ChildPendingNotificationEntity(
    @PrimaryKey
    val recordId: String,
    val packageName: String,
    val titleEnc: String,
    val textEnc: String,
    val timestamp: Long,
    val state: String = QueueRecordState.PENDING,
    val batchId: String? = null,
    val retryCount: Int = 0,
    val updatedAt: Long = System.currentTimeMillis()
)

/**
 * Parent-side local encrypted Room table storing Child notifications received over WebRTC P2P.
 * Composite primary key (childId, recordId) prevents duplicates after reconnects.
 */
@Entity(
    tableName = "parent_notification_history",
    primaryKeys = ["childId", "recordId"],
    indices = [
        Index(value = ["childId", "timestamp"])
    ]
)
data class ParentNotificationEntity(
    val childId: String,
    val recordId: String,
    val packageName: String,
    val titleEnc: String,
    val textEnc: String,
    val timestamp: Long,
    val receivedAt: Long = System.currentTimeMillis()
)

/**
 * Parent-side local Room cache for the last received WebRTC P2P App Usage & Screen Time snapshot.
 * Keeps screen time and installed-app list visible across app restarts and offline periods.
 * Strictly device-local: zero Firestore storage.
 */
@Entity(tableName = "parent_app_usage_cache")
data class ParentAppUsageCacheEntity(
    @PrimaryKey
    val childId: String,
    val payloadJson: String,
    val updatedAt: Long = System.currentTimeMillis()
)



