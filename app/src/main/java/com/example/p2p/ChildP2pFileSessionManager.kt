package com.example.p2p

import android.content.Context
import android.util.Log
import com.example.data.repository.ParentalSafetyRepository
import com.example.util.FileScanHelper
import com.example.webrtc.WebRtcManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.webrtc.DataChannel
import java.io.BufferedInputStream
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Runs inside Child's foreground service (`LocationTrackingService`) to answer incoming
 * WebRTC DataChannel P2P File Explorer sessions initiated by the Parent device.
 *
 * - Signaling (SDP Offer/Answer + ICE candidates) travels over Firestore `p2pFileSessions/{childId}`.
 * - Directory listings (metadata only) and chunked binary file bytes travel DIRECTLY over WebRTC DataChannel.
 * - Zero Firebase Storage, zero Base64 Firestore file transfers, zero LAN-only HTTP server.
 */
class ChildP2pFileSessionManager(
    private val context: Context,
    private val repository: ParentalSafetyRepository
) {
    companion object {
        private const val TAG = "ChildP2pFileManager"
        private const val STALE_SESSION_WINDOW_MS = 5 * 60_000L
        private const val BUFFER_WAIT_TIMEOUT_MS = 15_000L
    }

    private val appContext = context.applicationContext
    private val storageBrowser = SharedStorageBrowser.createForContext(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var observeJob: Job? = null
    private var activeChildId: String = ""

    @Volatile
    private var activeSessionId: String? = null

    @Volatile
    private var webRtcManager: WebRtcManager? = null

    private val processedParentCandidates = ConcurrentHashMap.newKeySet<String>()
    private val activeTransfers = ConcurrentHashMap<String, Job>()
    private val cancelledTransfers = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var bufferDrainSignal = CompletableDeferred<Unit>()

    private val sessionLock = Any()

    fun start(childId: String) {
        if (childId.isBlank()) return
        if (activeChildId == childId && observeJob?.isActive == true) return

        observeJob?.cancel()
        activeChildId = childId
        val startedAtMs = System.currentTimeMillis()

        observeJob = scope.launch {
            Log.d(TAG, "Observing P2P file signaling for childId=$childId")
            repository.observeP2pFileSession(childId)
                .catch { e -> Log.e(TAG, "Error observing p2pFileSessions: ${e.message}", e) }
                .collect { session ->
                    if (session == null || !session.active) {
                        if (activeSessionId != null) {
                            Log.d(TAG, "Parent closed P2P file session $activeSessionId; tearing down")
                            teardownActiveSession()
                        }
                        return@collect
                    }

                    val sid = session.sessionId
                    if (sid.isBlank() || session.offerSdp.isBlank()) return@collect

                    // Ignore ancient stale sessions from before process restart
                    if (activeSessionId == null &&
                        session.requestedAt > 0L &&
                        (startedAtMs - session.requestedAt) > STALE_SESSION_WINDOW_MS
                    ) {
                        Log.d(TAG, "Ignoring stale P2P session $sid")
                        return@collect
                    }

                    if (sid != activeSessionId) {
                        startAnswererSession(childId, sid, session.offerSdp)
                    }

                    // Feed any new Parent ICE candidates incrementally
                    val rtc = webRtcManager
                    if (rtc != null && sid == activeSessionId) {
                        for (cand in session.parentIceCandidates) {
                            val key = "${cand["sdpMid"]}|${cand["sdpMLineIndex"]}|${cand["candidate"] ?: cand["sdp"]}"
                            if (processedParentCandidates.add(key)) {
                                rtc.addRemoteIceCandidate(cand)
                            }
                        }
                    }
                }
        }
    }

    private fun startAnswererSession(childId: String, sessionId: String, offerSdp: String) {
        synchronized(sessionLock) {
            teardownActiveSessionLocked()
            activeSessionId = sessionId
            processedParentCandidates.clear()
            cancelledTransfers.clear()

            Log.d(TAG, "Starting WebRTC DataChannel answerer for sessionId=$sessionId")
            val rtc = WebRtcManager(appContext)
            webRtcManager = rtc

            rtc.onIceCandidatesBatchGenerated = { candidates ->
                if (activeSessionId == sessionId) {
                    val mapped = candidates.map { cand ->
                        mapOf(
                            "sdpMid" to (cand.sdpMid ?: "0"),
                            "sdpMLineIndex" to cand.sdpMLineIndex,
                            "candidate" to cand.sdp
                        )
                    }
                    scope.launch {
                        repository.sendP2pFileIceCandidates(
                            childId = childId,
                            sessionId = sessionId,
                            candidates = mapped,
                            isParent = false
                        )
                    }
                }
            }

            val dcObserver = object : DataChannel.Observer {
                override fun onBufferedAmountChange(previousAmount: Long) {
                    val current = rtc.getBufferedAmount()
                    if (current <= P2pFileProtocol.BUFFER_LOW_WATERMARK_BYTES) {
                        signalBufferDrained()
                    }
                }

                override fun onStateChange() {
                    val state = rtc.dataChannel?.state()
                    Log.d(TAG, "Child DataChannel state changed: $state (session=$sessionId)")
                    when (state) {
                        DataChannel.State.OPEN -> {
                            scope.launch {
                                repository.updateP2pFileSessionStatus(childId, sessionId, "CONNECTED")
                            }
                        }
                        DataChannel.State.CLOSED -> {
                            cancelAllTransfers()
                        }
                        else -> {}
                    }
                }

                override fun onMessage(buffer: DataChannel.Buffer) {
                    val data = buffer.data
                    val bytes = ByteArray(data.remaining())
                    data.get(bytes)

                    if (buffer.binary) {
                        // Responder only expects JSON control requests from Parent
                        return
                    }

                    val text = String(bytes, Charsets.UTF_8)
                    scope.launch {
                        handleControlMessage(rtc, sessionId, text)
                    }
                }
            }

            rtc.startDataChannelAnswerer(
                offerSdp = offerSdp,
                dataChannelObserver = dcObserver,
                onAnswerCreated = { answer ->
                    if (activeSessionId == sessionId) {
                        scope.launch {
                            repository.sendP2pFileAnswer(childId, sessionId, answer.description)
                            Log.d(TAG, "Published WebRTC P2P SDP Answer for session=$sessionId")
                        }
                    }
                },
                onError = { err ->
                    Log.e(TAG, "Answerer error for session=$sessionId: $err")
                    if (activeSessionId == sessionId) {
                        scope.launch {
                            repository.updateP2pFileSessionStatus(childId, sessionId, "FAILED", err)
                        }
                    }
                }
            )
        }
    }

    private fun handleControlMessage(rtc: WebRtcManager, sessionId: String, text: String) {
        if (activeSessionId != sessionId) return
        val json = try {
            JSONObject(text)
        } catch (e: Exception) {
            Log.w(TAG, "Malformed JSON control message: ${e.message}")
            return
        }

        when (json.optString("type")) {
            P2pFileProtocol.TYPE_PING -> {
                rtc.sendText(P2pFileProtocol.buildPong(json.optLong("ts", System.currentTimeMillis())))
            }

            P2pFileProtocol.TYPE_STORAGE_STATUS_REQ -> {
                val status = storageBrowser.getStorageStatus()
                rtc.sendText(P2pFileProtocol.buildStorageStatusRes(status))
            }

            P2pFileProtocol.TYPE_LIST_DIR_REQ -> {
                val requestId = json.optString("requestId", "")
                val path = json.optString("path", "")
                val page = json.optInt("page", 0)
                val pageSize = json.optInt("pageSize", P2pFileProtocol.DEFAULT_PAGE_SIZE)
                val dirPage = storageBrowser.listDirectory(
                    requestId = requestId,
                    requestedPath = path,
                    page = page,
                    pageSize = pageSize
                )
                rtc.sendText(P2pFileProtocol.buildListDirRes(dirPage))
            }

            P2pFileProtocol.TYPE_FILE_GET_REQ -> {
                val transferId = P2pFileProtocol.normalizeTransferId(json.optString("transferId", ""))
                val path = json.optString("path", "")
                val requestedChunkSize = json.optInt("chunkSize", P2pFileProtocol.DEFAULT_CHUNK_SIZE)
                    .coerceIn(4096, P2pFileProtocol.MAX_CHUNK_SIZE)

                if (transferId.isBlank()) return
                cancelledTransfers.remove(transferId)
                activeTransfers.remove(transferId)?.cancel()

                val job = scope.launch {
                    streamFileOverDataChannel(rtc, sessionId, transferId, path, requestedChunkSize)
                }
                activeTransfers[transferId] = job
            }

            P2pFileProtocol.TYPE_FILE_CANCEL -> {
                val transferId = P2pFileProtocol.normalizeTransferId(json.optString("transferId", ""))
                if (transferId.isNotBlank()) {
                    cancelledTransfers.add(transferId)
                    activeTransfers.remove(transferId)?.cancel()
                    Log.d(TAG, "Cancelled file transfer $transferId at parent request")
                }
            }
        }
    }

    private suspend fun streamFileOverDataChannel(
        rtc: WebRtcManager,
        sessionId: String,
        transferId: String,
        requestedPath: String,
        chunkSize: Int
    ) {
        try {
            val (file, errorPair) = storageBrowser.resolveReadableFile(requestedPath)
            if (file == null || errorPair != null) {
                val (code, message) = errorPair ?: ("FILE_ERROR" to "Unable to read requested file.")
                rtc.sendText(P2pFileProtocol.buildFileError(transferId, code, message))
                return
            }

            val totalSize = file.length()
            val totalChunks = P2pFileProtocol.calculateTotalChunks(totalSize, chunkSize)
            val mimeType = FileScanHelper.getFileMimeType(file.name)

            val meta = P2pFileMetadata(
                transferId = transferId,
                fileName = file.name,
                path = file.canonicalPath,
                mimeType = mimeType,
                totalSize = totalSize,
                chunkSize = chunkSize,
                totalChunks = totalChunks
            )

            if (!rtc.sendText(P2pFileProtocol.buildFileMeta(meta))) {
                Log.w(TAG, "Failed to send FILE_META for transferId=$transferId (DataChannel not open)")
                return
            }

            val digest = MessageDigest.getInstance("SHA-256")
            var chunkIndex = 0
            var totalBytesSent = 0L

            if (totalSize > 0L) {
                BufferedInputStream(FileInputStream(file), chunkSize * 2).use { input ->
                    val readBuffer = ByteArray(chunkSize)
                    while (scope.isActive && activeSessionId == sessionId) {
                        if (cancelledTransfers.contains(transferId)) {
                            Log.d(TAG, "Stopping cancelled transfer $transferId at chunk $chunkIndex")
                            return
                        }
                        if (!rtc.isDataChannelOpen()) {
                            Log.w(TAG, "DataChannel closed mid-transfer for $transferId")
                            return
                        }

                        // Respect DataChannel bufferedAmount backpressure before reading/sending next chunk
                        if (!waitForBufferDrain(rtc, transferId, sessionId)) {
                            if (!cancelledTransfers.contains(transferId) && rtc.isDataChannelOpen()) {
                                rtc.sendText(
                                    P2pFileProtocol.buildFileError(
                                        transferId,
                                        "BACKPRESSURE_TIMEOUT",
                                        "Transfer stalled while waiting for P2P network buffer to drain."
                                    )
                                )
                            }
                            return
                        }

                        val bytesRead = input.read(readBuffer)
                        if (bytesRead <= 0) break

                        digest.update(readBuffer, 0, bytesRead)
                        val frame = P2pFileProtocol.encodeChunkFrame(
                            transferId = transferId,
                            chunkIndex = chunkIndex,
                            totalChunks = totalChunks,
                            payload = readBuffer,
                            payloadLength = bytesRead
                        )

                        var sent = rtc.sendBinary(frame)
                        if (!sent && rtc.isDataChannelOpen() && !cancelledTransfers.contains(transferId)) {
                            // Brief retry once buffer drains
                            delay(40L)
                            sent = rtc.sendBinary(frame)
                        }

                        if (!sent) {
                            if (rtc.isDataChannelOpen()) {
                                rtc.sendText(
                                    P2pFileProtocol.buildFileError(
                                        transferId,
                                        "SEND_FAILED",
                                        "Failed sending file chunk $chunkIndex over DataChannel."
                                    )
                                )
                            }
                            return
                        }

                        chunkIndex++
                        totalBytesSent += bytesRead
                    }
                }
            }

            if (cancelledTransfers.contains(transferId) || activeSessionId != sessionId || !rtc.isDataChannelOpen()) {
                return
            }

            // Wait briefly for trailing chunks to flush before sending completion control frame
            waitForBufferDrain(rtc, transferId, sessionId)

            val sha256 = P2pFileProtocol.sha256Hex(digest)
            val complete = P2pFileComplete(
                transferId = transferId,
                totalChunks = chunkIndex,
                totalBytesSent = totalBytesSent,
                sha256 = sha256
            )
            rtc.sendText(P2pFileProtocol.buildFileComplete(complete))
            Log.d(TAG, "Completed P2P transfer $transferId: $totalBytesSent bytes in $chunkIndex chunks (sha256=${sha256.take(12)}...)")
        } catch (se: SecurityException) {
            Log.w(TAG, "Storage permission revoked during transfer $transferId: ${se.message}")
            rtc.sendText(
                P2pFileProtocol.buildFileError(
                    transferId,
                    "PERMISSION_DENIED",
                    "Storage permission was revoked on the child device during transfer."
                )
            )
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.e(TAG, "File transfer error ($transferId): ${e.message}", e)
            rtc.sendText(
                P2pFileProtocol.buildFileError(
                    transferId,
                    "IO_ERROR",
                    e.message ?: "Error reading file on child device."
                )
            )
        } finally {
            activeTransfers.remove(transferId)
            cancelledTransfers.remove(transferId)
        }
    }

    private suspend fun waitForBufferDrain(
        rtc: WebRtcManager,
        transferId: String,
        sessionId: String
    ): Boolean {
        if (rtc.getBufferedAmount() <= P2pFileProtocol.BUFFER_HIGH_WATERMARK_BYTES) {
            return true
        }
        val deadline = System.currentTimeMillis() + BUFFER_WAIT_TIMEOUT_MS
        while (rtc.getBufferedAmount() > P2pFileProtocol.BUFFER_LOW_WATERMARK_BYTES) {
            if (cancelledTransfers.contains(transferId) ||
                activeSessionId != sessionId ||
                !rtc.isDataChannelOpen()
            ) {
                return false
            }
            if (System.currentTimeMillis() > deadline) {
                return false
            }
            val waiter = bufferDrainSignal
            withTimeoutOrNull(25L) {
                waiter.await()
            }
            if (waiter.isCompleted) {
                bufferDrainSignal = CompletableDeferred()
            }
        }
        return true
    }

    private fun signalBufferDrained() {
        val current = bufferDrainSignal
        if (!current.isCompleted) {
            current.complete(Unit)
        }
    }

    private fun cancelAllTransfers() {
        activeTransfers.values.forEach { it.cancel() }
        activeTransfers.clear()
        cancelledTransfers.clear()
        signalBufferDrained()
    }

    private fun teardownActiveSession() {
        synchronized(sessionLock) {
            teardownActiveSessionLocked()
        }
    }

    private fun teardownActiveSessionLocked() {
        activeSessionId = null
        cancelAllTransfers()
        processedParentCandidates.clear()
        try {
            webRtcManager?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Error closing child P2P WebRtcManager: ${e.message}")
        }
        webRtcManager = null
    }

    fun stop() {
        observeJob?.cancel()
        observeJob = null
        activeChildId = ""
        teardownActiveSession()
    }

    fun destroy() {
        stop()
        scope.cancel()
    }
}
