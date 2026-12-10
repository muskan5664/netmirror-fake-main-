package com.example.p2p

import android.content.Context
import android.util.Log
import com.example.data.model.Child
import com.example.data.repository.ParentalSafetyRepository
import com.example.webrtc.WebRtcManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.webrtc.DataChannel
import org.webrtc.PeerConnection
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class P2pDownloadStatus {
    REQUESTING,
    TRANSFERRING,
    VERIFYING,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class P2pDownloadState(
    val transferId: String,
    val item: P2pFileItem,
    val receivedBytes: Long = 0L,
    val totalBytes: Long = item.sizeBytes,
    val receivedChunks: Int = 0,
    val totalChunks: Int = 0,
    val status: P2pDownloadStatus = P2pDownloadStatus.REQUESTING,
    val errorMessage: String? = null,
    val savedResult: SavedDownloadResult? = null
)

/**
 * Parent-side WebRTC DataChannel P2P File Explorer client.
 *
 * - Establishes a direct STUN-only (`stun:stun.l.google.com:19302`) WebRTC DataChannel
 *   using Firestore (`p2pFileSessions/{childId}`) exclusively for SDP/ICE signaling.
 * - Handles directory browsing with pagination (metadata only) and chunked binary file
 *   downloads with byte-count + SHA-256 integrity verification and Android-compatible saving.
 * - Never falls back to fake local storage, LAN-only HTTP, Firebase Storage, or Base64 Firestore transfers.
 */
class ParentP2pFileClient(
    context: Context,
    private val childId: String,
    private val parentId: String,
    private val repository: ParentalSafetyRepository
) {
    companion object {
        private const val TAG = "ParentP2pFileClient"
        private const val ANSWER_TIMEOUT_MS = 12_000L
        private const val ICE_CONNECT_TIMEOUT_MS = 18_000L
        private const val DIR_REQUEST_TIMEOUT_MS = 10_000L
        private const val TRANSFER_STALL_TIMEOUT_MS = 20_000L
        private const val MAX_AUTO_RECONNECTS = 2
    }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _connectionState = MutableStateFlow(P2pConnectionState.CONNECTING)
    val connectionState: StateFlow<P2pConnectionState> = _connectionState.asStateFlow()

    private val _connectionDetail = MutableStateFlow("Creating direct P2P WebRTC offer (STUN)...")
    val connectionDetail: StateFlow<String> = _connectionDetail.asStateFlow()

    private val _storageStatus = MutableStateFlow<P2pStorageStatus?>(null)
    val storageStatus: StateFlow<P2pStorageStatus?> = _storageStatus.asStateFlow()

    private val _currentPath = MutableStateFlow("")
    val currentPath: StateFlow<String> = _currentPath.asStateFlow()

    private val _parentPath = MutableStateFlow<String?>(null)
    val parentPath: StateFlow<String?> = _parentPath.asStateFlow()

    private val _rootPath = MutableStateFlow("")
    val rootPath: StateFlow<String> = _rootPath.asStateFlow()

    private val _entries = MutableStateFlow<List<P2pFileItem>>(emptyList())
    val entries: StateFlow<List<P2pFileItem>> = _entries.asStateFlow()

    private val _isLoadingDir = MutableStateFlow(false)
    val isLoadingDir: StateFlow<Boolean> = _isLoadingDir.asStateFlow()

    private val _isLoadingMore = MutableStateFlow(false)
    val isLoadingMore: StateFlow<Boolean> = _isLoadingMore.asStateFlow()

    private val _hasMorePages = MutableStateFlow(false)
    val hasMorePages: StateFlow<Boolean> = _hasMorePages.asStateFlow()

    private val _totalItemCount = MutableStateFlow(0)
    val totalItemCount: StateFlow<Int> = _totalItemCount.asStateFlow()

    private val _directoryError = MutableStateFlow<String?>(null)
    val directoryError: StateFlow<String?> = _directoryError.asStateFlow()

    private val _permissionDenied = MutableStateFlow(false)
    val permissionDenied: StateFlow<Boolean> = _permissionDenied.asStateFlow()

    private val _activeDownload = MutableStateFlow<P2pDownloadState?>(null)
    val activeDownload: StateFlow<P2pDownloadState?> = _activeDownload.asStateFlow()

    @Volatile
    private var isClosed = false

    @Volatile
    private var currentSessionId: String = ""

    @Volatile
    private var webRtcManager: WebRtcManager? = null

    @Volatile
    private var answerReceived = false

    @Volatile
    private var wasEverConnected = false

    @Volatile
    private var reconnectAttempts = 0

    @Volatile
    private var lastChildSnapshot: Child? = null

    private var childInfoJob: Job? = null
    private var signalingJob: Job? = null
    private var iceObserverJob: Job? = null
    private var answerTimeoutJob: Job? = null
    private var iceConnectTimeoutJob: Job? = null
    private var disconnectGraceJob: Job? = null
    private var reconnectJob: Job? = null
    private var dirTimeoutJob: Job? = null
    private var transferWatchdogJob: Job? = null

    private val processedChildCandidates = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var activeDirRequestId: String? = null

    @Volatile
    private var activeDirAppend: Boolean = false

    @Volatile
    private var currentPage: Int = 0

    private class ActiveIncomingTransfer(
        val transferId: String,
        val item: P2pFileItem,
        val tempFile: File,
        val outputStream: BufferedOutputStream,
        val digest: MessageDigest,
        @Volatile var meta: P2pFileMetadata? = null,
        @Volatile var expectedNextChunk: Int = 0,
        @Volatile var receivedBytes: Long = 0L,
        @Volatile var receivedChunks: Int = 0,
        @Volatile var lastActivityAtMs: Long = System.currentTimeMillis()
    )

    private val transferLock = Any()

    @Volatile
    private var incomingTransfer: ActiveIncomingTransfer? = null

    init {
        childInfoJob = scope.launch {
            repository.getChildInfo(childId)
                .catch { e -> Log.w(TAG, "Child info observe notice: ${e.message}") }
                .collect { child -> lastChildSnapshot = child }
        }
    }

    fun connect(isManualRetry: Boolean = false) {
        if (isClosed) return
        if (isManualRetry) {
            reconnectAttempts = 0
        }
        startConnectionAttempt(isReconnect = !isManualRetry && wasEverConnected)
    }

    private fun startConnectionAttempt(isReconnect: Boolean) {
        if (isClosed) return

        teardownConnectionOnly()

        val sessionId = UUID.randomUUID().toString()
        currentSessionId = sessionId
        answerReceived = false
        processedChildCandidates.clear()

        _connectionState.value = if (isReconnect) {
            P2pConnectionState.RECONNECTING
        } else {
            P2pConnectionState.CONNECTING
        }
        _connectionDetail.value = if (isReconnect) {
            "Connection dropped. Re-establishing direct WebRTC P2P session..."
        } else {
            "Sending WebRTC Offer via Firestore signaling (STUN: stun.l.google.com:19302)..."
        }

        val rtc = WebRtcManager(appContext)
        webRtcManager = rtc

        rtc.onIceCandidatesBatchGenerated = { candidates ->
            if (!isClosed && currentSessionId == sessionId) {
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
                        isParent = true
                    )
                }
            }
        }

        val dcObserver = object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}

            override fun onStateChange() {
                if (isClosed || currentSessionId != sessionId) return
                val state = rtc.dataChannel?.state()
                Log.d(TAG, "Parent DataChannel state: $state (session=$sessionId)")
                when (state) {
                    DataChannel.State.OPEN -> {
                        cancelConnectionTimeouts()
                        disconnectGraceJob?.cancel()
                        reconnectAttempts = 0
                        wasEverConnected = true
                        _connectionState.value = P2pConnectionState.CONNECTED_DIRECT
                        _connectionDetail.value = "Direct P2P DataChannel active (STUN: stun.l.google.com:19302)"
                        scope.launch {
                            rtc.sendText(P2pFileProtocol.buildStorageStatusReq())
                            browseDirectory(_currentPath.value, page = 0, append = false)
                        }
                    }
                    DataChannel.State.CLOSED -> {
                        handleUnexpectedDrop(sessionId, "P2P DataChannel closed.")
                    }
                    else -> {}
                }
            }

            override fun onMessage(buffer: DataChannel.Buffer) {
                if (isClosed || currentSessionId != sessionId) return
                val data = buffer.data
                val bytes = ByteArray(data.remaining())
                data.get(bytes)

                if (buffer.binary) {
                    handleIncomingBinaryFrame(bytes)
                } else {
                    val text = String(bytes, Charsets.UTF_8)
                    scope.launch {
                        handleIncomingControlMessage(text)
                    }
                }
            }
        }

        // Watch WebRTC ICE state changes
        iceObserverJob = scope.launch {
            rtc.iceConnectionState.collect { iceState ->
                if (isClosed || currentSessionId != sessionId) return@collect
                Log.d(TAG, "Parent ICE state: $iceState")
                when (iceState) {
                    PeerConnection.IceConnectionState.CHECKING -> {
                        if (_connectionState.value != P2pConnectionState.CONNECTED_DIRECT) {
                            _connectionDetail.value = "Testing direct STUN P2P network routes (ICE checking)..."
                        }
                    }
                    PeerConnection.IceConnectionState.CONNECTED,
                    PeerConnection.IceConnectionState.COMPLETED -> {
                        disconnectGraceJob?.cancel()
                        if (rtc.isDataChannelOpen()) {
                            _connectionState.value = P2pConnectionState.CONNECTED_DIRECT
                            _connectionDetail.value = "Direct P2P DataChannel active (STUN: stun.l.google.com:19302)"
                        }
                    }
                    PeerConnection.IceConnectionState.DISCONNECTED -> {
                        if (_connectionState.value == P2pConnectionState.CONNECTED_DIRECT) {
                            _connectionState.value = P2pConnectionState.RECONNECTING
                            _connectionDetail.value = "Network interrupted. Waiting for ICE recovery..."
                            disconnectGraceJob?.cancel()
                            disconnectGraceJob = scope.launch {
                                delay(3_500L)
                                if (!isClosed && currentSessionId == sessionId && !rtc.isDataChannelOpen()) {
                                    handleUnexpectedDrop(sessionId, "Direct P2P network route disconnected.")
                                }
                            }
                        }
                    }
                    PeerConnection.IceConnectionState.FAILED -> {
                        handleIceFailure(
                            sessionId,
                            "Direct STUN-only P2P connection failed (ICE FAILED). One or both networks may be behind symmetric NAT or a strict firewall blocking direct peer-to-peer traffic."
                        )
                    }
                    else -> {}
                }
            }
        }

        // Start Firestore signaling listener BEFORE publishing offer so answer/ICE are never missed
        signalingJob = scope.launch {
            repository.observeP2pFileSession(childId)
                .catch { e -> Log.e(TAG, "Signaling observe error: ${e.message}", e) }
                .collect { session ->
                    if (isClosed || session == null || session.sessionId != sessionId) return@collect

                    if (session.answerSdp.isNotBlank() && !answerReceived) {
                        answerReceived = true
                        answerTimeoutJob?.cancel()
                        _connectionDetail.value = "Child answered! Negotiating direct STUN P2P route..."
                        rtc.handleRemoteAnswer(session.answerSdp)
                        startIceConnectTimeout(sessionId)
                    }

                    for (cand in session.childIceCandidates) {
                        val key = "${cand["sdpMid"]}|${cand["sdpMLineIndex"]}|${cand["candidate"] ?: cand["sdp"]}"
                        if (processedChildCandidates.add(key)) {
                            rtc.addRemoteIceCandidate(cand)
                        }
                    }

                    if (session.status == "FAILED" && session.errorMessage.isNotBlank()) {
                        handleIceFailure(sessionId, "Child device signaling error: ${session.errorMessage}")
                    }
                }
        }

        rtc.startDataChannelOfferer(
            channelLabel = P2pFileProtocol.DATA_CHANNEL_LABEL,
            dataChannelObserver = dcObserver,
            onLocalOfferCreated = { offer ->
                if (isClosed || currentSessionId != sessionId) return@startDataChannelOfferer
                scope.launch {
                    try {
                        repository.startP2pFileSession(
                            childId = childId,
                            sessionId = sessionId,
                            parentId = parentId,
                            offerSdp = offer.description
                        )
                        _connectionDetail.value = "Waiting for Child device to answer signaling..."
                        startAnswerTimeout(sessionId)
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed publishing P2P offer: ${e.message}", e)
                        _connectionState.value = P2pConnectionState.CONNECTION_FAILED
                        _connectionDetail.value = e.message ?: "Failed to publish WebRTC signaling offer to Firestore."
                    }
                }
            },
            onError = { err ->
                if (isClosed || currentSessionId != sessionId) return@startDataChannelOfferer
                _connectionState.value = P2pConnectionState.CONNECTION_FAILED
                _connectionDetail.value = err
            }
        )
    }

    private fun startAnswerTimeout(sessionId: String) {
        answerTimeoutJob?.cancel()
        answerTimeoutJob = scope.launch {
            delay(ANSWER_TIMEOUT_MS)
            if (isClosed || currentSessionId != sessionId || answerReceived) return@launch
            teardownConnectionOnly()
            val child = lastChildSnapshot
            val offlineNote = if (child != null && !child.isOnline) {
                "Child device is currently offline. Make sure the Child app is running and connected to the internet."
            } else {
                "Child device did not answer signaling within ${ANSWER_TIMEOUT_MS / 1000}s. The Child app may be stopped, offline, or paused by Android battery restrictions."
            }
            _connectionState.value = P2pConnectionState.CHILD_OFFLINE
            _connectionDetail.value = offlineNote
        }
    }

    private fun startIceConnectTimeout(sessionId: String) {
        iceConnectTimeoutJob?.cancel()
        iceConnectTimeoutJob = scope.launch {
            delay(ICE_CONNECT_TIMEOUT_MS)
            if (isClosed || currentSessionId != sessionId) return@launch
            if (webRtcManager?.isDataChannelOpen() == true) return@launch
            handleIceFailure(
                sessionId,
                "Child answered signaling, but STUN-only direct P2P could not connect within ${ICE_CONNECT_TIMEOUT_MS / 1000}s. Symmetric NAT or a carrier/corporate firewall may block STUN-only P2P connections."
            )
        }
    }

    private fun handleIceFailure(sessionId: String, reason: String) {
        if (isClosed || currentSessionId != sessionId) return
        cancelConnectionTimeouts()
        failActiveTransferIfAny("Connection lost: $reason")
        if (wasEverConnected && reconnectAttempts < MAX_AUTO_RECONNECTS) {
            scheduleAutoReconnect(reason)
        } else {
            teardownConnectionOnly()
            _connectionState.value = P2pConnectionState.CONNECTION_FAILED
            _connectionDetail.value = reason
        }
    }

    private fun handleUnexpectedDrop(sessionId: String, reason: String) {
        if (isClosed || currentSessionId != sessionId) return
        cancelConnectionTimeouts()
        failActiveTransferIfAny("Transfer interrupted: $reason")
        if (reconnectAttempts < MAX_AUTO_RECONNECTS) {
            scheduleAutoReconnect(reason)
        } else {
            teardownConnectionOnly()
            _connectionState.value = P2pConnectionState.CONNECTION_FAILED
            _connectionDetail.value = "$reason Automatic reconnection failed."
        }
    }

    private fun scheduleAutoReconnect(reason: String) {
        reconnectJob?.cancel()
        reconnectAttempts++
        val attempt = reconnectAttempts
        val backoffMs = 1500L * attempt
        _connectionState.value = P2pConnectionState.RECONNECTING
        _connectionDetail.value = "$reason Reconnecting (attempt $attempt/$MAX_AUTO_RECONNECTS)..."
        reconnectJob = scope.launch {
            delay(backoffMs)
            if (!isClosed) {
                startConnectionAttempt(isReconnect = true)
            }
        }
    }

    fun browseDirectory(path: String, page: Int = 0, append: Boolean = false) {
        val rtc = webRtcManager
        if (rtc == null || !rtc.isDataChannelOpen()) {
            _directoryError.value = "Not connected to child device."
            return
        }

        val reqId = UUID.randomUUID().toString().take(12)
        activeDirRequestId = reqId
        activeDirAppend = append
        currentPage = page
        _directoryError.value = null
        if (append) {
            _isLoadingMore.value = true
        } else {
            _isLoadingDir.value = true
            _permissionDenied.value = false
        }

        val sent = rtc.sendText(
            P2pFileProtocol.buildListDirReq(
                requestId = reqId,
                path = path,
                page = page,
                pageSize = P2pFileProtocol.DEFAULT_PAGE_SIZE
            )
        )
        if (!sent) {
            _isLoadingDir.value = false
            _isLoadingMore.value = false
            _directoryError.value = "Failed to send browse request over DataChannel."
            return
        }

        dirTimeoutJob?.cancel()
        dirTimeoutJob = scope.launch {
            delay(DIR_REQUEST_TIMEOUT_MS)
            if (activeDirRequestId == reqId) {
                _isLoadingDir.value = false
                _isLoadingMore.value = false
                _directoryError.value = "Timed out waiting for folder listing from child device."
            }
        }
    }

    fun navigateUp(): Boolean {
        val parent = _parentPath.value ?: return false
        browseDirectory(parent, page = 0, append = false)
        return true
    }

    fun refresh() {
        if (_connectionState.value != P2pConnectionState.CONNECTED_DIRECT) {
            connect(isManualRetry = true)
            return
        }
        webRtcManager?.sendText(P2pFileProtocol.buildStorageStatusReq())
        browseDirectory(_currentPath.value, page = 0, append = false)
    }

    fun loadNextPage() {
        if (_isLoadingMore.value || !_hasMorePages.value) return
        browseDirectory(_currentPath.value, page = currentPage + 1, append = true)
    }

    fun downloadFile(item: P2pFileItem) {
        if (item.isDirectory) return
        val rtc = webRtcManager
        if (rtc == null || !rtc.isDataChannelOpen()) {
            _activeDownload.value = P2pDownloadState(
                transferId = "",
                item = item,
                status = P2pDownloadStatus.FAILED,
                errorMessage = "Cannot download while disconnected from child device."
            )
            return
        }

        // Cancel any previous in-flight transfer first
        cancelActiveTransferInternal(sendCancelFrame = true, markCancelled = false)

        val transferId = P2pFileProtocol.normalizeTransferId(UUID.randomUUID().toString())
        val tempFile = File(appContext.cacheDir, "p2p_dl_$transferId.part")
        if (tempFile.exists()) tempFile.delete()

        try {
            val outStream = BufferedOutputStream(FileOutputStream(tempFile), 64 * 1024)
            val digest = MessageDigest.getInstance("SHA-256")
            val active = ActiveIncomingTransfer(
                transferId = transferId,
                item = item,
                tempFile = tempFile,
                outputStream = outStream,
                digest = digest
            )
            synchronized(transferLock) {
                incomingTransfer = active
            }

            _activeDownload.value = P2pDownloadState(
                transferId = transferId,
                item = item,
                totalBytes = item.sizeBytes,
                totalChunks = P2pFileProtocol.calculateTotalChunks(item.sizeBytes, P2pFileProtocol.DEFAULT_CHUNK_SIZE),
                status = P2pDownloadStatus.REQUESTING
            )

            val sent = rtc.sendText(
                P2pFileProtocol.buildFileGetReq(
                    transferId = transferId,
                    path = item.path,
                    chunkSize = P2pFileProtocol.DEFAULT_CHUNK_SIZE
                )
            )
            if (!sent) {
                failActiveTransferIfAny("Failed to send download request over DataChannel.")
                return
            }

            startTransferWatchdog(transferId)
        } catch (e: Exception) {
            tempFile.delete()
            _activeDownload.value = P2pDownloadState(
                transferId = transferId,
                item = item,
                status = P2pDownloadStatus.FAILED,
                errorMessage = "Unable to prepare local download cache: ${e.message}"
            )
        }
    }

    fun cancelDownload() {
        cancelActiveTransferInternal(sendCancelFrame = true, markCancelled = true)
    }

    fun retryDownload() {
        val lastItem = _activeDownload.value?.item ?: return
        if (webRtcManager?.isDataChannelOpen() == true) {
            downloadFile(lastItem)
        } else {
            connect(isManualRetry = true)
        }
    }

    fun dismissCompletedDownload() {
        val current = _activeDownload.value ?: return
        if (current.status == P2pDownloadStatus.COMPLETED ||
            current.status == P2pDownloadStatus.FAILED ||
            current.status == P2pDownloadStatus.CANCELLED
        ) {
            _activeDownload.value = null
        }
    }

    private fun handleIncomingControlMessage(text: String) {
        val json = try {
            JSONObject(text)
        } catch (e: Exception) {
            Log.w(TAG, "Malformed JSON from child: ${e.message}")
            return
        }

        when (json.optString("type")) {
            P2pFileProtocol.TYPE_STORAGE_STATUS_RES -> {
                val status = P2pFileProtocol.parseStorageStatusRes(json)
                _storageStatus.value = status
                if (status.rootPath.isNotBlank() && _rootPath.value.isBlank()) {
                    _rootPath.value = status.rootPath
                }
            }

            P2pFileProtocol.TYPE_LIST_DIR_RES -> {
                val page = P2pFileProtocol.parseListDirRes(json)
                if (activeDirRequestId != null && page.requestId != activeDirRequestId) {
                    return
                }
                dirTimeoutJob?.cancel()
                activeDirRequestId = null
                _isLoadingDir.value = false
                _isLoadingMore.value = false

                if (page.rootPath.isNotBlank()) _rootPath.value = page.rootPath
                _currentPath.value = page.path
                _parentPath.value = page.parentPath
                _permissionDenied.value = page.permissionDenied
                _directoryError.value = page.error
                _totalItemCount.value = page.totalCount
                _hasMorePages.value = page.hasMore

                if (activeDirAppend) {
                    val existingPaths = _entries.value.mapTo(HashSet()) { it.path }
                    val merged = _entries.value + page.entries.filter { it.path !in existingPaths }
                    _entries.value = merged
                } else {
                    _entries.value = page.entries
                }
            }

            P2pFileProtocol.TYPE_FILE_META -> {
                val meta = P2pFileProtocol.parseFileMeta(json)
                synchronized(transferLock) {
                    val active = incomingTransfer
                    if (active == null || active.transferId != meta.transferId) return
                    active.meta = meta
                    active.lastActivityAtMs = System.currentTimeMillis()
                    _activeDownload.value = _activeDownload.value?.copy(
                        totalBytes = meta.totalSize,
                        totalChunks = meta.totalChunks,
                        status = P2pDownloadStatus.TRANSFERRING
                    )
                }
            }

            P2pFileProtocol.TYPE_FILE_COMPLETE -> {
                val complete = P2pFileProtocol.parseFileComplete(json)
                finalizeIncomingTransfer(complete)
            }

            P2pFileProtocol.TYPE_FILE_ERROR -> {
                val transferId = json.optString("transferId", "")
                val message = json.optString("message", "Child failed to send file.")
                val activeId = incomingTransfer?.transferId
                if (activeId != null && (transferId.isBlank() || transferId == activeId)) {
                    failActiveTransferIfAny(message)
                }
            }
        }
    }

    private fun handleIncomingBinaryFrame(bytes: ByteArray) {
        val frame = P2pFileProtocol.decodeChunkFrame(bytes) ?: return
        synchronized(transferLock) {
            val active = incomingTransfer ?: return
            if (active.transferId != frame.transferId) return

            if (frame.chunkIndex != active.expectedNextChunk) {
                failActiveTransferLocked(
                    "Integrity error: expected chunk ${active.expectedNextChunk} but received ${frame.chunkIndex}."
                )
                return
            }

            try {
                if (frame.payload.isNotEmpty()) {
                    active.outputStream.write(frame.payload)
                    active.digest.update(frame.payload)
                    active.receivedBytes += frame.payload.size
                }
                active.expectedNextChunk++
                active.receivedChunks++
                active.lastActivityAtMs = System.currentTimeMillis()

                val totalChunks = frame.totalChunks.coerceAtLeast(active.meta?.totalChunks ?: 0)
                if (active.receivedChunks % 4 == 0 || active.receivedChunks >= totalChunks) {
                    _activeDownload.value = _activeDownload.value?.copy(
                        receivedBytes = active.receivedBytes,
                        receivedChunks = active.receivedChunks,
                        totalChunks = totalChunks,
                        status = P2pDownloadStatus.TRANSFERRING
                    )
                }
            } catch (e: Exception) {
                failActiveTransferLocked("Failed writing downloaded chunk to disk: ${e.message}")
            }
        }
    }

    private fun finalizeIncomingTransfer(complete: P2pFileComplete) {
        val active: ActiveIncomingTransfer
        synchronized(transferLock) {
            val current = incomingTransfer
            if (current == null || current.transferId != complete.transferId) return
            incomingTransfer = null
            active = current
        }
        transferWatchdogJob?.cancel()

        _activeDownload.value = _activeDownload.value?.copy(
            receivedBytes = active.receivedBytes,
            receivedChunks = active.receivedChunks,
            totalChunks = complete.totalChunks,
            status = P2pDownloadStatus.VERIFYING
        )

        try {
            active.outputStream.flush()
            active.outputStream.close()

            val expectedSize = active.meta?.totalSize ?: complete.totalBytesSent
            if (active.receivedChunks != complete.totalChunks) {
                throw IllegalStateException(
                    "Incomplete transfer: received ${active.receivedChunks}/${complete.totalChunks} chunks."
                )
            }
            if (active.receivedBytes != complete.totalBytesSent || active.receivedBytes != expectedSize) {
                throw IllegalStateException(
                    "File size verification failed: received ${active.receivedBytes} bytes, expected $expectedSize bytes."
                )
            }

            val computedSha = P2pFileProtocol.sha256Hex(active.digest)
            if (complete.sha256.isNotBlank() && !computedSha.equals(complete.sha256, ignoreCase = true)) {
                throw IllegalStateException("File integrity verification failed (SHA-256 mismatch).")
            }

            val fileName = active.meta?.fileName ?: active.item.name
            val mimeType = active.meta?.mimeType ?: active.item.mimeType
            val saved = DownloadedFileSaver.saveVerifiedTempFile(
                context = appContext,
                tempFile = active.tempFile,
                originalFileName = fileName,
                mimeType = mimeType
            )

            _activeDownload.value = _activeDownload.value?.copy(
                receivedBytes = active.receivedBytes,
                totalBytes = expectedSize,
                receivedChunks = active.receivedChunks,
                totalChunks = complete.totalChunks,
                status = P2pDownloadStatus.COMPLETED,
                errorMessage = null,
                savedResult = saved
            )
            Log.d(TAG, "Verified & saved P2P download: ${saved.displayLocation} (${saved.sizeBytes} bytes)")
        } catch (e: Exception) {
            Log.e(TAG, "Download verification/save failed: ${e.message}", e)
            _activeDownload.value = _activeDownload.value?.copy(
                status = P2pDownloadStatus.FAILED,
                errorMessage = e.message ?: "Download verification failed."
            )
        } finally {
            try {
                active.tempFile.delete()
            } catch (_: Exception) {}
        }
    }

    private fun startTransferWatchdog(transferId: String) {
        transferWatchdogJob?.cancel()
        transferWatchdogJob = scope.launch {
            while (true) {
                delay(2_500L)
                val active = incomingTransfer
                if (active == null || active.transferId != transferId) return@launch
                if (System.currentTimeMillis() - active.lastActivityAtMs > TRANSFER_STALL_TIMEOUT_MS) {
                    failActiveTransferIfAny("Transfer timed out waiting for data from child device.")
                    return@launch
                }
            }
        }
    }

    private fun failActiveTransferIfAny(reason: String) {
        synchronized(transferLock) {
            failActiveTransferLocked(reason)
        }
    }

    private fun failActiveTransferLocked(reason: String) {
        val active = incomingTransfer ?: return
        incomingTransfer = null
        transferWatchdogJob?.cancel()
        try {
            active.outputStream.close()
        } catch (_: Exception) {}
        try {
            active.tempFile.delete()
        } catch (_: Exception) {}

        _activeDownload.value = _activeDownload.value?.copy(
            status = P2pDownloadStatus.FAILED,
            errorMessage = reason
        )
    }

    private fun cancelActiveTransferInternal(sendCancelFrame: Boolean, markCancelled: Boolean) {
        val active: ActiveIncomingTransfer?
        synchronized(transferLock) {
            active = incomingTransfer
            incomingTransfer = null
        }
        transferWatchdogJob?.cancel()

        if (active != null) {
            if (sendCancelFrame) {
                webRtcManager?.sendText(P2pFileProtocol.buildFileCancel(active.transferId))
            }
            try {
                active.outputStream.close()
            } catch (_: Exception) {}
            try {
                active.tempFile.delete()
            } catch (_: Exception) {}
        }

        if (markCancelled) {
            _activeDownload.value = _activeDownload.value?.copy(
                status = P2pDownloadStatus.CANCELLED,
                errorMessage = "Download cancelled."
            )
        }
    }

    private fun cancelConnectionTimeouts() {
        answerTimeoutJob?.cancel()
        answerTimeoutJob = null
        iceConnectTimeoutJob?.cancel()
        iceConnectTimeoutJob = null
        disconnectGraceJob?.cancel()
        disconnectGraceJob = null
    }

    private fun teardownConnectionOnly() {
        cancelConnectionTimeouts()
        reconnectJob?.cancel()
        reconnectJob = null
        signalingJob?.cancel()
        signalingJob = null
        iceObserverJob?.cancel()
        iceObserverJob = null
        dirTimeoutJob?.cancel()
        dirTimeoutJob = null
        activeDirRequestId = null
        _isLoadingDir.value = false
        _isLoadingMore.value = false

        try {
            webRtcManager?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Error closing parent P2P WebRtcManager: ${e.message}")
        }
        webRtcManager = null
    }

    fun close() {
        if (isClosed) return
        isClosed = true
        val sid = currentSessionId
        cancelActiveTransferInternal(sendCancelFrame = true, markCancelled = false)
        teardownConnectionOnly()
        childInfoJob?.cancel()

        // Mark Firestore signaling session inactive cleanly on a non-cancellable IO coroutine
        CoroutineScope(Dispatchers.IO).launch {
            withContext(NonCancellable) {
                try {
                    repository.closeP2pFileSession(childId, sid)
                } catch (_: Exception) {}
            }
        }
        scope.cancel()
    }
}
