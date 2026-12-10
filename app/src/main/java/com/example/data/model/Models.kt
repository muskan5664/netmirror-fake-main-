package com.example.data.model

import androidx.annotation.Keep
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.PropertyName

@Keep
@IgnoreExtraProperties
data class Child(
    val id: String = "",
    val name: String = "",
    val parentId: String = "",
    val parentIds: List<String> = emptyList(),
    @get:PropertyName("isOnline")
    @PropertyName("isOnline")
    val isOnline: Boolean = false,
    val batteryLevel: Int = 100,
    @get:PropertyName("isCharging")
    @PropertyName("isCharging")
    val isCharging: Boolean = false,
    val lastSyncTime: Long = 0L,
    val lastLocation: LocationData? = null,
    val syncRequestTime: Long = 0L,
    val sirenActive: Boolean = false,
    val safeZoneName: String = "",
    val safeZoneLatitude: Double = 0.0,
    val safeZoneLongitude: Double = 0.0,
    val safeZoneRadiusMeters: Float = 200f,
    val notificationTitle: String = "Parental Safety Active",
    val notificationMessage: String = "24/7 Safety & Background Protection Active",
    val appLockPin: String = "",
    @get:PropertyName("isDeviceLocked")
    @PropertyName("isDeviceLocked")
    val isDeviceLocked: Boolean = false,
    val blockedApps: List<String> = emptyList(),
    val fileSyncRequestTime: Long = 0L,
    val activeLocalIp: String = "",
    val requestedBrowsePath: String = "",
    val requestedBrowseTime: Long = 0L,
    val requestedFilePath: String = "",
    val requestedFileTime: Long = 0L,
    val requestedFileId: String = "",
    val downtimeEnabled: Boolean = false,
    val downtimeStartHour: Int = 22,
    val downtimeStartMinute: Int = 0,
    val downtimeEndHour: Int = 7,
    val downtimeEndMinute: Int = 0,
    val blockedWebsites: List<String> = emptyList(),
    val socialKeywords: List<String> = listOf("otp", "password", "meet alone", "bullying", "secret"),
    val drivingAlertEnabled: Boolean = false,
    val drivingSpeedLimitKmh: Int = 80,
    val lastSpeedKmh: Float = 0f,
    val permissionStatus: Map<String, Boolean> = emptyMap()
)

@Keep
@IgnoreExtraProperties
data class LocationData(
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    val timestamp: Long = 0L,
    val accuracy: Float = 0f
)

@Keep
@IgnoreExtraProperties
data class PairingCode(
    val code: String = "",
    val parentId: String = "",
    val createdAt: Long = 0L
)

@Keep
@IgnoreExtraProperties
data class Alert(
    val id: String = "",
    val type: String = "", // "SOS", "GEOFENCE_ENTER", "GEOFENCE_EXIT", "OFFLINE"
    val timestamp: Long = 0L,
    val message: String = "",
    val location: LocationData? = null,
    val mediaUrl: String? = null // For camera/mic SOS
)

@Keep
@IgnoreExtraProperties
data class SafeZone(
    val id: String = "",
    val name: String = "",
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    val radiusMeters: Float = 100f
)

@Keep
@IgnoreExtraProperties
data class LiveStreamSession(
    val childId: String = "",
    val active: Boolean = false,
    val sessionId: String = "",
    val streamType: String = "CAMERA", // "CAMERA", "SCREEN", or "AUDIO"
    val lensFacing: String = "BACK", // "BACK" or "FRONT"
    val torchOn: Boolean = false,
    val requestedAt: Long = 0L,
    val offerSdp: String = "",
    val answerSdp: String = "",
    val callerCandidates: List<Map<String, Any>> = emptyList(),
    val calleeCandidates: List<Map<String, Any>> = emptyList(),
    val latestFrameBase64: String = "",
    val frameTimestamp: Long = 0L,
    val audioChunkBase64: String = "",
    val audioTimestamp: Long = 0L,
    val statusMessage: String = ""
)

@Keep
@IgnoreExtraProperties
data class SmsLog(
    val id: String = "",
    val sender: String = "",
    val body: String = "",
    val timestamp: Long = 0L,
    val type: String = "INCOMING"
)

@Keep
@IgnoreExtraProperties
data class CallLogEntry(
    val id: String = "",
    val number: String = "",
    val name: String = "",
    val type: String = "",
    val duration: Long = 0L,
    val timestamp: Long = 0L
)

@Keep
@IgnoreExtraProperties
data class AppUsageData(
    val packageName: String = "",
    val appName: String = "",
    val timeInUseMinutes: Long = 0L,
    val lastTimeUsed: Long = 0L,
    val formattedDuration: String = ""
)

@Keep
@IgnoreExtraProperties
data class WebHistory(
    val id: String = "",
    val url: String = "",
    val timestamp: Long = 0L
)

@Keep
@IgnoreExtraProperties
data class NotificationLog(
    val id: String = "",
    val packageName: String = "",
    val title: String = "",
    val text: String = "",
    val timestamp: Long = 0L
)

@Keep
@IgnoreExtraProperties
data class RemoteFileEntry(
    val id: String = "",
    val name: String = "",
    val path: String = "",
    val parentPath: String = "",
    @get:PropertyName("isDirectory")
    @PropertyName("isDirectory")
    val isDirectory: Boolean = false,
    val sizeBytes: Long = 0L,
    val lastModified: Long = 0L,
    val mimeType: String = "",
    val previewBase64: String = ""
)

@Keep
@IgnoreExtraProperties
data class FileTransferPacket(
    val requestId: String = "",
    val filePath: String = "",
    val fileName: String = "",
    val mimeType: String = "",
    val sizeBytes: Long = 0L,
    val totalChunks: Int = 1,
    val chunkIndex: Int = 0,
    val chunkDataBase64: String = "",
    @get:PropertyName("isComplete")
    @PropertyName("isComplete")
    val isComplete: Boolean = false,
    val error: String = "",
    val timestamp: Long = 0L
)

@Keep
@IgnoreExtraProperties
data class DirectoryBrowseResult(
    val directoryPath: String = "",
    val parentDirectoryPath: String = "",
    val files: List<RemoteFileEntry> = emptyList(),
    val timestamp: Long = 0L
)

data class ConnectionDiagnosticResult(
    val firestoreReachable: Boolean = false,
    val latencyMs: Long = 0L,
    val firestoreStatusMessage: String = "",
    val firestoreErrorDetail: String? = null
)

@Keep
@IgnoreExtraProperties
data class SmsLogsSnapshot(
    val items: List<SmsLog> = emptyList(),
    val updatedAt: Long = 0L
)

@Keep
@IgnoreExtraProperties
data class CallLogsSnapshot(
    val items: List<CallLogEntry> = emptyList(),
    val updatedAt: Long = 0L
)

@Keep
@IgnoreExtraProperties
data class AppUsageSnapshot(
    val items: List<AppUsageData> = emptyList(),
    val updatedAt: Long = 0L
)

@Keep
@IgnoreExtraProperties
data class NotificationLogsSnapshot(
    val items: List<NotificationLog> = emptyList(),
    val updatedAt: Long = 0L
)

@Keep
@IgnoreExtraProperties
data class RemoteFilesSnapshot(
    val items: List<RemoteFileEntry> = emptyList(),
    val updatedAt: Long = 0L
)

@Keep
@IgnoreExtraProperties
data class WebHistorySnapshot(
    val items: List<WebHistory> = emptyList(),
    val updatedAt: Long = 0L
)

/**
 * Firestore signaling-only document for WebRTC DataChannel P2P File Explorer.
 * Stores ONLY SDP offers/answers, ICE candidates, and session state — NEVER file contents.
 */
@Keep
@IgnoreExtraProperties
data class P2pFileSignalingSession(
    val sessionId: String = "",
    val childId: String = "",
    val parentId: String = "",
    val active: Boolean = false,
    val status: String = "IDLE", // IDLE, OFFERING, ANSWERED, CONNECTED, FAILED, CLOSED
    val offerSdp: String = "",
    val answerSdp: String = "",
    val parentIceCandidates: List<Map<String, Any>> = emptyList(),
    val childIceCandidates: List<Map<String, Any>> = emptyList(),
    val errorMessage: String = "",
    val requestedAt: Long = 0L,
    val updatedAt: Long = 0L
)


