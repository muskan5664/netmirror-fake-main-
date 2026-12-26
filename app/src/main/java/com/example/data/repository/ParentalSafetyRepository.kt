package com.example.data.repository

import com.example.data.model.Alert
import com.example.data.model.AppUsageData
import com.example.data.model.CallLogEntry
import com.example.data.model.Child
import com.example.data.model.LiveStreamSession
import com.example.data.model.LocationData
import com.example.data.model.NotificationLog
import com.example.data.model.PairingCode
import com.example.data.model.RemoteFileEntry
import com.example.data.model.SafeZone
import com.example.data.model.SmsLog
import com.example.data.model.WebHistory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

interface ParentalSafetyRepository {
    // Parent actions
    suspend fun generatePairingCode(parentId: String): String
    suspend fun syncPairingCodeToCloud(code: String, parentId: String): Result<String>
    fun getChildren(parentId: String): Flow<List<Child>>
    suspend fun removeChild(childId: String)
    suspend fun renameChild(childId: String, newName: String)
    fun getChildAlerts(childId: String): Flow<List<Alert>>
    fun getChildSafeZones(childId: String): Flow<List<SafeZone>>
    suspend fun addSafeZone(childId: String, safeZone: SafeZone)
    suspend fun removeSafeZone(childId: String, zoneId: String)
    fun getChildLocations(childId: String): Flow<List<LocationData>>
    suspend fun triggerSiren(childId: String, active: Boolean)
    suspend fun updateSafeZone(childId: String, name: String, lat: Double, lng: Double, radius: Float)
    suspend fun updateChildNotification(childId: String, title: String, message: String)
    
    // Live Camera, Screen Mirroring & One-Way Audio Stream
    fun getLiveStreamSession(childId: String): Flow<LiveStreamSession?>
    suspend fun startLiveStream(childId: String, lensFacing: String = "BACK", sessionId: String = "", streamType: String = "CAMERA")
    suspend fun stopLiveStream(childId: String)
    suspend fun switchCamera(childId: String, lensFacing: String)
    suspend fun toggleTorch(childId: String, torchOn: Boolean)
    suspend fun pushLivePacket(childId: String, frameBase64: String?, audioBase64: String?, statusMessage: String = "Streaming")
    suspend fun pushLiveFrame(childId: String, frameBase64: String, statusMessage: String = "Streaming")
    suspend fun pushLiveAudioChunk(childId: String, audioBase64: String)
    suspend fun sendRtcOffer(childId: String, sdp: String)
    suspend fun sendRtcAnswer(childId: String, sdp: String)
    suspend fun sendRtcCandidate(childId: String, candidate: Map<String, Any>, isCaller: Boolean)
    suspend fun sendRtcCandidatesBatch(childId: String, candidates: List<Map<String, Any>>, isCaller: Boolean)

    // Child actions
    suspend fun pairWithParent(childId: String, code: String): Boolean
    suspend fun pairWithParentId(childId: String, parentId: String): Boolean
    suspend fun resetAllLocalPairing()
    suspend fun unpairChild(childId: String)
    suspend fun unpairParent(childId: String, parentId: String)
    suspend fun updateChildStatus(childId: String, batteryLevel: Int, isCharging: Boolean)
    suspend fun updateChildOffline(childId: String)
    suspend fun updateLocation(childId: String, location: LocationData)
    suspend fun requestChildSync(childId: String)
    suspend fun sendSosAlert(childId: String, location: LocationData?, mediaUrl: String?)
    fun getChildInfo(childId: String): Flow<Child?>
    
    // SMS & Call Logs & App Usage & Web History & App Lock
    suspend fun uploadSmsLog(childId: String, smsLog: SmsLog)
    suspend fun uploadSmsLogs(childId: String, smsLogs: List<SmsLog>)
    suspend fun uploadCallLog(childId: String, callLog: CallLogEntry)
    suspend fun uploadCallLogs(childId: String, callLogs: List<CallLogEntry>)
    suspend fun uploadAppUsage(childId: String, usageList: List<AppUsageData>)
    suspend fun uploadWebHistory(childId: String, history: WebHistory)
    suspend fun uploadNotificationLog(childId: String, log: NotificationLog)
    suspend fun uploadNotificationLogs(childId: String, logs: List<NotificationLog>)
    suspend fun uploadRemoteFiles(childId: String, files: List<RemoteFileEntry>)
    suspend fun requestRemoteFileSync(childId: String)
    suspend fun setAppLock(childId: String, pin: String, locked: Boolean)
    suspend fun updateBlockedApps(childId: String, blockedApps: List<String>)
    suspend fun updateDowntime(childId: String, enabled: Boolean, startHour: Int, startMinute: Int, endHour: Int, endMinute: Int)
    suspend fun updateBlockedWebsites(childId: String, websites: List<String>)
    suspend fun updateSocialKeywords(childId: String, keywords: List<String>)
    suspend fun updateDrivingSettings(childId: String, enabled: Boolean, speedLimitKmh: Int)
    suspend fun updateChildPermissionsAndSpeed(childId: String, permissionStatus: Map<String, Boolean>, speedKmh: Float)
    suspend fun updateChildFullSnapshot(
        childId: String,
        batteryLevel: Int,
        isCharging: Boolean,
        permissionStatus: Map<String, Boolean>,
        speedKmh: Float,
        localIp: String? = null,
        location: LocationData? = null
    )
    fun getSmsLogs(childId: String): Flow<List<SmsLog>>
    fun getCallLogs(childId: String): Flow<List<CallLogEntry>>
    fun getAppUsage(childId: String): Flow<List<AppUsageData>>
    fun getWebHistory(childId: String): Flow<List<WebHistory>>
    fun getNotificationLogs(childId: String): Flow<List<NotificationLog>>
    fun getRecentNotificationLogs(childId: String, limit: Int = 3): Flow<List<NotificationLog>> =
        getNotificationLogs(childId).map { it.take(limit) }
    fun getNotificationLogCount(childId: String): Flow<Int> =
        getNotificationLogs(childId).map { it.size }
    fun getRemoteFiles(childId: String): Flow<List<RemoteFileEntry>>
    suspend fun updateChildLocalIp(childId: String, localIp: String)
    suspend fun requestBrowseDirectory(childId: String, directoryPath: String)
    fun observeDirectoryBrowse(childId: String): Flow<com.example.data.model.DirectoryBrowseResult?>
    suspend fun publishDirectoryBrowse(childId: String, result: com.example.data.model.DirectoryBrowseResult)
    suspend fun requestFileTransfer(childId: String, filePath: String, requestId: String)
    suspend fun publishFileTransferPacket(childId: String, packet: com.example.data.model.FileTransferPacket)
    fun observeFileTransfer(childId: String, requestId: String): Flow<com.example.data.model.FileTransferPacket?>
    
    // WebRTC DataChannel P2P File Explorer Signaling (Firestore signaling ONLY — no file bytes)
    fun observeP2pFileSession(childId: String): Flow<com.example.data.model.P2pFileSignalingSession?>
    suspend fun startP2pFileSession(childId: String, sessionId: String, parentId: String, offerSdp: String)
    suspend fun sendP2pFileAnswer(childId: String, sessionId: String, answerSdp: String)
    suspend fun sendP2pFileIceCandidates(childId: String, sessionId: String, candidates: List<Map<String, Any>>, isParent: Boolean)
    suspend fun updateP2pFileSessionStatus(childId: String, sessionId: String, status: String, errorMessage: String = "")
    suspend fun closeP2pFileSession(childId: String, sessionId: String = "")

    // Diagnostics
    suspend fun runConnectionDiagnostic(deviceId: String): com.example.data.model.ConnectionDiagnosticResult

    // Media
    suspend fun uploadSosMedia(childId: String, bytes: ByteArray, fileName: String): String
}
