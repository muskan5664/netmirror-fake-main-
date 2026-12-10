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

    fun buildStorageStatusReq(): String =
        JSONObject().put("type", TYPE_STORAGE_STATUS_REQ).toString()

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
        pageSize: Int = DEFAULT_PAGE_SIZE
    ): String = JSONObject()
        .put("type", TYPE_LIST_DIR_REQ)
        .put("requestId", requestId)
        .put("path", path)
        .put("page", page)
        .put("pageSize", pageSize)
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
        chunkSize: Int = DEFAULT_CHUNK_SIZE
    ): String = JSONObject()
        .put("type", TYPE_FILE_GET_REQ)
        .put("transferId", normalizeTransferId(transferId))
        .put("path", path)
        .put("chunkSize", chunkSize.coerceIn(4096, MAX_CHUNK_SIZE))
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

    fun sha256Hex(digest: MessageDigest): String {
        val hash = digest.digest()
        val sb = StringBuilder(hash.size * 2)
        for (b in hash) {
            sb.append(String.format("%02x", b))
        }
        return sb.toString()
    }
}
