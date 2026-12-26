package com.example.p2p

import android.content.Context
import android.util.Log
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

enum class P2pInitialMode {
    STATUS_MONITOR,
    FILE_EXPLORER,
    APPS_AND_USAGE,
    SMS_AND_CALL_SYNC
}

enum class P2pAutoPullTarget {
    NONE,
    SMS_ONLY,
    CALLS_ONLY,
    BOTH
}

/**
 * Parent-side WebRTC DataChannel P2P client for Remote File Explorer,
 * Installed Apps, Daily Screen Time, Local App Blocking, and Firestore-free
 * Background SMS & Call Log Synchronization into Parent's local Room DB.
 *
 * - Establishes a direct STUN-only (`stun:stun.l.google.com:19302`) WebRTC DataChannel
 *   using Firestore (`p2pFileSessions/{childId}`) exclusively for SDP/ICE signaling.
 * - Handles directory browsing with pagination (metadata only), chunked binary file
 *   downloads with byte-count + SHA-256 integrity verification, direct P2P
 *   installed-apps/screen-time queries, and ACK-verified SMS/Call Log batch sync.
 */
class ParentP2pFileClient(
    context: Context,
    private val childId: String,
    private val parentId: String,
    private val repository: ParentalSafetyRepository,
    private val localSyncRepository: com.example.sync.local.LocalSyncRepository =
        com.example.sync.local.LocalSyncRepository(context.applicationContext),
    private val initialMode: P2pInitialMode = P2pInitialMode.FILE_EXPLORER
) {
    companion object {
        private const val TAG = "ParentP2pFileClient"
        private const val ANSWER_TIMEOUT_MS = 12_000L
        private const val ICE_CONNECT_TIMEOUT_MS = 18_000L
        private const val DIR_REQUEST_TIMEOUT_MS = 10_000L
        private const val TRANSFER_STALL_TIMEOUT_MS = 20_000L
        private const val MAX_AUTO_RECONNECTS = 2
        internal const val HEARTBEAT_INTERVAL_MS = HeartbeatPresenceTracker.DEFAULT_HEARTBEAT_INTERVAL_MS
        internal const val HEARTBEAT_TIMEOUT_MS = HeartbeatPresenceTracker.DEFAULT_HEARTBEAT_TIMEOUT_MS
        private const val LAST_SEEN_DB_THROTTLE_MS = 10_000L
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

    // Direct P2P Installed Apps, Daily Screen Time & Local App Blocker state (zero Firestore storage)
    private val _appsUsagePayload = MutableStateFlow<P2pAppsUsagePayload?>(null)
    val appsUsagePayload: StateFlow<P2pAppsUsagePayload?> = _appsUsagePayload.asStateFlow()

    private val _isLoadingAppsUsage = MutableStateFlow(false)
    val isLoadingAppsUsage: StateFlow<Boolean> = _isLoadingAppsUsage.asStateFlow()

    private val _appsUsageError = MutableStateFlow<String?>(null)
    val appsUsageError: StateFlow<String?> = _appsUsageError.asStateFlow()

    private val _isSavingBlockedApps = MutableStateFlow(false)
    val isSavingBlockedApps: StateFlow<Boolean> = _isSavingBlockedApps.asStateFlow()

    private val _blockedAppsStatusMessage = MutableStateFlow<String?>(null)
    val blockedAppsStatusMessage: StateFlow<String?> = _blockedAppsStatusMessage.asStateFlow()

    // Direct P2P SMS & Call Log Sync state (strictly persisted to local Room DB, zero Firestore)
    private val _isSyncingSms = MutableStateFlow(false)
    val isSyncingSms: StateFlow<Boolean> = _isSyncingSms.asStateFlow()

    private val _isSyncingCalls = MutableStateFlow(false)
    val isSyncingCalls: StateFlow<Boolean> = _isSyncingCalls.asStateFlow()

    private val _smsSyncError = MutableStateFlow<String?>(null)
    val smsSyncError: StateFlow<String?> = _smsSyncError.asStateFlow()

    private val _callSyncError = MutableStateFlow<String?>(null)
    val callSyncError: StateFlow<String?> = _callSyncError.asStateFlow()

    private val _childSyncStatus = MutableStateFlow<P2pSyncStatus?>(null)
    val childSyncStatus: StateFlow<P2pSyncStatus?> = _childSyncStatus.asStateFlow()

    private val _syncProgressMessage = MutableStateFlow<String?>(null)
    val syncProgressMessage: StateFlow<String?> = _syncProgressMessage.asStateFlow()

    // Direct P2P Notification Sync state (strictly persisted to local Room DB, zero Firestore)
    private val _isSyncingNotifications = MutableStateFlow(false)
    val isSyncingNotifications: StateFlow<Boolean> = _isSyncingNotifications.asStateFlow()

    private val _notifSyncError = MutableStateFlow<String?>(null)
    val notifSyncError: StateFlow<String?> = _notifSyncError.asStateFlow()

    private val _childNotifListenerEnabled = MutableStateFlow<Boolean?>(null)
    val childNotifListenerEnabled: StateFlow<Boolean?> = _childNotifListenerEnabled.asStateFlow()

    // Direct P2P Authenticated Presence (Online/Offline), Heartbeat & Battery Telemetry (zero Firestore)
    private val presenceTracker = HeartbeatPresenceTracker(heartbeatTimeoutMs = HEARTBEAT_TIMEOUT_MS)

    private val _isChildOnline = MutableStateFlow(false)
    val isChildOnline: StateFlow<Boolean> = _isChildOnline.asStateFlow()

    private val _liveDeviceStatus = MutableStateFlow<P2pDeviceStatus?>(null)
    val liveDeviceStatus: StateFlow<P2pDeviceStatus?> = _liveDeviceStatus.asStateFlow()

    private val _lastHeartbeatAt = MutableStateFlow(0L)
    val lastHeartbeatAt: StateFlow<Long> = _lastHeartbeatAt.asStateFlow()

    private val _heartbeatLatencyMs = MutableStateFlow<Long?>(null)
    val heartbeatLatencyMs: StateFlow<Long?> = _heartbeatLatencyMs.asStateFlow()

    // Direct P2P Remote Device Control state (zero Firestore)
    private val _remoteControlState = MutableStateFlow<P2pRemoteControlState?>(null)
    val remoteControlState: StateFlow<P2pRemoteControlState?> = _remoteControlState.asStateFlow()

    private val _isLoadingRemoteControl = MutableStateFlow(false)
    val isLoadingRemoteControl: StateFlow<Boolean> = _isLoadingRemoteControl.asStateFlow()

    private val _isExecutingRemoteCommand = MutableStateFlow(false)
    val isExecutingRemoteCommand: StateFlow<Boolean> = _isExecutingRemoteCommand.asStateFlow()

    private val _lastRemoteControlResult = MutableStateFlow<P2pRemoteControlResult?>(null)
    val lastRemoteControlResult: StateFlow<P2pRemoteControlResult?> = _lastRemoteControlResult.asStateFlow()

    @Volatile
    private var lastPersistedSeenAtMs: Long = 0L

    @Volatile
    private var autoPullTarget: P2pAutoPullTarget =
        if (initialMode == P2pInitialMode.SMS_AND_CALL_SYNC) P2pAutoPullTarget.BOTH else P2pAutoPullTarget.NONE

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

    private var connectAttemptJob: Job? = null
    private var signalingJob: Job? = null
    private var iceObserverJob: Job? = null
    private var answerTimeoutJob: Job? = null
    private var iceConnectTimeoutJob: Job? = null
    private var disconnectGraceJob: Job? = null
    private var reconnectJob: Job? = null
    private var heartbeatLoopJob: Job? = null
    private var heartbeatWatchdogJob: Job? = null
    private var dirTimeoutJob: Job? = null
    private var appsUsageTimeoutJob: Job? = null
    private var setBlockedTimeoutJob: Job? = null
    private var smsSyncTimeoutJob: Job? = null
    private var callSyncTimeoutJob: Job? = null
    private var notifSyncTimeoutJob: Job? = null
    private var remoteCtrlTimeoutJob: Job? = null
    private var transferWatchdogJob: Job? = null

    private val processedChildCandidates = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var activeDirRequestId: String? = null

    @Volatile
    private var activeAppsRequestId: String? = null

    @Volatile
    private var activeSetBlockedRequestId: String? = null

    @Volatile
    private var activeSmsSyncRequestId: String? = null

    @Volatile
    private var activeCallSyncRequestId: String? = null

    @Volatile
    private var activeNotifSyncRequestId: String? = null

    @Volatile
    private var activeRemoteCtrlRequestId: String? = null

    @Volatile
    private var smsSyncCompletedThisSession: Boolean = false

    @Volatile
    private var callSyncCompletedThisSession: Boolean = false

    @Volatile
    private var notifSyncCompletedThisSession: Boolean = false

    @Volatile
    private var lastSmsSyncedAtMs: Long = 0L

    @Volatile
    private var lastCallsSyncedAtMs: Long = 0L

    @Volatile
    private var lastNotifsSyncedAtMs: Long = 0L

    @Volatile
    private var lastAppsUsageSyncedAtMs: Long = 0L

    @Volatile
    private var smsBatchRetryCount: Int = 0

    @Volatile
    private var callBatchRetryCount: Int = 0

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
        // Hydrate last locally persisted App Usage & Screen Time snapshot immediately
        // so it remains visible across app restarts and offline periods without re-fetching.
        scope.launch {
            try {
                val cached = localSyncRepository.getParentAppUsageCache(childId)
                if (cached != null && _appsUsagePayload.value == null) {
                    val parsed = P2pFileProtocol.parseAppsUsageRes(JSONObject(cached.first))
                    _appsUsagePayload.value = parsed
                    lastAppsUsageSyncedAtMs = cached.second
                }
            } catch (e: Exception) {
                Log.w(TAG, "Unable to hydrate cached app usage: ${e.message}")
            }
        }
    }

    fun isClosedClient(): Boolean = isClosed

    fun setAutoPullSyncUpdates(enabled: Boolean) {
        autoPullTarget = if (enabled) P2pAutoPullTarget.BOTH else P2pAutoPullTarget.NONE
    }

    fun setAutoPullTarget(target: P2pAutoPullTarget) {
        autoPullTarget = target
    }

    fun isDataChannelOpen(): Boolean = !isClosed && webRtcManager?.isDataChannelOpen() == true

    /**
     * Reuses the existing connection if it is already active or in progress;
     * initiates a new connection attempt only when disconnected/offline/failed.
     */
    fun ensureConnected() {
        if (isClosed) return
        val currentState = _connectionState.value
        val hasActiveRtc = webRtcManager != null
        if (isDataChannelOpen() && currentState == P2pConnectionState.CONNECTED_DIRECT) {
            // Connection already live — trigger a lightweight authenticated ping + fresh battery check
            sendHeartbeatPing()
            return
        }
        if (hasActiveRtc && (currentState == P2pConnectionState.CONNECTING || currentState == P2pConnectionState.RECONNECTING)) {
            return
        }
        connect(isManualRetry = false)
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
        connectAttemptJob?.cancel()
        connectAttemptJob = scope.launch {
            launchConnectionAttemptInternal(isReconnect)
        }
    }

    private fun launchConnectionAttemptInternal(isReconnect: Boolean) {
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
                        presenceTracker.onChannelOpened()
                        _isChildOnline.value = false
                        _connectionState.value = P2pConnectionState.CONNECTED_DIRECT
                        _connectionDetail.value = "Direct P2P DataChannel active (verifying heartbeat...)"
                        startHeartbeatAndPresenceMonitor(sessionId)
                        scope.launch {
                            // Stagger initial requests so paired devices do not burst CPU/Room/Network at millisecond 0
                            requestDeviceStatus()
                            when (initialMode) {
                                P2pInitialMode.STATUS_MONITOR -> {
                                    val elapsedSinceNotif = System.currentTimeMillis() - lastNotifsSyncedAtMs
                                    if (elapsedSinceNotif >= 60_000L) {
                                        val childJitterMs = (kotlin.math.abs(childId.hashCode()) % 5) * 350L
                                        delay(900L + childJitterMs)
                                        if (!isClosed && currentSessionId == sessionId && rtc.isDataChannelOpen()) {
                                            requestNotificationsSync()
                                        }
                                    }
                                }
                                P2pInitialMode.FILE_EXPLORER -> {
                                    delay(250L)
                                    sendSignedStorageStatusRequest(rtc)
                                    browseDirectory(_currentPath.value, page = 0, append = false)
                                }
                                P2pInitialMode.APPS_AND_USAGE -> {
                                    delay(250L)
                                    requestAppsAndUsage()
                                }
                                P2pInitialMode.SMS_AND_CALL_SYNC -> {
                                    delay(250L)
                                    requestSmsAndCallSync()
                                }
                            }
                        }
                    }
                    DataChannel.State.CLOSED -> {
                        markOfflinePresence()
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
                            _isChildOnline.value = false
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
            _connectionState.value = P2pConnectionState.CHILD_OFFLINE
            _connectionDetail.value =
                "Child device did not answer P2P signaling within ${ANSWER_TIMEOUT_MS / 1000}s. The Child app may be offline, closed, or paused by Android battery restrictions."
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

    private fun markOfflinePresence() {
        presenceTracker.onDisconnected()
        _isChildOnline.value = false
        _heartbeatLatencyMs.value = null
    }

    private fun startHeartbeatAndPresenceMonitor(sessionId: String) {
        heartbeatLoopJob?.cancel()
        heartbeatWatchdogJob?.cancel()

        heartbeatLoopJob = scope.launch {
            while (!isClosed && currentSessionId == sessionId) {
                if (webRtcManager?.isDataChannelOpen() == true) {
                    sendHeartbeatPing()
                }
                delay(HEARTBEAT_INTERVAL_MS)
            }
        }

        heartbeatWatchdogJob = scope.launch {
            while (!isClosed && currentSessionId == sessionId) {
                delay(2_500L)
                if (isClosed || currentSessionId != sessionId) return@launch
                if (presenceTracker.checkHeartbeatTimeout()) {
                    _isChildOnline.value = false
                    _heartbeatLatencyMs.value = null
                    Log.w(TAG, "Heartbeat timeout for childId=$childId (>${HEARTBEAT_TIMEOUT_MS}ms without pong)")
                    handleUnexpectedDrop(
                        sessionId,
                        "Heartbeat timed out (no response from Child device for ${HEARTBEAT_TIMEOUT_MS / 1000}s)."
                    )
                    return@launch
                }
            }
        }
    }

    fun sendHeartbeatPing(): Boolean {
        val rtc = webRtcManager ?: return false
        val sid = currentSessionId
        if (isClosed || !rtc.isDataChannelOpen() || sid.isBlank()) return false
        val reqId = "hb_${UUID.randomUUID().toString().replace("-", "").take(10)}"
        val ts = System.currentTimeMillis()
        val proof = P2pSyncAuthenticator.computeAuthProof(
            childId = childId,
            parentId = parentId,
            sessionId = sid,
            requestId = reqId,
            action = "${P2pFileProtocol.TYPE_HEARTBEAT_PING}:$ts"
        )
        return rtc.sendText(
            P2pFileProtocol.buildHeartbeatPing(
                P2pHeartbeatPing(
                    requestId = reqId,
                    parentId = parentId,
                    childId = childId,
                    authProof = proof,
                    timestampMs = ts
                )
            )
        )
    }

    fun requestDeviceStatus(): Boolean {
        val rtc = webRtcManager ?: return false
        val sid = currentSessionId
        if (isClosed || !rtc.isDataChannelOpen() || sid.isBlank()) return false
        val reqId = "bat_${UUID.randomUUID().toString().replace("-", "").take(10)}"
        val proof = P2pSyncAuthenticator.computeAuthProof(
            childId = childId,
            parentId = parentId,
            sessionId = sid,
            requestId = reqId,
            action = P2pFileProtocol.TYPE_DEVICE_STATUS_REQ
        )
        return rtc.sendText(
            P2pFileProtocol.buildDeviceStatusReq(
                requestId = reqId,
                parentId = parentId,
                childId = childId,
                authProof = proof
            )
        )
    }

    fun requestRemoteControlStatus(): Boolean {
        val rtc = webRtcManager
        val sid = currentSessionId
        if (isClosed || rtc == null || !rtc.isDataChannelOpen() || sid.isBlank()) {
            _isLoadingRemoteControl.value = false
            return false
        }
        val reqId = "rcs_${UUID.randomUUID().toString().replace("-", "").take(10)}"
        val proof = P2pSyncAuthenticator.computeAuthProof(
            childId = childId,
            parentId = parentId,
            sessionId = sid,
            requestId = reqId,
            action = P2pFileProtocol.TYPE_REMOTE_CTRL_STATUS_REQ
        )
        activeRemoteCtrlRequestId = reqId
        _isLoadingRemoteControl.value = true
        val sent = rtc.sendText(
            P2pFileProtocol.buildRemoteControlStatusReq(
                requestId = reqId,
                parentId = parentId,
                childId = childId,
                authProof = proof
            )
        )
        if (!sent) {
            _isLoadingRemoteControl.value = false
            return false
        }
        remoteCtrlTimeoutJob?.cancel()
        remoteCtrlTimeoutJob = scope.launch {
            delay(8_000L)
            if (activeRemoteCtrlRequestId == reqId && !isClosed) {
                _isLoadingRemoteControl.value = false
                _isExecutingRemoteCommand.value = false
                _lastRemoteControlResult.value = P2pRemoteControlResult(
                    requestId = reqId,
                    command = "STATUS",
                    success = false,
                    message = "Timed out waiting for Child device control status."
                )
            }
        }
        return true
    }

    fun sendRemoteControlCommand(command: String, params: JSONObject = JSONObject()): Boolean {
        val rtc = webRtcManager
        val sid = currentSessionId
        if (isClosed || rtc == null || !rtc.isDataChannelOpen() || sid.isBlank()) {
            _lastRemoteControlResult.value = P2pRemoteControlResult(
                requestId = "",
                command = command,
                success = false,
                message = "Child device is not connected over WebRTC P2P."
            )
            return false
        }
        val reqId = "rcm_${UUID.randomUUID().toString().replace("-", "").take(10)}"
        val proof = P2pSyncAuthenticator.computeAuthProof(
            childId = childId,
            parentId = parentId,
            sessionId = sid,
            requestId = reqId,
            action = "${P2pFileProtocol.TYPE_REMOTE_CTRL_CMD_REQ}:$command"
        )
        activeRemoteCtrlRequestId = reqId
        _isExecutingRemoteCommand.value = true
        val sent = rtc.sendText(
            P2pFileProtocol.buildRemoteControlCmdReq(
                requestId = reqId,
                parentId = parentId,
                childId = childId,
                authProof = proof,
                command = command,
                params = params
            )
        )
        if (!sent) {
            _isExecutingRemoteCommand.value = false
            _lastRemoteControlResult.value = P2pRemoteControlResult(
                requestId = reqId,
                command = command,
                success = false,
                message = "Failed sending remote command over WebRTC DataChannel."
            )
            return false
        }
        remoteCtrlTimeoutJob?.cancel()
        remoteCtrlTimeoutJob = scope.launch {
            delay(8_000L)
            if (activeRemoteCtrlRequestId == reqId && !isClosed) {
                _isExecutingRemoteCommand.value = false
                _lastRemoteControlResult.value = P2pRemoteControlResult(
                    requestId = reqId,
                    command = command,
                    success = false,
                    message = "Child device did not confirm remote command in time."
                )
            }
        }
        return true
    }

    fun clearRemoteControlFeedback() {
        _lastRemoteControlResult.value = null
    }

    private fun sendSignedStorageStatusRequest(rtc: WebRtcManager): Boolean {
        val sid = currentSessionId
        if (isClosed || sid.isBlank() || !rtc.isDataChannelOpen()) return false
        val reqId = "stg_${UUID.randomUUID().toString().replace("-", "").take(10)}"
        val proof = P2pSyncAuthenticator.computeAuthProof(
            childId = childId,
            parentId = parentId,
            sessionId = sid,
            requestId = reqId,
            action = P2pFileProtocol.TYPE_STORAGE_STATUS_REQ
        )
        return rtc.sendText(
            P2pFileProtocol.buildStorageStatusReq(
                requestId = reqId,
                parentId = parentId,
                childId = childId,
                authProof = proof
            )
        )
    }

    fun browseDirectory(path: String, page: Int = 0, append: Boolean = false) {
        val rtc = webRtcManager
        val sid = currentSessionId
        if (rtc == null || !rtc.isDataChannelOpen() || sid.isBlank()) {
            _directoryError.value = "Not connected to child device."
            return
        }

        val reqId = "dir_${UUID.randomUUID().toString().replace("-", "").take(10)}"
        val proof = P2pSyncAuthenticator.computeAuthProof(
            childId = childId,
            parentId = parentId,
            sessionId = sid,
            requestId = reqId,
            action = P2pFileProtocol.TYPE_LIST_DIR_REQ
        )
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
                pageSize = P2pFileProtocol.DEFAULT_PAGE_SIZE,
                parentId = parentId,
                childId = childId,
                authProof = proof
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
        webRtcManager?.let { sendSignedStorageStatusRequest(it) }
        browseDirectory(_currentPath.value, page = 0, append = false)
    }

    fun loadNextPage() {
        if (_isLoadingMore.value || !_hasMorePages.value) return
        browseDirectory(_currentPath.value, page = currentPage + 1, append = true)
    }

    /**
     * Fetches ALL installed apps, today's total phone screen time, per-app usage,
     * and local blocked state directly from Child over WebRTC DataChannel (zero Firestore).
     */
    fun requestAppsAndUsage(force: Boolean = false) {
        if (!force && _isLoadingAppsUsage.value) return
        val now = System.currentTimeMillis()
        if (!force && _appsUsagePayload.value != null && (now - lastAppsUsageSyncedAtMs) < 30_000L) {
            return
        }
        val rtc = webRtcManager
        val sid = currentSessionId
        if (rtc == null || !rtc.isDataChannelOpen() || sid.isBlank()) {
            if (_appsUsagePayload.value == null) {
                _appsUsageError.value = "Not connected to child device."
            }
            return
        }
        val reqId = "app_${UUID.randomUUID().toString().replace("-", "").take(10)}"
        val proof = P2pSyncAuthenticator.computeAuthProof(
            childId = childId,
            parentId = parentId,
            sessionId = sid,
            requestId = reqId,
            action = P2pFileProtocol.TYPE_APPS_USAGE_REQ
        )
        activeAppsRequestId = reqId
        _isLoadingAppsUsage.value = true
        _appsUsageError.value = null

        val sent = rtc.sendText(
            P2pFileProtocol.buildAppsUsageReq(
                requestId = reqId,
                parentId = parentId,
                childId = childId,
                authProof = proof
            )
        )
        if (!sent) {
            _isLoadingAppsUsage.value = false
            _appsUsageError.value = "Failed to send apps & usage request over DataChannel."
            return
        }

        appsUsageTimeoutJob?.cancel()
        appsUsageTimeoutJob = scope.launch {
            delay(12_000L)
            if (activeAppsRequestId == reqId) {
                _isLoadingAppsUsage.value = false
                _appsUsageError.value = "Timed out waiting for installed apps & screen time from child device."
            }
        }
    }

    /**
     * Sends updated blocked package list directly to Child over WebRTC DataChannel.
     * Child stores it locally in SharedPreferences for immediate Accessibility blocking without Firestore.
     */
    fun updateBlockedAppsP2p(blockedPackages: List<String>) {
        val rtc = webRtcManager
        val sid = currentSessionId
        if (rtc == null || !rtc.isDataChannelOpen() || sid.isBlank()) {
            _blockedAppsStatusMessage.value = "Cannot update blocked apps while disconnected."
            return
        }
        val normalized = blockedPackages.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val reqId = "blk_${UUID.randomUUID().toString().replace("-", "").take(10)}"
        val proof = P2pSyncAuthenticator.computeAuthProof(
            childId = childId,
            parentId = parentId,
            sessionId = sid,
            requestId = reqId,
            action = P2pFileProtocol.TYPE_SET_BLOCKED_APPS_REQ
        )
        activeSetBlockedRequestId = reqId
        _isSavingBlockedApps.value = true
        _blockedAppsStatusMessage.value = null

        // Optimistically update current payload in UI
        _appsUsagePayload.value?.let { current ->
            val blockedSet = normalized.toSet()
            _appsUsagePayload.value = current.copy(
                blockedPackages = normalized,
                apps = current.apps.map { it.copy(isBlocked = it.packageName in blockedSet) }
            )
        }

        val sent = rtc.sendText(
            P2pFileProtocol.buildSetBlockedAppsReq(
                requestId = reqId,
                blockedPackages = normalized,
                parentId = parentId,
                childId = childId,
                authProof = proof
            )
        )
        if (!sent) {
            _isSavingBlockedApps.value = false
            _blockedAppsStatusMessage.value = "Failed to send blocklist update over DataChannel."
            return
        }

        setBlockedTimeoutJob?.cancel()
        setBlockedTimeoutJob = scope.launch {
            delay(8_000L)
            if (activeSetBlockedRequestId == reqId) {
                _isSavingBlockedApps.value = false
                _blockedAppsStatusMessage.value = "Child device did not confirm blocklist update."
            }
        }
    }

    fun isSmsCallSyncFinished(): Boolean =
        smsSyncCompletedThisSession && callSyncCompletedThisSession && !_isSyncingSms.value && !_isSyncingCalls.value

    fun requestSmsAndCallSync() {
        if (!_isSyncingSms.value) {
            smsSyncCompletedThisSession = false
            smsBatchRetryCount = 0
            requestNextSmsBatch()
        }
        if (!_isSyncingCalls.value) {
            callSyncCompletedThisSession = false
            callBatchRetryCount = 0
            scope.launch {
                delay(250L)
                if (!isClosed && !_isSyncingCalls.value && isDataChannelOpen()) {
                    requestNextCallLogBatch()
                }
            }
        }
    }

    fun requestSmsSync(force: Boolean = false) {
        if (!force && _isSyncingSms.value) return
        val now = System.currentTimeMillis()
        if (!force && smsSyncCompletedThisSession && (now - lastSmsSyncedAtMs) < 15_000L) return
        smsSyncCompletedThisSession = false
        smsBatchRetryCount = 0
        requestNextSmsBatch()
    }

    fun requestCallLogSync(force: Boolean = false) {
        if (!force && _isSyncingCalls.value) return
        val now = System.currentTimeMillis()
        if (!force && callSyncCompletedThisSession && (now - lastCallsSyncedAtMs) < 15_000L) return
        callSyncCompletedThisSession = false
        callBatchRetryCount = 0
        requestNextCallLogBatch()
    }

    private fun requestNextSmsBatch() {
        val rtc = webRtcManager
        val sid = currentSessionId
        if (rtc == null || !rtc.isDataChannelOpen() || sid.isBlank()) {
            _isSyncingSms.value = false
            _smsSyncError.value = "Not connected to child device."
            return
        }
        val reqId = "sms_${UUID.randomUUID().toString().replace("-", "").take(10)}"
        val proof = P2pSyncAuthenticator.computeAuthProof(
            childId = childId,
            parentId = parentId,
            sessionId = sid,
            requestId = reqId,
            action = P2pFileProtocol.TYPE_SMS_SYNC_REQUEST
        )
        activeSmsSyncRequestId = reqId
        _isSyncingSms.value = true
        _smsSyncError.value = null
        _syncProgressMessage.value = "Syncing SMS directly via WebRTC P2P..."

        scope.launch {
            localSyncRepository.updateSyncMetadata(childId) {
                it.copy(lastSyncState = com.example.sync.local.SyncStatusState.SYNCING, lastErrorMessage = null)
            }
        }

        val sent = rtc.sendText(
            P2pFileProtocol.buildSmsSyncRequest(
                requestId = reqId,
                parentId = parentId,
                childId = childId,
                authProof = proof,
                sinceTimestamp = 0L,
                batchSize = P2pFileProtocol.DEFAULT_SYNC_BATCH_SIZE
            )
        )
        if (!sent) {
            _isSyncingSms.value = false
            _smsSyncError.value = "Failed sending SMS sync request over DataChannel."
            return
        }

        smsSyncTimeoutJob?.cancel()
        smsSyncTimeoutJob = scope.launch {
            delay(12_000L)
            if (activeSmsSyncRequestId == reqId && !isClosed) {
                if (smsBatchRetryCount < 2 && webRtcManager?.isDataChannelOpen() == true) {
                    smsBatchRetryCount++
                    _syncProgressMessage.value = "Retrying SMS batch ($smsBatchRetryCount/2)..."
                    requestNextSmsBatch()
                } else {
                    _isSyncingSms.value = false
                    _smsSyncError.value = "Timed out waiting for SMS batch from child device."
                    smsSyncCompletedThisSession = true
                    localSyncRepository.updateSyncMetadata(childId) {
                        it.copy(
                            lastSyncState = com.example.sync.local.SyncStatusState.FAILED,
                            lastErrorMessage = "SMS batch timed out."
                        )
                    }
                }
            }
        }
    }

    private fun requestNextCallLogBatch() {
        val rtc = webRtcManager
        val sid = currentSessionId
        if (rtc == null || !rtc.isDataChannelOpen() || sid.isBlank()) {
            _isSyncingCalls.value = false
            _callSyncError.value = "Not connected to child device."
            return
        }
        val reqId = "call_${UUID.randomUUID().toString().replace("-", "").take(10)}"
        val proof = P2pSyncAuthenticator.computeAuthProof(
            childId = childId,
            parentId = parentId,
            sessionId = sid,
            requestId = reqId,
            action = P2pFileProtocol.TYPE_CALL_LOG_SYNC_REQUEST
        )
        activeCallSyncRequestId = reqId
        _isSyncingCalls.value = true
        _callSyncError.value = null
        _syncProgressMessage.value = "Syncing Call Logs directly via WebRTC P2P..."

        scope.launch {
            localSyncRepository.updateSyncMetadata(childId) {
                it.copy(lastSyncState = com.example.sync.local.SyncStatusState.SYNCING, lastErrorMessage = null)
            }
        }

        val sent = rtc.sendText(
            P2pFileProtocol.buildCallLogSyncRequest(
                requestId = reqId,
                parentId = parentId,
                childId = childId,
                authProof = proof,
                sinceTimestamp = 0L,
                batchSize = P2pFileProtocol.DEFAULT_SYNC_BATCH_SIZE
            )
        )
        if (!sent) {
            _isSyncingCalls.value = false
            _callSyncError.value = "Failed sending Call Log sync request over DataChannel."
            return
        }

        callSyncTimeoutJob?.cancel()
        callSyncTimeoutJob = scope.launch {
            delay(12_000L)
            if (activeCallSyncRequestId == reqId && !isClosed) {
                if (callBatchRetryCount < 2 && webRtcManager?.isDataChannelOpen() == true) {
                    callBatchRetryCount++
                    _syncProgressMessage.value = "Retrying Call Log batch ($callBatchRetryCount/2)..."
                    requestNextCallLogBatch()
                } else {
                    _isSyncingCalls.value = false
                    _callSyncError.value = "Timed out waiting for Call Log batch from child device."
                    callSyncCompletedThisSession = true
                    localSyncRepository.updateSyncMetadata(childId) {
                        it.copy(
                            lastSyncState = com.example.sync.local.SyncStatusState.FAILED,
                            lastErrorMessage = "Call Log batch timed out."
                        )
                    }
                }
            }
        }
    }

    fun requestNotificationsSync(force: Boolean = false) {
        if (!force && _isSyncingNotifications.value) return
        val now = System.currentTimeMillis()
        if (!force && notifSyncCompletedThisSession && (now - lastNotifsSyncedAtMs) < 15_000L) return
        notifSyncCompletedThisSession = false
        requestNextNotificationBatch()
    }

    private fun requestNextNotificationBatch() {
        val rtc = webRtcManager
        val sid = currentSessionId
        if (rtc == null || !rtc.isDataChannelOpen() || sid.isBlank()) {
            _isSyncingNotifications.value = false
            _notifSyncError.value = "Not connected to child device."
            return
        }
        val reqId = "notif_${UUID.randomUUID().toString().replace("-", "").take(10)}"
        val proof = P2pSyncAuthenticator.computeAuthProof(
            childId = childId,
            parentId = parentId,
            sessionId = sid,
            requestId = reqId,
            action = P2pFileProtocol.TYPE_NOTIF_SYNC_REQUEST
        )
        activeNotifSyncRequestId = reqId
        _isSyncingNotifications.value = true
        _notifSyncError.value = null

        val sent = rtc.sendText(
            P2pFileProtocol.buildNotificationSyncRequest(
                requestId = reqId,
                parentId = parentId,
                childId = childId,
                authProof = proof,
                sinceTimestamp = 0L,
                batchSize = P2pFileProtocol.DEFAULT_SYNC_BATCH_SIZE
            )
        )
        if (!sent) {
            _isSyncingNotifications.value = false
            _notifSyncError.value = "Failed sending Notification sync request over DataChannel."
            return
        }

        notifSyncTimeoutJob?.cancel()
        notifSyncTimeoutJob = scope.launch {
            delay(12_000L)
            if (activeNotifSyncRequestId == reqId && !isClosed) {
                activeNotifSyncRequestId = null
                _isSyncingNotifications.value = false
                _notifSyncError.value = "Timed out waiting for notifications from child device."
                notifSyncCompletedThisSession = true
            }
        }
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

            val sid = currentSessionId
            val proof = P2pSyncAuthenticator.computeAuthProof(
                childId = childId,
                parentId = parentId,
                sessionId = sid,
                requestId = transferId,
                action = "${P2pFileProtocol.TYPE_FILE_GET_REQ}:${item.path}"
            )
            val sent = rtc.sendText(
                P2pFileProtocol.buildFileGetReq(
                    transferId = transferId,
                    path = item.path,
                    chunkSize = P2pFileProtocol.DEFAULT_CHUNK_SIZE,
                    parentId = parentId,
                    childId = childId,
                    authProof = proof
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
            P2pFileProtocol.TYPE_HEARTBEAT_PONG -> {
                val pong = P2pFileProtocol.parseHeartbeatPong(json)
                val sid = currentSessionId
                val verified = P2pSyncAuthenticator.verifyChildResponseProof(
                    expectedChildId = childId,
                    responseChildId = pong.childId,
                    parentId = parentId,
                    sessionId = sid,
                    requestId = pong.requestId,
                    action = "${P2pFileProtocol.TYPE_HEARTBEAT_PONG}:${pong.echoTimestampMs}",
                    providedProof = pong.authProof
                )
                if (!verified) {
                    Log.w(TAG, "Ignored unauthenticated HEARTBEAT_PONG for childId=$childId")
                    return
                }
                val seenAt = presenceTracker.onVerifiedHeartbeatPong(pong.echoTimestampMs)
                _isChildOnline.value = presenceTracker.isAuthenticatedOnline
                _lastHeartbeatAt.value = seenAt
                _heartbeatLatencyMs.value = presenceTracker.lastLatencyMs
                _connectionDetail.value = "Direct P2P active • Heartbeat verified"
                if (seenAt - lastPersistedSeenAtMs >= LAST_SEEN_DB_THROTTLE_MS) {
                    lastPersistedSeenAtMs = seenAt
                    scope.launch {
                        try {
                            localSyncRepository.updateParentLastSeen(childId, seenAt)
                        } catch (_: Exception) {}
                    }
                }
            }

            P2pFileProtocol.TYPE_DEVICE_STATUS_UPDATE -> {
                val status = P2pFileProtocol.parseDeviceStatusUpdate(json)
                val sid = currentSessionId
                val action = "${P2pFileProtocol.TYPE_DEVICE_STATUS_UPDATE}:${status.batteryLevel}:${status.isCharging}:${status.chargingState}:${status.plugType}"
                val verified = P2pSyncAuthenticator.verifyChildResponseProof(
                    expectedChildId = childId,
                    responseChildId = status.childId,
                    parentId = parentId,
                    sessionId = sid,
                    requestId = status.requestId,
                    action = action,
                    providedProof = status.authProof
                )
                if (!verified) {
                    Log.w(TAG, "Ignored unauthenticated DEVICE_STATUS_UPDATE for childId=$childId")
                    return
                }
                val seenAt = presenceTracker.onVerifiedDeviceStatus()
                _isChildOnline.value = presenceTracker.isAuthenticatedOnline
                _lastHeartbeatAt.value = seenAt
                _liveDeviceStatus.value = status
                lastPersistedSeenAtMs = seenAt
                scope.launch {
                    try {
                        localSyncRepository.saveParentDeviceStatus(
                            childId = childId,
                            batteryLevel = status.batteryLevel,
                            isCharging = status.isCharging,
                            chargingState = status.chargingState,
                            plugType = status.plugType,
                            seenAt = seenAt
                        )
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed persisting P2P device status locally: ${e.javaClass.simpleName}")
                    }
                }
            }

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

            P2pFileProtocol.TYPE_APPS_USAGE_RES -> {
                val payload = P2pFileProtocol.parseAppsUsageRes(json)
                if (activeAppsRequestId != null && payload.requestId != activeAppsRequestId) {
                    return
                }
                appsUsageTimeoutJob?.cancel()
                activeAppsRequestId = null
                _isLoadingAppsUsage.value = false
                _appsUsageError.value = payload.error
                _appsUsagePayload.value = payload
                lastAppsUsageSyncedAtMs = System.currentTimeMillis()
                if (payload.error == null) {
                    scope.launch {
                        try {
                            localSyncRepository.saveParentAppUsageCache(
                                childId = childId,
                                payloadJson = P2pFileProtocol.buildAppsUsageRes(payload)
                            )
                        } catch (_: Exception) {}
                    }
                }
            }

            P2pFileProtocol.TYPE_SET_BLOCKED_APPS_RES -> {
                val res = P2pFileProtocol.parseSetBlockedAppsRes(json)
                if (activeSetBlockedRequestId != null && res.requestId != activeSetBlockedRequestId) {
                    return
                }
                setBlockedTimeoutJob?.cancel()
                activeSetBlockedRequestId = null
                _isSavingBlockedApps.value = false
                if (res.success) {
                    val blockedSet = res.blockedPackages.toSet()
                    _appsUsagePayload.value?.let { current ->
                        _appsUsagePayload.value = current.copy(
                            blockedPackages = res.blockedPackages,
                            apps = current.apps.map { it.copy(isBlocked = it.packageName in blockedSet) }
                        )
                    }
                    _blockedAppsStatusMessage.value = res.message.ifBlank {
                        "Saved directly on child device (${res.blockedPackages.size} blocked)."
                    }
                } else {
                    _blockedAppsStatusMessage.value = res.message.ifBlank {
                        "Failed to apply blocklist on child device."
                    }
                }
            }

            P2pFileProtocol.TYPE_SMS_SYNC_BATCH -> {
                val batch = P2pFileProtocol.parseSmsSyncBatch(json)
                scope.launch {
                    handleIncomingSmsBatch(batch)
                }
            }

            P2pFileProtocol.TYPE_CALL_LOG_SYNC_BATCH -> {
                val batch = P2pFileProtocol.parseCallLogSyncBatch(json)
                scope.launch {
                    handleIncomingCallLogBatch(batch)
                }
            }

            P2pFileProtocol.TYPE_NOTIF_SYNC_BATCH -> {
                val batch = P2pFileProtocol.parseNotificationSyncBatch(json)
                scope.launch {
                    handleIncomingNotificationBatch(batch)
                }
            }

            P2pFileProtocol.TYPE_SYNC_STATUS -> {
                val status = P2pFileProtocol.parseSyncStatus(json)
                _childSyncStatus.value = status
                scope.launch {
                    localSyncRepository.updateSyncMetadata(childId) {
                        it.copy(
                            childSyncEnabled = status.syncEnabled,
                            smsPermissionGranted = status.smsPermissionGranted,
                            callLogPermissionGranted = status.callLogPermissionGranted,
                            pendingSmsCount = status.pendingSmsCount,
                            pendingCallCount = status.pendingCallCount,
                            lastSyncState = status.state
                        )
                    }
                }
                if (status.syncEnabled && autoPullTarget != P2pAutoPullTarget.NONE) {
                    val pullSms = autoPullTarget == P2pAutoPullTarget.SMS_ONLY || autoPullTarget == P2pAutoPullTarget.BOTH
                    val pullCalls = autoPullTarget == P2pAutoPullTarget.CALLS_ONLY || autoPullTarget == P2pAutoPullTarget.BOTH
                    if (pullSms && status.pendingSmsCount > 0 && !_isSyncingSms.value && status.smsPermissionGranted) {
                        requestNextSmsBatch()
                    }
                    if (pullCalls && status.pendingCallCount > 0 && !_isSyncingCalls.value && status.callLogPermissionGranted) {
                        requestNextCallLogBatch()
                    }
                }
            }

            P2pFileProtocol.TYPE_SYNC_ERROR -> {
                val err = P2pFileProtocol.parseSyncError(json)
                val mappedState = when (err.code) {
                    "SYNC_PAUSED" -> com.example.sync.local.SyncStatusState.PAUSED
                    "PERMISSION_DENIED" -> com.example.sync.local.SyncStatusState.PERMISSION_DENIED
                    else -> com.example.sync.local.SyncStatusState.FAILED
                }
                when (err.category) {
                    P2pFileProtocol.SYNC_CATEGORY_SMS -> {
                        smsSyncTimeoutJob?.cancel()
                        activeSmsSyncRequestId = null
                        _isSyncingSms.value = false
                        _smsSyncError.value = err.message
                        smsSyncCompletedThisSession = true
                    }
                    P2pFileProtocol.SYNC_CATEGORY_CALL_LOG -> {
                        callSyncTimeoutJob?.cancel()
                        activeCallSyncRequestId = null
                        _isSyncingCalls.value = false
                        _callSyncError.value = err.message
                        callSyncCompletedThisSession = true
                    }
                    P2pFileProtocol.SYNC_CATEGORY_NOTIFICATIONS -> {
                        notifSyncTimeoutJob?.cancel()
                        activeNotifSyncRequestId = null
                        _isSyncingNotifications.value = false
                        _notifSyncError.value = err.message
                        notifSyncCompletedThisSession = true
                    }
                    else -> {
                        _smsSyncError.value = err.message
                        _callSyncError.value = err.message
                    }
                }
                _syncProgressMessage.value = null
                scope.launch {
                    localSyncRepository.updateSyncMetadata(childId) {
                        it.copy(
                            childSyncEnabled = if (err.code == "SYNC_PAUSED") false else it.childSyncEnabled,
                            smsPermissionGranted = if (err.code == "PERMISSION_DENIED" && err.category == P2pFileProtocol.SYNC_CATEGORY_SMS) false else it.smsPermissionGranted,
                            callLogPermissionGranted = if (err.code == "PERMISSION_DENIED" && err.category == P2pFileProtocol.SYNC_CATEGORY_CALL_LOG) false else it.callLogPermissionGranted,
                            lastSyncState = mappedState,
                            lastErrorMessage = err.message
                        )
                    }
                }
            }

            P2pFileProtocol.TYPE_REMOTE_CTRL_STATUS_RES -> {
                val state = P2pFileProtocol.parseRemoteControlState(json)
                if (activeRemoteCtrlRequestId == state.requestId) {
                    remoteCtrlTimeoutJob?.cancel()
                    activeRemoteCtrlRequestId = null
                }
                _isLoadingRemoteControl.value = false
                _remoteControlState.value = state
            }

            P2pFileProtocol.TYPE_REMOTE_CTRL_CMD_RES -> {
                val res = P2pFileProtocol.parseRemoteControlCmdRes(json)
                if (activeRemoteCtrlRequestId == res.requestId) {
                    remoteCtrlTimeoutJob?.cancel()
                    activeRemoteCtrlRequestId = null
                }
                _isExecutingRemoteCommand.value = false
                _isLoadingRemoteControl.value = false
                res.updatedState?.let { _remoteControlState.value = it }
                _lastRemoteControlResult.value = res
            }
        }
    }

    private suspend fun handleIncomingSmsBatch(batch: P2pSmsSyncBatch) {
        if (activeSmsSyncRequestId != null && batch.requestId != activeSmsSyncRequestId) return
        smsSyncTimeoutJob?.cancel()
        activeSmsSyncRequestId = null
        smsBatchRetryCount = 0

        try {
            // CRITICAL: Persist locally to Parent's Room DB BEFORE sending SYNC_ACK
            if (batch.records.isNotEmpty()) {
                val decrypted = batch.records.map { r ->
                    com.example.sync.local.DecryptedSmsRecord(
                        recordId = r.recordId,
                        providerId = r.providerId,
                        address = r.address,
                        body = r.body,
                        timestamp = r.timestamp,
                        smsType = r.smsType
                    )
                }
                localSyncRepository.saveParentSmsBatch(childId, decrypted)
            }

            // Only send SYNC_ACK after Room persistence succeeded
            val sid = currentSessionId
            if (batch.records.isNotEmpty() && sid.isNotBlank()) {
                val ackReqId = "ack_${UUID.randomUUID().toString().replace("-", "").take(10)}"
                val proof = P2pSyncAuthenticator.computeAuthProof(
                    childId = childId,
                    parentId = parentId,
                    sessionId = sid,
                    requestId = ackReqId,
                    action = "${P2pFileProtocol.TYPE_SYNC_ACK}:${batch.batchId}"
                )
                val ack = P2pSyncAck(
                    requestId = ackReqId,
                    batchId = batch.batchId,
                    category = P2pFileProtocol.SYNC_CATEGORY_SMS,
                    parentId = parentId,
                    childId = childId,
                    authProof = proof,
                    ackedRecordIds = batch.records.map { it.recordId },
                    status = "OK"
                )
                webRtcManager?.sendText(P2pFileProtocol.buildSyncAck(ack))
            }

            val latestTs = localSyncRepository.getLatestParentSmsTimestamp(childId)
            val now = System.currentTimeMillis()
            localSyncRepository.updateSyncMetadata(childId) {
                it.copy(
                    lastSmsSyncAt = now,
                    lastSmsRecordTimestamp = latestTs,
                    pendingSmsCount = batch.pendingRemaining,
                    childSyncEnabled = true,
                    smsPermissionGranted = true,
                    lastSyncState = if (batch.hasMore) com.example.sync.local.SyncStatusState.SYNCING else com.example.sync.local.SyncStatusState.COMPLETED,
                    lastErrorMessage = null
                )
            }

            if (batch.hasMore && batch.records.isNotEmpty() && webRtcManager?.isDataChannelOpen() == true) {
                _syncProgressMessage.value = "Saved ${batch.records.size} SMS locally (${batch.pendingRemaining} remaining)..."
                requestNextSmsBatch()
            } else {
                _isSyncingSms.value = false
                smsSyncCompletedThisSession = true
                lastSmsSyncedAtMs = System.currentTimeMillis()
                _syncProgressMessage.value = if (!_isSyncingCalls.value) null else _syncProgressMessage.value
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed persisting SMS batch locally: ${e.javaClass.simpleName}")
            _isSyncingSms.value = false
            _smsSyncError.value = "Local Room storage error while saving SMS batch."
            smsSyncCompletedThisSession = true
        }
    }

    private suspend fun handleIncomingCallLogBatch(batch: P2pCallSyncBatch) {
        if (activeCallSyncRequestId != null && batch.requestId != activeCallSyncRequestId) return
        callSyncTimeoutJob?.cancel()
        activeCallSyncRequestId = null
        callBatchRetryCount = 0

        try {
            // CRITICAL: Persist locally to Parent's Room DB BEFORE sending SYNC_ACK
            if (batch.records.isNotEmpty()) {
                val decrypted = batch.records.map { r ->
                    com.example.sync.local.DecryptedCallRecord(
                        recordId = r.recordId,
                        providerId = r.providerId,
                        number = r.number,
                        contactName = r.contactName,
                        callType = r.callType,
                        durationSec = r.durationSec,
                        timestamp = r.timestamp
                    )
                }
                localSyncRepository.saveParentCallBatch(childId, decrypted)
            }

            val sid = currentSessionId
            if (batch.records.isNotEmpty() && sid.isNotBlank()) {
                val ackReqId = "ack_${UUID.randomUUID().toString().replace("-", "").take(10)}"
                val proof = P2pSyncAuthenticator.computeAuthProof(
                    childId = childId,
                    parentId = parentId,
                    sessionId = sid,
                    requestId = ackReqId,
                    action = "${P2pFileProtocol.TYPE_SYNC_ACK}:${batch.batchId}"
                )
                val ack = P2pSyncAck(
                    requestId = ackReqId,
                    batchId = batch.batchId,
                    category = P2pFileProtocol.SYNC_CATEGORY_CALL_LOG,
                    parentId = parentId,
                    childId = childId,
                    authProof = proof,
                    ackedRecordIds = batch.records.map { it.recordId },
                    status = "OK"
                )
                webRtcManager?.sendText(P2pFileProtocol.buildSyncAck(ack))
            }

            val latestTs = localSyncRepository.getLatestParentCallTimestamp(childId)
            val now = System.currentTimeMillis()
            localSyncRepository.updateSyncMetadata(childId) {
                it.copy(
                    lastCallSyncAt = now,
                    lastCallRecordTimestamp = latestTs,
                    pendingCallCount = batch.pendingRemaining,
                    childSyncEnabled = true,
                    callLogPermissionGranted = true,
                    lastSyncState = if (batch.hasMore) com.example.sync.local.SyncStatusState.SYNCING else com.example.sync.local.SyncStatusState.COMPLETED,
                    lastErrorMessage = null
                )
            }

            if (batch.hasMore && batch.records.isNotEmpty() && webRtcManager?.isDataChannelOpen() == true) {
                _syncProgressMessage.value = "Saved ${batch.records.size} call(s) locally (${batch.pendingRemaining} remaining)..."
                requestNextCallLogBatch()
            } else {
                _isSyncingCalls.value = false
                callSyncCompletedThisSession = true
                lastCallsSyncedAtMs = System.currentTimeMillis()
                _syncProgressMessage.value = if (!_isSyncingSms.value) null else _syncProgressMessage.value
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed persisting Call Log batch locally: ${e.javaClass.simpleName}")
            _isSyncingCalls.value = false
            _callSyncError.value = "Local Room storage error while saving Call Log batch."
            callSyncCompletedThisSession = true
        }
    }

    private suspend fun handleIncomingNotificationBatch(batch: P2pNotificationSyncBatch) {
        val isLivePush = batch.requestId.startsWith("live_")
        if (!isLivePush && activeNotifSyncRequestId != null && batch.requestId != activeNotifSyncRequestId) {
            return
        }
        if (!isLivePush) {
            notifSyncTimeoutJob?.cancel()
            activeNotifSyncRequestId = null
        }
        _childNotifListenerEnabled.value = batch.listenerEnabled

        try {
            // Persist locally to Parent's encrypted Room DB BEFORE sending SYNC_ACK
            if (batch.records.isNotEmpty()) {
                val logs = batch.records.map { r ->
                    com.example.data.model.NotificationLog(
                        id = r.recordId,
                        packageName = r.packageName,
                        title = r.title,
                        text = r.text,
                        timestamp = r.timestamp
                    )
                }
                localSyncRepository.saveParentNotificationBatch(childId, logs)
            }

            // Send authenticated SYNC_ACK only after local Room persistence succeeded
            val sid = currentSessionId
            if (batch.records.isNotEmpty() && sid.isNotBlank()) {
                val ackReqId = "ack_${UUID.randomUUID().toString().replace("-", "").take(10)}"
                val proof = P2pSyncAuthenticator.computeAuthProof(
                    childId = childId,
                    parentId = parentId,
                    sessionId = sid,
                    requestId = ackReqId,
                    action = "${P2pFileProtocol.TYPE_SYNC_ACK}:${batch.batchId}"
                )
                val ack = P2pSyncAck(
                    requestId = ackReqId,
                    batchId = batch.batchId,
                    category = P2pFileProtocol.SYNC_CATEGORY_NOTIFICATIONS,
                    parentId = parentId,
                    childId = childId,
                    authProof = proof,
                    ackedRecordIds = batch.records.map { it.recordId },
                    status = "OK"
                )
                webRtcManager?.sendText(P2pFileProtocol.buildSyncAck(ack))
            }

            if (batch.hasMore && batch.records.isNotEmpty() && webRtcManager?.isDataChannelOpen() == true) {
                requestNextNotificationBatch()
            } else if (!isLivePush) {
                _isSyncingNotifications.value = false
                notifSyncCompletedThisSession = true
                lastNotifsSyncedAtMs = System.currentTimeMillis()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed persisting Notification batch locally: ${e.javaClass.simpleName}")
            if (!isLivePush) {
                _isSyncingNotifications.value = false
                _notifSyncError.value = "Local Room storage error while saving notifications."
                notifSyncCompletedThisSession = true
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
        markOfflinePresence()
        heartbeatLoopJob?.cancel()
        heartbeatLoopJob = null
        heartbeatWatchdogJob?.cancel()
        heartbeatWatchdogJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        signalingJob?.cancel()
        signalingJob = null
        iceObserverJob?.cancel()
        iceObserverJob = null
        dirTimeoutJob?.cancel()
        dirTimeoutJob = null
        appsUsageTimeoutJob?.cancel()
        appsUsageTimeoutJob = null
        setBlockedTimeoutJob?.cancel()
        setBlockedTimeoutJob = null
        smsSyncTimeoutJob?.cancel()
        smsSyncTimeoutJob = null
        callSyncTimeoutJob?.cancel()
        callSyncTimeoutJob = null
        notifSyncTimeoutJob?.cancel()
        notifSyncTimeoutJob = null
        remoteCtrlTimeoutJob?.cancel()
        remoteCtrlTimeoutJob = null
        activeDirRequestId = null
        activeAppsRequestId = null
        activeSetBlockedRequestId = null
        activeSmsSyncRequestId = null
        activeCallSyncRequestId = null
        activeNotifSyncRequestId = null
        activeRemoteCtrlRequestId = null
        _isLoadingDir.value = false
        _isLoadingMore.value = false
        _isLoadingAppsUsage.value = false
        _isSavingBlockedApps.value = false
        _isSyncingSms.value = false
        _isSyncingCalls.value = false
        _isSyncingNotifications.value = false
        _isLoadingRemoteControl.value = false
        _isExecutingRemoteCommand.value = false
        _syncProgressMessage.value = null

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
        connectAttemptJob?.cancel()
        connectAttemptJob = null
        val sid = currentSessionId
        cancelActiveTransferInternal(sendCancelFrame = true, markCancelled = false)
        teardownConnectionOnly()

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
