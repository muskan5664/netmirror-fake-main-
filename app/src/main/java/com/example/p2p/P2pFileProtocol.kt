package com.example.p2p

import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Explicit user-facing P2P connection states for Remote File Explorer.
 */
enum class P2pConnectionState(val label: String) {
    CONNECTING("Connecting"),
    CONNECTED_DIRECT("Connected (Direct P2P)"),
    RECONNECTING("Reconnecting"),
    CONNECTION_FAILED("Connection Failed"),
    CHILD_OFFLINE("Child Offline")
}

/**
 * Lightweight metadata entry returned during remote directory browsing.
 * Never carries file contents or Base64 previews.
 */
data class P2pFileItem(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModified: Long,
    val mimeType: String
)

data class P2pDirectoryPage(
    val requestId: String,
    val path: String,
    val parentPath: String?,
    val rootPath: String,
    val page: Int,
    val pageSize: Int,
    val totalCount: Int,
    val hasMore: Boolean,
    val permissionDenied: Boolean = false,
    val error: String? = null,
    val entries: List<P2pFileItem> = emptyList()
)

data class P2pStorageStatus(
    val hasPermission: Boolean,
    val rootPath: String,
    val androidSdk: Int,
    val message: String
)

data class P2pFileMetadata(
    val transferId: String,
    val fileName: String,
    val path: String,
    val mimeType: String,
    val totalSize: Long,
    val chunkSize: Int,
    val totalChunks: Int
)

data class P2pFileComplete(
    val transferId: String,
    val totalChunks: Int,
    val totalBytesSent: Long,
    val sha256: String
)

data class P2pBinaryChunkFrame(
    val transferId: String,
    val chunkIndex: Int,
    val totalChunks: Int,
    val payload: ByteArray
)

data class P2pInstalledApp(
    val packageName: String,
    val appName: String,
    val isSystemApp: Boolean,
    val isLaunchable: Boolean,
    val usageTimeMs: Long,
    val lastTimeUsed: Long,
    val formattedDuration: String,
    val isBlocked: Boolean
)

data class P2pAppsUsagePayload(
    val requestId: String,
    val usagePermissionGranted: Boolean,
    val totalScreenTimeMs: Long,
    val windowStartMs: Long,
    val windowEndMs: Long,
    val blockedPackages: List<String>,
    val apps: List<P2pInstalledApp>,
    val error: String? = null
)

data class P2pSetBlockedAppsResult(
    val requestId: String,
    val success: Boolean,
    val blockedPackages: List<String>,
    val message: String
)

data class P2pSmsSyncRecord(
    val recordId: String,
    val providerId: Long,
    val address: String,
    val body: String,
    val timestamp: Long,
    val smsType: String
)

data class P2pCallSyncRecord(
    val recordId: String,
    val providerId: Long,
    val number: String,
    val contactName: String,
    val callType: String,
    val durationSec: Long,
    val timestamp: Long
)

data class P2pSmsSyncBatch(
    val requestId: String,
    val batchId: String,
    val records: List<P2pSmsSyncRecord>,
    val hasMore: Boolean,
    val pendingRemaining: Int,
    val lastScannedAt: Long
)

data class P2pCallSyncBatch(
    val requestId: String,
    val batchId: String,
    val records: List<P2pCallSyncRecord>,
    val hasMore: Boolean,
    val pendingRemaining: Int,
    val lastScannedAt: Long
)

data class P2pSyncAck(
    val requestId: String,
    val batchId: String,
    val category: String, // "SMS" or "CALL_LOG"
    val parentId: String,
    val childId: String,
    val authProof: String,
    val ackedRecordIds: List<String>,
    val status: String = "OK"
)

data class P2pSyncStatus(
    val requestId: String,
    val syncEnabled: Boolean,
    val smsPermissionGranted: Boolean,
    val callLogPermissionGranted: Boolean,
    val pendingSmsCount: Int,
    val pendingCallCount: Int,
    val lastScanAt: Long,
    val state: String,
    val message: String
)

data class P2pSyncError(
    val requestId: String,
    val batchId: String?,
    val category: String,
    val code: String,
    val message: String
)

data class P2pHeartbeatPing(
    val requestId: String,
    val parentId: String,
    val childId: String,
    val authProof: String,
    val timestampMs: Long
)

data class P2pHeartbeatPong(
    val requestId: String,
    val childId: String,
    val echoTimestampMs: Long,
    val childTimeMs: Long,
    val authProof: String
)

data class P2pDeviceStatus(
    val requestId: String,
    val childId: String,
    val batteryLevel: Int,
    val isCharging: Boolean,
    val chargingState: String,
    val plugType: String,
    val timestampMs: Long,
    val authProof: String
)

data class P2pNotificationRecord(
    val recordId: String,
    val packageName: String,
    val title: String,
    val text: String,
    val timestamp: Long
)

data class P2pNotificationSyncBatch(
    val requestId: String,
    val batchId: String,
    val records: List<P2pNotificationRecord>,
    val hasMore: Boolean,
    val pendingRemaining: Int,
    val listenerEnabled: Boolean
)

data class P2pRemoteControlState(
    val requestId: String,
    val childId: String,
    val flashlightOn: Boolean,
    val flashlightSupported: Boolean,
    val ringerMode: String, // NORMAL, VIBRATE, SILENT
    val mediaVolume: Int,
    val mediaMaxVolume: Int,
    val ringVolume: Int,
    val ringMaxVolume: Int,
    val alarmVolume: Int,
    val alarmMaxVolume: Int,
    val dndEnabled: Boolean,
    val dndPermissionGranted: Boolean,
    val brightnessPercent: Int,
    val autoBrightness: Boolean,
    val autoRotate: Boolean,
    val screenTimeoutSec: Int,
    val writeSettingsPermissionGranted: Boolean,
    val screenInteractive: Boolean,
    val wifiEnabled: Boolean,
    val bluetoothEnabled: Boolean?, // null if OS restricts readout
    val deviceAdminActive: Boolean,
    val accessibilityActive: Boolean,
    val findPhoneRinging: Boolean,
    val timestampMs: Long = System.currentTimeMillis()
)

data class P2pRemoteControlResult(
    val requestId: String,
    val command: String,
    val success: Boolean,
    val message: String,
    val updatedState: P2pRemoteControlState? = null
)

/**
 * Control & binary framing codec for WebRTC DataChannel file exploration and transfers.
 *
 * - Control messages travel as UTF-8 JSON text frames (`binary = false`).
 * - File bytes travel as raw binary frames (`binary = true`) with a 28-byte header:
 *     [0..15]  16-byte fixed ASCII transferId (right-padded with 0x00 if shorter)
 *     [16..19] chunkIndex (big-endian Int32)
 *     [20..23] totalChunks (big-endian Int32)
 *     [24..27] payloadLength (big-endian Int32)
 *     [28..]   raw payload bytes
 */
object P2pFileProtocol {
    const val DATA_CHANNEL_LABEL = "p2p-file-transfer"
    const val DEFAULT_CHUNK_SIZE = 16 * 1024 // 16 KB — safe across all SCTP/libwebrtc stacks
    const val MAX_CHUNK_SIZE = 64 * 1024
    const val DEFAULT_PAGE_SIZE = 60

    // Backpressure watermarks on DataChannel.bufferedAmount()
    const val BUFFER_HIGH_WATERMARK_BYTES = 512L * 1024L // Pause sending above 512 KB buffered
    const val BUFFER_LOW_WATERMARK_BYTES = 128L * 1024L  // Resume sending once drained <= 128 KB

    const val BINARY_HEADER_SIZE = 28
    const val TRANSFER_ID_FIXED_LEN = 16

    // Control message types
    const val TYPE_PING = "PING"
    const val TYPE_PONG = "PONG"
    const val TYPE_STORAGE_STATUS_REQ = "STORAGE_STATUS_REQ"
    const val TYPE_STORAGE_STATUS_RES = "STORAGE_STATUS_RES"
    const val TYPE_LIST_DIR_REQ = "LIST_DIR_REQ"
    const val TYPE_LIST_DIR_RES = "LIST_DIR_RES"
    const val TYPE_FILE_GET_REQ = "FILE_GET_REQ"
    const val TYPE_FILE_META = "FILE_META"
    const val TYPE_FILE_COMPLETE = "FILE_COMPLETE"
    const val TYPE_FILE_CANCEL = "FILE_CANCEL"
    const val TYPE_FILE_ERROR = "FILE_ERROR"
    const val TYPE_APPS_USAGE_REQ = "APPS_USAGE_REQ"
    const val TYPE_APPS_USAGE_RES = "APPS_USAGE_RES"
    const val TYPE_SET_BLOCKED_APPS_REQ = "SET_BLOCKED_APPS_REQ"
    const val TYPE_SET_BLOCKED_APPS_RES = "SET_BLOCKED_APPS_RES"

    // Dedicated authenticated SMS & Call Log P2P sync control messages
    const val TYPE_SMS_SYNC_REQUEST = "SMS_SYNC_REQUEST"
    const val TYPE_SMS_SYNC_BATCH = "SMS_SYNC_BATCH"
    const val TYPE_CALL_LOG_SYNC_REQUEST = "CALL_LOG_SYNC_REQUEST"
    const val TYPE_CALL_LOG_SYNC_BATCH = "CALL_LOG_SYNC_BATCH"
    const val TYPE_SYNC_ACK = "SYNC_ACK"
    const val TYPE_SYNC_STATUS = "SYNC_STATUS"
    const val TYPE_SYNC_ERROR = "SYNC_ERROR"

    // Dedicated authenticated Heartbeat (online/offline + last seen) & Battery Status control messages
    const val TYPE_HEARTBEAT_PING = "HEARTBEAT_PING"
    const val TYPE_HEARTBEAT_PONG = "HEARTBEAT_PONG"
    const val TYPE_DEVICE_STATUS_REQ = "DEVICE_STATUS_REQ"
    const val TYPE_DEVICE_STATUS_UPDATE = "DEVICE_STATUS_UPDATE"

    // Dedicated authenticated Notification P2P sync & live push control messages (zero Firestore)
    const val TYPE_NOTIF_SYNC_REQUEST = "NOTIF_SYNC_REQUEST"
    const val TYPE_NOTIF_SYNC_BATCH = "NOTIF_SYNC_BATCH"

    // Dedicated authenticated Remote Device Control messages over WebRTC P2P (zero Firestore)
    const val TYPE_REMOTE_CTRL_STATUS_REQ = "REMOTE_CTRL_STATUS_REQ"
    const val TYPE_REMOTE_CTRL_STATUS_RES = "REMOTE_CTRL_STATUS_RES"
    const val TYPE_REMOTE_CTRL_CMD_REQ = "REMOTE_CTRL_CMD_REQ"
    const val TYPE_REMOTE_CTRL_CMD_RES = "REMOTE_CTRL_CMD_RES"

    const val CMD_SET_TORCH = "SET_TORCH"
    const val CMD_SET_RINGER_MODE = "SET_RINGER_MODE"
    const val CMD_SET_VOLUME = "SET_VOLUME"
    const val CMD_SET_DND = "SET_DND"
    const val CMD_SET_BRIGHTNESS = "SET_BRIGHTNESS"
    const val CMD_SET_AUTO_ROTATE = "SET_AUTO_ROTATE"
    const val CMD_SET_SCREEN_TIMEOUT = "SET_SCREEN_TIMEOUT"
    const val CMD_LOCK_SCREEN = "LOCK_SCREEN"
    const val CMD_RING_FIND_PHONE = "RING_FIND_PHONE"
    const val CMD_VIBRATE_ONCE = "VIBRATE_ONCE"
    const val CMD_SPEAK_TTS = "SPEAK_TTS"
    const val CMD_NAV_ACTION = "NAV_ACTION"
    const val CMD_OPEN_SETTINGS_PANEL = "OPEN_SETTINGS_PANEL"

    const val DEFAULT_SYNC_BATCH_SIZE = 25
    const val MAX_SYNC_BATCH_SIZE = 50
    const val SYNC_CATEGORY_SMS = "SMS"
    const val SYNC_CATEGORY_CALL_LOG = "CALL_LOG"
    const val SYNC_CATEGORY_NOTIFICATIONS = "NOTIFICATIONS"

    fun normalizeTransferId(rawId: String): String {
        val clean = rawId.replace(Regex("[^a-zA-Z0-9]"), "")
        return if (clean.length >= TRANSFER_ID_FIXED_LEN) {
            clean.substring(0, TRANSFER_ID_FIXED_LEN)
        } else {
            clean.padEnd(TRANSFER_ID_FIXED_LEN, '0')
        }
    }

    fun calculateTotalChunks(fileSize: Long, chunkSize: Int): Int {
        require(chunkSize > 0) { "chunkSize must be positive" }
        if (fileSize <= 0L) return 0
        return ((fileSize + chunkSize - 1L) / chunkSize).toInt()
    }

    fun encodeChunkFrame(
        transferId: String,
        chunkIndex: Int,
        totalChunks: Int,
        payload: ByteArray,
        payloadLength: Int = payload.size
    ): ByteArray {
        val idBytes = normalizeTransferId(transferId).toByteArray(StandardCharsets.US_ASCII)
        val buffer = ByteBuffer.allocate(BINARY_HEADER_SIZE + payloadLength).order(ByteOrder.BIG_ENDIAN)
        buffer.put(idBytes, 0, TRANSFER_ID_FIXED_LEN)
        buffer.putInt(chunkIndex)
        buffer.putInt(totalChunks)
        buffer.putInt(payloadLength)
        buffer.put(payload, 0, payloadLength)
        return buffer.array()
    }

    fun decodeChunkFrame(bytes: ByteArray): P2pBinaryChunkFrame? {
        if (bytes.size < BINARY_HEADER_SIZE) return null
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        val idBytes = ByteArray(TRANSFER_ID_FIXED_LEN)
        buffer.get(idBytes)
        val transferId = String(idBytes, StandardCharsets.US_ASCII).trimEnd('\u0000')
        val chunkIndex = buffer.int
        val totalChunks = buffer.int
        val payloadLength = buffer.int
        if (chunkIndex < 0 || totalChunks < 0 || payloadLength < 0) return null
        if (BINARY_HEADER_SIZE + payloadLength > bytes.size) return null
        val payload = ByteArray(payloadLength)
        buffer.get(payload, 0, payloadLength)
        return P2pBinaryChunkFrame(
            transferId = transferId,
            chunkIndex = chunkIndex,
            totalChunks = totalChunks,
            payload = payload
        )
    }

    fun buildPing(ts: Long = System.currentTimeMillis()): String =
        JSONObject().put("type", TYPE_PING).put("ts", ts).toString()

    fun buildPong(ts: Long = System.currentTimeMillis()): String =
        JSONObject().put("type", TYPE_PONG).put("ts", ts).toString()

    fun buildStorageStatusReq(
        requestId: String = "",
        parentId: String = "",
        childId: String = "",
        authProof: String = ""
    ): String = JSONObject()
        .put("type", TYPE_STORAGE_STATUS_REQ)
        .put("requestId", requestId)
        .put("parentId", parentId)
        .put("childId", childId)
        .put("authProof", authProof)
        .toString()

    fun buildStorageStatusRes(status: P2pStorageStatus): String =
        JSONObject()
            .put("type", TYPE_STORAGE_STATUS_RES)
            .put("hasPermission", status.hasPermission)
            .put("rootPath", status.rootPath)
            .put("androidSdk", status.androidSdk)
            .put("message", status.message)
            .toString()

    fun parseStorageStatusRes(json: JSONObject): P2pStorageStatus =
        P2pStorageStatus(
            hasPermission = json.optBoolean("hasPermission", false),
            rootPath = json.optString("rootPath", ""),
            androidSdk = json.optInt("androidSdk", 0),
            message = json.optString("message", "")
        )

    fun buildListDirReq(
        requestId: String,
        path: String,
        page: Int = 0,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        parentId: String = "",
        childId: String = "",
        authProof: String = ""
    ): String = JSONObject()
        .put("type", TYPE_LIST_DIR_REQ)
        .put("requestId", requestId)
        .put("path", path)
        .put("page", page)
        .put("pageSize", pageSize)
        .put("parentId", parentId)
        .put("childId", childId)
        .put("authProof", authProof)
        .toString()

    fun buildListDirRes(page: P2pDirectoryPage): String {
        val entriesArr = JSONArray()
        for (item in page.entries) {
            entriesArr.put(
                JSONObject()
                    .put("name", item.name)
                    .put("path", item.path)
                    .put("isDirectory", item.isDirectory)
                    .put("sizeBytes", item.sizeBytes)
                    .put("lastModified", item.lastModified)
                    .put("mimeType", item.mimeType)
            )
        }
        return JSONObject()
            .put("type", TYPE_LIST_DIR_RES)
            .put("requestId", page.requestId)
            .put("path", page.path)
            .put("parentPath", page.parentPath ?: JSONObject.NULL)
            .put("rootPath", page.rootPath)
            .put("page", page.page)
            .put("pageSize", page.pageSize)
            .put("totalCount", page.totalCount)
            .put("hasMore", page.hasMore)
            .put("permissionDenied", page.permissionDenied)
            .put("error", page.error ?: JSONObject.NULL)
            .put("entries", entriesArr)
            .toString()
    }

    fun parseListDirRes(json: JSONObject): P2pDirectoryPage {
        val entriesArr = json.optJSONArray("entries") ?: JSONArray()
        val entries = ArrayList<P2pFileItem>(entriesArr.length())
        for (i in 0 until entriesArr.length()) {
            val obj = entriesArr.optJSONObject(i) ?: continue
            entries.add(
                P2pFileItem(
                    name = obj.optString("name", ""),
                    path = obj.optString("path", ""),
                    isDirectory = obj.optBoolean("isDirectory", false),
                    sizeBytes = obj.optLong("sizeBytes", 0L),
                    lastModified = obj.optLong("lastModified", 0L),
                    mimeType = obj.optString("mimeType", "application/octet-stream")
                )
            )
        }
        val parentPath = if (json.isNull("parentPath")) null else json.optString("parentPath", "").ifEmpty { null }
        val error = if (json.isNull("error")) null else json.optString("error", "").ifEmpty { null }
        return P2pDirectoryPage(
            requestId = json.optString("requestId", ""),
            path = json.optString("path", ""),
            parentPath = parentPath,
            rootPath = json.optString("rootPath", ""),
            page = json.optInt("page", 0),
            pageSize = json.optInt("pageSize", DEFAULT_PAGE_SIZE),
            totalCount = json.optInt("totalCount", entries.size),
            hasMore = json.optBoolean("hasMore", false),
            permissionDenied = json.optBoolean("permissionDenied", false),
            error = error,
            entries = entries
        )
    }

    fun buildFileGetReq(
        transferId: String,
        path: String,
        chunkSize: Int = DEFAULT_CHUNK_SIZE,
        parentId: String = "",
        childId: String = "",
        authProof: String = ""
    ): String = JSONObject()
        .put("type", TYPE_FILE_GET_REQ)
        .put("transferId", normalizeTransferId(transferId))
        .put("path", path)
        .put("chunkSize", chunkSize.coerceIn(4096, MAX_CHUNK_SIZE))
        .put("parentId", parentId)
        .put("childId", childId)
        .put("authProof", authProof)
        .toString()

    fun buildFileMeta(meta: P2pFileMetadata): String = JSONObject()
        .put("type", TYPE_FILE_META)
        .put("transferId", normalizeTransferId(meta.transferId))
        .put("fileName", meta.fileName)
        .put("path", meta.path)
        .put("mimeType", meta.mimeType)
        .put("totalSize", meta.totalSize)
        .put("chunkSize", meta.chunkSize)
        .put("totalChunks", meta.totalChunks)
        .toString()

    fun parseFileMeta(json: JSONObject): P2pFileMetadata = P2pFileMetadata(
        transferId = json.optString("transferId", ""),
        fileName = json.optString("fileName", "downloaded_file"),
        path = json.optString("path", ""),
        mimeType = json.optString("mimeType", "application/octet-stream"),
        totalSize = json.optLong("totalSize", 0L),
        chunkSize = json.optInt("chunkSize", DEFAULT_CHUNK_SIZE),
        totalChunks = json.optInt("totalChunks", 0)
    )

    fun buildFileComplete(complete: P2pFileComplete): String = JSONObject()
        .put("type", TYPE_FILE_COMPLETE)
        .put("transferId", normalizeTransferId(complete.transferId))
        .put("totalChunks", complete.totalChunks)
        .put("totalBytesSent", complete.totalBytesSent)
        .put("sha256", complete.sha256)
        .toString()

    fun parseFileComplete(json: JSONObject): P2pFileComplete = P2pFileComplete(
        transferId = json.optString("transferId", ""),
        totalChunks = json.optInt("totalChunks", 0),
        totalBytesSent = json.optLong("totalBytesSent", 0L),
        sha256 = json.optString("sha256", "")
    )

    fun buildFileCancel(transferId: String): String = JSONObject()
        .put("type", TYPE_FILE_CANCEL)
        .put("transferId", normalizeTransferId(transferId))
        .toString()

    fun buildFileError(transferId: String, code: String, message: String): String = JSONObject()
        .put("type", TYPE_FILE_ERROR)
        .put("transferId", normalizeTransferId(transferId))
        .put("code", code)
        .put("message", message)
        .toString()

    fun buildAppsUsageReq(
        requestId: String,
        parentId: String = "",
        childId: String = "",
        authProof: String = ""
    ): String = JSONObject()
        .put("type", TYPE_APPS_USAGE_REQ)
        .put("requestId", requestId)
        .put("parentId", parentId)
        .put("childId", childId)
        .put("authProof", authProof)
        .toString()

    fun buildAppsUsageRes(payload: P2pAppsUsagePayload): String {
        val blockedArr = JSONArray()
        payload.blockedPackages.forEach { blockedArr.put(it) }

        val appsArr = JSONArray()
        for (app in payload.apps) {
            appsArr.put(
                JSONObject()
                    .put("p", app.packageName)
                    .put("n", app.appName)
                    .put("s", app.isSystemApp)
                    .put("l", app.isLaunchable)
                    .put("u", app.usageTimeMs)
                    .put("t", app.lastTimeUsed)
                    .put("d", app.formattedDuration)
                    .put("b", app.isBlocked)
            )
        }
        return JSONObject()
            .put("type", TYPE_APPS_USAGE_RES)
            .put("requestId", payload.requestId)
            .put("usagePermissionGranted", payload.usagePermissionGranted)
            .put("totalScreenTimeMs", payload.totalScreenTimeMs)
            .put("windowStartMs", payload.windowStartMs)
            .put("windowEndMs", payload.windowEndMs)
            .put("blockedPackages", blockedArr)
            .put("apps", appsArr)
            .put("error", payload.error ?: JSONObject.NULL)
            .toString()
    }

    fun parseAppsUsageRes(json: JSONObject): P2pAppsUsagePayload {
        val blockedArr = json.optJSONArray("blockedPackages") ?: JSONArray()
        val blocked = ArrayList<String>(blockedArr.length())
        for (i in 0 until blockedArr.length()) {
            val pkg = blockedArr.optString(i, "").trim()
            if (pkg.isNotEmpty()) blocked.add(pkg)
        }

        val appsArr = json.optJSONArray("apps") ?: JSONArray()
        val apps = ArrayList<P2pInstalledApp>(appsArr.length())
        for (i in 0 until appsArr.length()) {
            val obj = appsArr.optJSONObject(i) ?: continue
            val pkg = obj.optString("p", "").ifBlank { obj.optString("packageName", "") }
            if (pkg.isBlank()) continue
            apps.add(
                P2pInstalledApp(
                    packageName = pkg,
                    appName = obj.optString("n", "").ifBlank { obj.optString("appName", pkg) },
                    isSystemApp = obj.optBoolean("s", obj.optBoolean("isSystemApp", false)),
                    isLaunchable = obj.optBoolean("l", obj.optBoolean("isLaunchable", true)),
                    usageTimeMs = obj.optLong("u", obj.optLong("usageTimeMs", 0L)),
                    lastTimeUsed = obj.optLong("t", obj.optLong("lastTimeUsed", 0L)),
                    formattedDuration = obj.optString("d", obj.optString("formattedDuration", "0m")),
                    isBlocked = obj.optBoolean("b", obj.optBoolean("isBlocked", false))
                )
            )
        }
        val err = if (json.isNull("error")) null else json.optString("error", "").ifEmpty { null }
        return P2pAppsUsagePayload(
            requestId = json.optString("requestId", ""),
            usagePermissionGranted = json.optBoolean("usagePermissionGranted", false),
            totalScreenTimeMs = json.optLong("totalScreenTimeMs", 0L),
            windowStartMs = json.optLong("windowStartMs", 0L),
            windowEndMs = json.optLong("windowEndMs", 0L),
            blockedPackages = blocked,
            apps = apps,
            error = err
        )
    }

    fun buildSetBlockedAppsReq(
        requestId: String,
        blockedPackages: List<String>,
        parentId: String = "",
        childId: String = "",
        authProof: String = ""
    ): String {
        val arr = JSONArray()
        blockedPackages.distinct().forEach { arr.put(it) }
        return JSONObject()
            .put("type", TYPE_SET_BLOCKED_APPS_REQ)
            .put("requestId", requestId)
            .put("blockedPackages", arr)
            .put("parentId", parentId)
            .put("childId", childId)
            .put("authProof", authProof)
            .toString()
    }

    fun buildSetBlockedAppsRes(result: P2pSetBlockedAppsResult): String {
        val arr = JSONArray()
        result.blockedPackages.forEach { arr.put(it) }
        return JSONObject()
            .put("type", TYPE_SET_BLOCKED_APPS_RES)
            .put("requestId", result.requestId)
            .put("success", result.success)
            .put("blockedPackages", arr)
            .put("message", result.message)
            .toString()
    }

    fun parseSetBlockedAppsRes(json: JSONObject): P2pSetBlockedAppsResult {
        val arr = json.optJSONArray("blockedPackages") ?: JSONArray()
        val list = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val pkg = arr.optString(i, "").trim()
            if (pkg.isNotEmpty()) list.add(pkg)
        }
        return P2pSetBlockedAppsResult(
            requestId = json.optString("requestId", ""),
            success = json.optBoolean("success", false),
            blockedPackages = list,
            message = json.optString("message", "")
        )
    }

    fun buildSmsSyncRequest(
        requestId: String,
        parentId: String,
        childId: String,
        authProof: String,
        sinceTimestamp: Long = 0L,
        batchSize: Int = DEFAULT_SYNC_BATCH_SIZE
    ): String = JSONObject()
        .put("type", TYPE_SMS_SYNC_REQUEST)
        .put("requestId", requestId)
        .put("parentId", parentId)
        .put("childId", childId)
        .put("authProof", authProof)
        .put("sinceTimestamp", sinceTimestamp)
        .put("batchSize", batchSize.coerceIn(1, MAX_SYNC_BATCH_SIZE))
        .toString()

    fun buildCallLogSyncRequest(
        requestId: String,
        parentId: String,
        childId: String,
        authProof: String,
        sinceTimestamp: Long = 0L,
        batchSize: Int = DEFAULT_SYNC_BATCH_SIZE
    ): String = JSONObject()
        .put("type", TYPE_CALL_LOG_SYNC_REQUEST)
        .put("requestId", requestId)
        .put("parentId", parentId)
        .put("childId", childId)
        .put("authProof", authProof)
        .put("sinceTimestamp", sinceTimestamp)
        .put("batchSize", batchSize.coerceIn(1, MAX_SYNC_BATCH_SIZE))
        .toString()

    fun buildSmsSyncBatch(batch: P2pSmsSyncBatch): String {
        val arr = JSONArray()
        for (r in batch.records) {
            arr.put(
                JSONObject()
                    .put("id", r.recordId)
                    .put("pid", r.providerId)
                    .put("a", r.address)
                    .put("b", r.body)
                    .put("ts", r.timestamp)
                    .put("t", r.smsType)
            )
        }
        return JSONObject()
            .put("type", TYPE_SMS_SYNC_BATCH)
            .put("requestId", batch.requestId)
            .put("batchId", batch.batchId)
            .put("records", arr)
            .put("hasMore", batch.hasMore)
            .put("pendingRemaining", batch.pendingRemaining)
            .put("lastScannedAt", batch.lastScannedAt)
            .toString()
    }

    fun parseSmsSyncBatch(json: JSONObject): P2pSmsSyncBatch {
        val arr = json.optJSONArray("records") ?: JSONArray()
        val list = ArrayList<P2pSmsSyncRecord>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val recordId = obj.optString("id", "").trim()
            if (recordId.isEmpty()) continue
            list.add(
                P2pSmsSyncRecord(
                    recordId = recordId,
                    providerId = obj.optLong("pid", 0L),
                    address = obj.optString("a", "Unknown"),
                    body = obj.optString("b", ""),
                    timestamp = obj.optLong("ts", 0L),
                    smsType = obj.optString("t", "INCOMING")
                )
            )
        }
        return P2pSmsSyncBatch(
            requestId = json.optString("requestId", ""),
            batchId = json.optString("batchId", ""),
            records = list,
            hasMore = json.optBoolean("hasMore", false),
            pendingRemaining = json.optInt("pendingRemaining", 0),
            lastScannedAt = json.optLong("lastScannedAt", 0L)
        )
    }

    fun buildCallLogSyncBatch(batch: P2pCallSyncBatch): String {
        val arr = JSONArray()
        for (r in batch.records) {
            arr.put(
                JSONObject()
                    .put("id", r.recordId)
                    .put("pid", r.providerId)
                    .put("n", r.number)
                    .put("c", r.contactName)
                    .put("t", r.callType)
                    .put("d", r.durationSec)
                    .put("ts", r.timestamp)
            )
        }
        return JSONObject()
            .put("type", TYPE_CALL_LOG_SYNC_BATCH)
            .put("requestId", batch.requestId)
            .put("batchId", batch.batchId)
            .put("records", arr)
            .put("hasMore", batch.hasMore)
            .put("pendingRemaining", batch.pendingRemaining)
            .put("lastScannedAt", batch.lastScannedAt)
            .toString()
    }

    fun parseCallLogSyncBatch(json: JSONObject): P2pCallSyncBatch {
        val arr = json.optJSONArray("records") ?: JSONArray()
        val list = ArrayList<P2pCallSyncRecord>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val recordId = obj.optString("id", "").trim()
            if (recordId.isEmpty()) continue
            list.add(
                P2pCallSyncRecord(
                    recordId = recordId,
                    providerId = obj.optLong("pid", 0L),
                    number = obj.optString("n", "Unknown"),
                    contactName = obj.optString("c", ""),
                    callType = obj.optString("t", "OTHER"),
                    durationSec = obj.optLong("d", 0L),
                    timestamp = obj.optLong("ts", 0L)
                )
            )
        }
        return P2pCallSyncBatch(
            requestId = json.optString("requestId", ""),
            batchId = json.optString("batchId", ""),
            records = list,
            hasMore = json.optBoolean("hasMore", false),
            pendingRemaining = json.optInt("pendingRemaining", 0),
            lastScannedAt = json.optLong("lastScannedAt", 0L)
        )
    }

    fun buildSyncAck(ack: P2pSyncAck): String {
        val arr = JSONArray()
        ack.ackedRecordIds.forEach { arr.put(it) }
        return JSONObject()
            .put("type", TYPE_SYNC_ACK)
            .put("requestId", ack.requestId)
            .put("batchId", ack.batchId)
            .put("category", ack.category)
            .put("parentId", ack.parentId)
            .put("childId", ack.childId)
            .put("authProof", ack.authProof)
            .put("ackedRecordIds", arr)
            .put("status", ack.status)
            .toString()
    }

    fun parseSyncAck(json: JSONObject): P2pSyncAck {
        val arr = json.optJSONArray("ackedRecordIds") ?: JSONArray()
        val ids = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val id = arr.optString(i, "").trim()
            if (id.isNotEmpty()) ids.add(id)
        }
        return P2pSyncAck(
            requestId = json.optString("requestId", ""),
            batchId = json.optString("batchId", ""),
            category = json.optString("category", ""),
            parentId = json.optString("parentId", ""),
            childId = json.optString("childId", ""),
            authProof = json.optString("authProof", ""),
            ackedRecordIds = ids,
            status = json.optString("status", "OK")
        )
    }

    fun buildSyncStatus(status: P2pSyncStatus): String = JSONObject()
        .put("type", TYPE_SYNC_STATUS)
        .put("requestId", status.requestId)
        .put("syncEnabled", status.syncEnabled)
        .put("smsPermissionGranted", status.smsPermissionGranted)
        .put("callLogPermissionGranted", status.callLogPermissionGranted)
        .put("pendingSmsCount", status.pendingSmsCount)
        .put("pendingCallCount", status.pendingCallCount)
        .put("lastScanAt", status.lastScanAt)
        .put("state", status.state)
        .put("message", status.message)
        .toString()

    fun parseSyncStatus(json: JSONObject): P2pSyncStatus = P2pSyncStatus(
        requestId = json.optString("requestId", ""),
        syncEnabled = json.optBoolean("syncEnabled", false),
        smsPermissionGranted = json.optBoolean("smsPermissionGranted", false),
        callLogPermissionGranted = json.optBoolean("callLogPermissionGranted", false),
        pendingSmsCount = json.optInt("pendingSmsCount", 0),
        pendingCallCount = json.optInt("pendingCallCount", 0),
        lastScanAt = json.optLong("lastScanAt", 0L),
        state = json.optString("state", "IDLE"),
        message = json.optString("message", "")
    )

    fun buildSyncError(err: P2pSyncError): String = JSONObject()
        .put("type", TYPE_SYNC_ERROR)
        .put("requestId", err.requestId)
        .put("batchId", err.batchId ?: JSONObject.NULL)
        .put("category", err.category)
        .put("code", err.code)
        .put("message", err.message)
        .toString()

    fun parseSyncError(json: JSONObject): P2pSyncError {
        val batchId = if (json.isNull("batchId")) null else json.optString("batchId", "").ifEmpty { null }
        return P2pSyncError(
            requestId = json.optString("requestId", ""),
            batchId = batchId,
            category = json.optString("category", ""),
            code = json.optString("code", "SYNC_ERROR"),
            message = json.optString("message", "Synchronization error")
        )
    }

    fun buildHeartbeatPing(ping: P2pHeartbeatPing): String = JSONObject()
        .put("type", TYPE_HEARTBEAT_PING)
        .put("requestId", ping.requestId)
        .put("parentId", ping.parentId)
        .put("childId", ping.childId)
        .put("authProof", ping.authProof)
        .put("ts", ping.timestampMs)
        .toString()

    fun parseHeartbeatPing(json: JSONObject): P2pHeartbeatPing = P2pHeartbeatPing(
        requestId = json.optString("requestId", ""),
        parentId = json.optString("parentId", ""),
        childId = json.optString("childId", ""),
        authProof = json.optString("authProof", ""),
        timestampMs = json.optLong("ts", 0L)
    )

    fun buildHeartbeatPong(pong: P2pHeartbeatPong): String = JSONObject()
        .put("type", TYPE_HEARTBEAT_PONG)
        .put("requestId", pong.requestId)
        .put("childId", pong.childId)
        .put("ts", pong.echoTimestampMs)
        .put("childTimeMs", pong.childTimeMs)
        .put("authProof", pong.authProof)
        .toString()

    fun parseHeartbeatPong(json: JSONObject): P2pHeartbeatPong = P2pHeartbeatPong(
        requestId = json.optString("requestId", ""),
        childId = json.optString("childId", ""),
        echoTimestampMs = json.optLong("ts", 0L),
        childTimeMs = json.optLong("childTimeMs", 0L),
        authProof = json.optString("authProof", "")
    )

    fun buildDeviceStatusReq(
        requestId: String,
        parentId: String,
        childId: String,
        authProof: String
    ): String = JSONObject()
        .put("type", TYPE_DEVICE_STATUS_REQ)
        .put("requestId", requestId)
        .put("parentId", parentId)
        .put("childId", childId)
        .put("authProof", authProof)
        .toString()

    fun buildDeviceStatusUpdate(status: P2pDeviceStatus): String = JSONObject()
        .put("type", TYPE_DEVICE_STATUS_UPDATE)
        .put("requestId", status.requestId)
        .put("childId", status.childId)
        .put("batteryLevel", status.batteryLevel)
        .put("isCharging", status.isCharging)
        .put("chargingState", status.chargingState)
        .put("plugType", status.plugType)
        .put("ts", status.timestampMs)
        .put("authProof", status.authProof)
        .toString()

    fun parseDeviceStatusUpdate(json: JSONObject): P2pDeviceStatus = P2pDeviceStatus(
        requestId = json.optString("requestId", ""),
        childId = json.optString("childId", ""),
        batteryLevel = json.optInt("batteryLevel", -1),
        isCharging = json.optBoolean("isCharging", false),
        chargingState = json.optString("chargingState", "UNKNOWN"),
        plugType = json.optString("plugType", "NONE"),
        timestampMs = json.optLong("ts", System.currentTimeMillis()),
        authProof = json.optString("authProof", "")
    )

    fun buildNotificationSyncRequest(
        requestId: String,
        parentId: String,
        childId: String,
        authProof: String,
        sinceTimestamp: Long = 0L,
        batchSize: Int = DEFAULT_SYNC_BATCH_SIZE
    ): String = JSONObject()
        .put("type", TYPE_NOTIF_SYNC_REQUEST)
        .put("requestId", requestId)
        .put("parentId", parentId)
        .put("childId", childId)
        .put("authProof", authProof)
        .put("sinceTimestamp", sinceTimestamp)
        .put("batchSize", batchSize.coerceIn(1, MAX_SYNC_BATCH_SIZE))
        .toString()

    fun buildNotificationSyncBatch(batch: P2pNotificationSyncBatch): String {
        val arr = JSONArray()
        for (r in batch.records) {
            arr.put(
                JSONObject()
                    .put("id", r.recordId)
                    .put("pkg", r.packageName)
                    .put("ti", r.title)
                    .put("tx", r.text)
                    .put("ts", r.timestamp)
            )
        }
        return JSONObject()
            .put("type", TYPE_NOTIF_SYNC_BATCH)
            .put("requestId", batch.requestId)
            .put("batchId", batch.batchId)
            .put("records", arr)
            .put("hasMore", batch.hasMore)
            .put("pendingRemaining", batch.pendingRemaining)
            .put("listenerEnabled", batch.listenerEnabled)
            .toString()
    }

    fun parseNotificationSyncBatch(json: JSONObject): P2pNotificationSyncBatch {
        val arr = json.optJSONArray("records") ?: JSONArray()
        val list = ArrayList<P2pNotificationRecord>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val recordId = obj.optString("id", "").trim()
            if (recordId.isEmpty()) continue
            list.add(
                P2pNotificationRecord(
                    recordId = recordId,
                    packageName = obj.optString("pkg", ""),
                    title = obj.optString("ti", ""),
                    text = obj.optString("tx", ""),
                    timestamp = obj.optLong("ts", 0L)
                )
            )
        }
        return P2pNotificationSyncBatch(
            requestId = json.optString("requestId", ""),
            batchId = json.optString("batchId", ""),
            records = list,
            hasMore = json.optBoolean("hasMore", false),
            pendingRemaining = json.optInt("pendingRemaining", 0),
            listenerEnabled = json.optBoolean("listenerEnabled", true)
        )
    }

    fun buildRemoteControlStatusReq(
        requestId: String,
        parentId: String,
        childId: String,
        authProof: String
    ): String = JSONObject()
        .put("type", TYPE_REMOTE_CTRL_STATUS_REQ)
        .put("requestId", requestId)
        .put("parentId", parentId)
        .put("childId", childId)
        .put("authProof", authProof)
        .toString()

    fun buildRemoteControlStateJson(state: P2pRemoteControlState): JSONObject = JSONObject()
        .put("requestId", state.requestId)
        .put("childId", state.childId)
        .put("flashlightOn", state.flashlightOn)
        .put("flashlightSupported", state.flashlightSupported)
        .put("ringerMode", state.ringerMode)
        .put("mediaVolume", state.mediaVolume)
        .put("mediaMaxVolume", state.mediaMaxVolume)
        .put("ringVolume", state.ringVolume)
        .put("ringMaxVolume", state.ringMaxVolume)
        .put("alarmVolume", state.alarmVolume)
        .put("alarmMaxVolume", state.alarmMaxVolume)
        .put("dndEnabled", state.dndEnabled)
        .put("dndPermissionGranted", state.dndPermissionGranted)
        .put("brightnessPercent", state.brightnessPercent)
        .put("autoBrightness", state.autoBrightness)
        .put("autoRotate", state.autoRotate)
        .put("screenTimeoutSec", state.screenTimeoutSec)
        .put("writeSettingsPermissionGranted", state.writeSettingsPermissionGranted)
        .put("screenInteractive", state.screenInteractive)
        .put("wifiEnabled", state.wifiEnabled)
        .put("bluetoothEnabled", state.bluetoothEnabled ?: JSONObject.NULL)
        .put("deviceAdminActive", state.deviceAdminActive)
        .put("accessibilityActive", state.accessibilityActive)
        .put("findPhoneRinging", state.findPhoneRinging)
        .put("ts", state.timestampMs)

    fun buildRemoteControlStatusRes(state: P2pRemoteControlState): String =
        buildRemoteControlStateJson(state)
            .put("type", TYPE_REMOTE_CTRL_STATUS_RES)
            .toString()

    fun parseRemoteControlState(json: JSONObject): P2pRemoteControlState = P2pRemoteControlState(
        requestId = json.optString("requestId", ""),
        childId = json.optString("childId", ""),
        flashlightOn = json.optBoolean("flashlightOn", false),
        flashlightSupported = json.optBoolean("flashlightSupported", false),
        ringerMode = json.optString("ringerMode", "NORMAL"),
        mediaVolume = json.optInt("mediaVolume", 0),
        mediaMaxVolume = json.optInt("mediaMaxVolume", 15).coerceAtLeast(1),
        ringVolume = json.optInt("ringVolume", 0),
        ringMaxVolume = json.optInt("ringMaxVolume", 7).coerceAtLeast(1),
        alarmVolume = json.optInt("alarmVolume", 0),
        alarmMaxVolume = json.optInt("alarmMaxVolume", 7).coerceAtLeast(1),
        dndEnabled = json.optBoolean("dndEnabled", false),
        dndPermissionGranted = json.optBoolean("dndPermissionGranted", false),
        brightnessPercent = json.optInt("brightnessPercent", 50).coerceIn(0, 100),
        autoBrightness = json.optBoolean("autoBrightness", false),
        autoRotate = json.optBoolean("autoRotate", false),
        screenTimeoutSec = json.optInt("screenTimeoutSec", 60),
        writeSettingsPermissionGranted = json.optBoolean("writeSettingsPermissionGranted", false),
        screenInteractive = json.optBoolean("screenInteractive", true),
        wifiEnabled = json.optBoolean("wifiEnabled", false),
        bluetoothEnabled = if (json.isNull("bluetoothEnabled")) null else json.optBoolean("bluetoothEnabled", false),
        deviceAdminActive = json.optBoolean("deviceAdminActive", false),
        accessibilityActive = json.optBoolean("accessibilityActive", false),
        findPhoneRinging = json.optBoolean("findPhoneRinging", false),
        timestampMs = json.optLong("ts", System.currentTimeMillis())
    )

    fun buildRemoteControlCmdReq(
        requestId: String,
        parentId: String,
        childId: String,
        authProof: String,
        command: String,
        params: JSONObject = JSONObject()
    ): String = JSONObject()
        .put("type", TYPE_REMOTE_CTRL_CMD_REQ)
        .put("requestId", requestId)
        .put("parentId", parentId)
        .put("childId", childId)
        .put("authProof", authProof)
        .put("command", command)
        .put("params", params)
        .toString()

    fun buildRemoteControlCmdRes(result: P2pRemoteControlResult): String = JSONObject()
        .put("type", TYPE_REMOTE_CTRL_CMD_RES)
        .put("requestId", result.requestId)
        .put("command", result.command)
        .put("success", result.success)
        .put("message", result.message)
        .put("state", result.updatedState?.let { buildRemoteControlStateJson(it) } ?: JSONObject.NULL)
        .toString()

    fun parseRemoteControlCmdRes(json: JSONObject): P2pRemoteControlResult {
        val stateObj = json.optJSONObject("state")
        return P2pRemoteControlResult(
            requestId = json.optString("requestId", ""),
            command = json.optString("command", ""),
            success = json.optBoolean("success", false),
            message = json.optString("message", ""),
            updatedState = stateObj?.let { parseRemoteControlState(it) }
        )
    }

    fun sha256Hex(digest: MessageDigest): String {
        val hash = digest.digest()
        val sb = StringBuilder(hash.size * 2)
        for (b in hash) {
            sb.append(String.format("%02x", b))
        }
        return sb.toString()
    }
}
