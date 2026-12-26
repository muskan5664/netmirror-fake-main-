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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private val repository: ParentalSafetyRepository,
    private val localSyncRepository: com.example.sync.local.LocalSyncRepository =
        com.example.sync.local.LocalSyncRepository(context.applicationContext)
) {
    companion object {
        private const val TAG = "ChildP2pFileManager"
        private const val STALE_SESSION_WINDOW_MS = 5 * 60_000L
        private const val BUFFER_WAIT_TIMEOUT_MS = 15_000L
    }

    private val appContext = context.applicationContext
    private val storageBrowser = SharedStorageBrowser.createForContext(appContext)
    private val batteryMonitor = ChildBatteryMonitor(appContext)
    private val remoteControlExecutor = ChildRemoteControlExecutor(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var observeJob: Job? = null
    private var activeChildId: String = ""

    @Volatile
    private var activeSessionId: String? = null

    @Volatile
    private var activeSessionParentId: String = ""

    @Volatile
    private var webRtcManager: WebRtcManager? = null

    private val processedParentCandidates = ConcurrentHashMap.newKeySet<String>()
    private val activeTransfers = ConcurrentHashMap<String, Job>()
    private val cancelledTransfers = ConcurrentHashMap.newKeySet<String>()
    private val replayGuard = P2pReplayGuard()

    @Volatile
    private var bufferDrainSignal = CompletableDeferred<Unit>()

    private val sessionLock = Any()
    private val smsSyncMutex = Mutex()
    private val callSyncMutex = Mutex()
    private val notifSyncMutex = Mutex()
    private val appsUsageMutex = Mutex()
    private val remoteControlMutex = Mutex()

    fun start(childId: String) {
        if (childId.isBlank()) return
        if (activeChildId == childId && observeJob?.isActive == true) return

        observeJob?.cancel()
        activeChildId = childId
        val startedAtMs = System.currentTimeMillis()

        // Monitor Android battery & charging state changes locally and push over active P2P DataChannel
        batteryMonitor.start { snapshot ->
            pushBatteryStatusIfConnected(snapshot)
        }
        remoteControlExecutor.start()

        // Listen for newly captured notifications and push live over active P2P DataChannel (zero Firestore)
        com.example.service.PersistenceNotificationListenerService.onNewNotificationQueued = {
            notifyNewNotificationsAvailable()
        }

        observeJob = scope.launch {
            // Recover any unacknowledged in-flight sync batches left behind after process restart
            try {
                localSyncRepository.recoverInFlightQueuesAfterDisconnect()
            } catch (_: Exception) {}

            Log.d(TAG, "Observing P2P signaling for childId=$childId")
            repository.observeP2pFileSession(childId)
                .catch { e -> Log.e(TAG, "Error observing p2pFileSessions: ${e.message}", e) }
                .collect { session ->
                    if (session == null || !session.active) {
                        if (activeSessionId != null) {
                            Log.d(TAG, "Parent closed P2P session $activeSessionId; tearing down")
                            teardownActiveSession()
                        }
                        return@collect
                    }

                    val sid = session.sessionId
                    if (sid.isBlank() || session.offerSdp.isBlank()) return@collect

                    // Fail-closed: reject arbitrary, blank, or unpaired signaling sessions before answering
                    val authorizedParents = com.example.sync.BackgroundSyncPreferences.getAuthorizedParentIds(appContext)
                    if (!P2pSyncAuthenticator.isSignalingParentAuthorized(authorizedParents, session.parentId)) {
                        Log.w(TAG, "Rejected unauthorized P2P session signaling attempt")
                        repository.updateP2pFileSessionStatus(
                            childId = childId,
                            sessionId = sid,
                            status = "FAILED",
                            errorMessage = "Unauthorized parent pairing."
                        )
                        return@collect
                    }

                    // Ignore ancient stale sessions from before process restart
                    if (activeSessionId == null &&
                        session.requestedAt > 0L &&
                        (startedAtMs - session.requestedAt) > STALE_SESSION_WINDOW_MS
                    ) {
                        Log.d(TAG, "Ignoring stale P2P session $sid")
                        return@collect
                    }

                    if (sid != activeSessionId) {
                        startAnswererSession(childId, sid, session.parentId, session.offerSdp)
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

    private fun startAnswererSession(childId: String, sessionId: String, parentId: String, offerSdp: String) {
        synchronized(sessionLock) {
            teardownActiveSessionLocked()
            activeSessionId = sessionId
            activeSessionParentId = parentId
            processedParentCandidates.clear()
            cancelledTransfers.clear()
            replayGuard.clear()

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
                    val state = try { rtc.dataChannel?.state() } catch (_: Exception) { null }
                    Log.d(TAG, "Child DataChannel state changed: $state (session=$sessionId)")
                    when (state) {
                        DataChannel.State.OPEN -> {
                            scope.launch {
                                repository.updateP2pFileSessionStatus(childId, sessionId, "CONNECTED")
                                // Immediately push initial authenticated battery & charging state upon P2P open/reconnect
                                val snapshot = batteryMonitor.getCurrentSnapshot()
                                batteryMonitor.recordDispatchedSnapshot(snapshot)
                                sendDeviceStatusUpdate(
                                    rtc = rtc,
                                    sessionId = sessionId,
                                    requestId = "init_${System.currentTimeMillis()}",
                                    snapshot = snapshot
                                )
                            }
                        }
                        DataChannel.State.CLOSED -> {
                            cancelAllTransfers()
                            scope.launch {
                                try {
                                    localSyncRepository.recoverInFlightQueuesAfterDisconnect()
                                } catch (_: Exception) {}
                            }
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

            P2pFileProtocol.TYPE_HEARTBEAT_PING -> {
                handleHeartbeatPing(rtc, sessionId, json)
            }

            P2pFileProtocol.TYPE_DEVICE_STATUS_REQ -> {
                handleDeviceStatusRequest(rtc, sessionId, json)
            }

            P2pFileProtocol.TYPE_STORAGE_STATUS_REQ -> {
                val requestId = json.optString("requestId", "")
                val requestParentId = json.optString("parentId", "")
                val requestChildId = json.optString("childId", "")
                val authProof = json.optString("authProof", "")
                if (!verifySyncRequestAuth(
                        sessionId = sessionId,
                        requestParentId = requestParentId,
                        requestChildId = requestChildId,
                        requestId = requestId,
                        action = P2pFileProtocol.TYPE_STORAGE_STATUS_REQ,
                        authProof = authProof
                    )
                ) {
                    Log.w(TAG, "Rejected unauthorized STORAGE_STATUS_REQ")
                    return
                }
                val status = storageBrowser.getStorageStatus()
                rtc.sendText(P2pFileProtocol.buildStorageStatusRes(status))
            }

            P2pFileProtocol.TYPE_LIST_DIR_REQ -> {
                val requestId = json.optString("requestId", "")
                val requestParentId = json.optString("parentId", "")
                val requestChildId = json.optString("childId", "")
                val authProof = json.optString("authProof", "")
                val path = json.optString("path", "")
                if (!verifySyncRequestAuth(
                        sessionId = sessionId,
                        requestParentId = requestParentId,
                        requestChildId = requestChildId,
                        requestId = requestId,
                        action = P2pFileProtocol.TYPE_LIST_DIR_REQ,
                        authProof = authProof
                    )
                ) {
                    Log.w(TAG, "Rejected unauthorized LIST_DIR_REQ")
                    rtc.sendText(
                        P2pFileProtocol.buildListDirRes(
                            P2pDirectoryPage(
                                requestId = requestId,
                                path = path,
                                parentPath = null,
                                rootPath = "",
                                page = 0,
                                pageSize = P2pFileProtocol.DEFAULT_PAGE_SIZE,
                                totalCount = 0,
                                hasMore = false,
                                permissionDenied = true,
                                error = "Unauthorized parent pairing for remote file browsing."
                            )
                        )
                    )
                    return
                }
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
                val requestParentId = json.optString("parentId", "")
                val requestChildId = json.optString("childId", "")
                val authProof = json.optString("authProof", "")
                val requestedChunkSize = json.optInt("chunkSize", P2pFileProtocol.DEFAULT_CHUNK_SIZE)
                    .coerceIn(4096, P2pFileProtocol.MAX_CHUNK_SIZE)

                if (transferId.isBlank()) return
                if (!verifySyncRequestAuth(
                        sessionId = sessionId,
                        requestParentId = requestParentId,
                        requestChildId = requestChildId,
                        requestId = transferId,
                        action = "${P2pFileProtocol.TYPE_FILE_GET_REQ}:$path",
                        authProof = authProof
                    )
                ) {
                    Log.w(TAG, "Rejected unauthorized FILE_GET_REQ")
                    rtc.sendText(
                        P2pFileProtocol.buildFileError(
                            transferId = transferId,
                            code = "UNAUTHORIZED",
                            message = "Unauthorized parent pairing for file download."
                        )
                    )
                    return
                }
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

            P2pFileProtocol.TYPE_APPS_USAGE_REQ -> {
                val requestId = json.optString("requestId", "")
                val requestParentId = json.optString("parentId", "")
                val requestChildId = json.optString("childId", "")
                val authProof = json.optString("authProof", "")
                if (!verifySyncRequestAuth(
                        sessionId = sessionId,
                        requestParentId = requestParentId,
                        requestChildId = requestChildId,
                        requestId = requestId,
                        action = P2pFileProtocol.TYPE_APPS_USAGE_REQ,
                        authProof = authProof
                    )
                ) {
                    Log.w(TAG, "Rejected unauthorized APPS_USAGE_REQ")
                    rtc.sendText(
                        P2pFileProtocol.buildAppsUsageRes(
                            P2pAppsUsagePayload(
                                requestId = requestId,
                                usagePermissionGranted = false,
                                totalScreenTimeMs = 0L,
                                windowStartMs = 0L,
                                windowEndMs = System.currentTimeMillis(),
                                blockedPackages = emptyList(),
                                apps = emptyList(),
                                error = "Unauthorized parent pairing for app usage."
                            )
                        )
                    )
                    return
                }
                scope.launch {
                    appsUsageMutex.withLock {
                        if (activeSessionId != sessionId || !rtc.isDataChannelOpen()) return@withLock
                        try {
                            val snapshot = com.example.util.AppUsageHelper.getInstalledAppsAndUsage(appContext)
                            // Keep SCTP message well under WebRTC maxMessageSize by prioritizing
                            // used, blocked, launchable, and user-installed apps if a device has 200+ packages.
                            val safeApps = if (snapshot.apps.size > 200) {
                                val prioritized = snapshot.apps.filter {
                                    it.usageTimeMs > 0L || it.isBlocked || it.isLaunchable || !it.isSystemApp
                                }
                                (if (prioritized.isNotEmpty()) prioritized else snapshot.apps).take(220)
                            } else {
                                snapshot.apps
                            }
                            val payload = P2pAppsUsagePayload(
                                requestId = requestId,
                                usagePermissionGranted = snapshot.usagePermissionGranted,
                                totalScreenTimeMs = snapshot.totalScreenTimeMs,
                                windowStartMs = snapshot.windowStartMs,
                                windowEndMs = snapshot.windowEndMs,
                                blockedPackages = snapshot.blockedPackages,
                                apps = safeApps.map { app ->
                                    P2pInstalledApp(
                                        packageName = app.packageName,
                                        appName = app.appName,
                                        isSystemApp = app.isSystemApp,
                                        isLaunchable = app.isLaunchable,
                                        usageTimeMs = app.usageTimeMs,
                                        lastTimeUsed = app.lastTimeUsed,
                                        formattedDuration = app.formattedDuration,
                                        isBlocked = app.isBlocked
                                    )
                                }
                            )
                            rtc.sendText(P2pFileProtocol.buildAppsUsageRes(payload))
                            Log.d(TAG, "Sent P2P apps & usage snapshot: ${payload.apps.size} apps, totalScreenTimeMs=${payload.totalScreenTimeMs}, usagePerm=${payload.usagePermissionGranted}")
                        } catch (e: Exception) {
                            Log.e(TAG, "Failed collecting installed apps & usage: ${e.message}", e)
                            rtc.sendText(
                                P2pFileProtocol.buildAppsUsageRes(
                                    P2pAppsUsagePayload(
                                        requestId = requestId,
                                        usagePermissionGranted = false,
                                        totalScreenTimeMs = 0L,
                                        windowStartMs = 0L,
                                        windowEndMs = System.currentTimeMillis(),
                                        blockedPackages = emptyList(),
                                        apps = emptyList(),
                                        error = e.message ?: "Failed reading installed apps on child device."
                                    )
                                )
                            )
                        }
                    }
                }
            }

            P2pFileProtocol.TYPE_SET_BLOCKED_APPS_REQ -> {
                val requestId = json.optString("requestId", "")
                val requestParentId = json.optString("parentId", "")
                val requestChildId = json.optString("childId", "")
                val authProof = json.optString("authProof", "")
                if (!verifySyncRequestAuth(
                        sessionId = sessionId,
                        requestParentId = requestParentId,
                        requestChildId = requestChildId,
                        requestId = requestId,
                        action = P2pFileProtocol.TYPE_SET_BLOCKED_APPS_REQ,
                        authProof = authProof
                    )
                ) {
                    Log.w(TAG, "Rejected unauthorized SET_BLOCKED_APPS_REQ")
                    rtc.sendText(
                        P2pFileProtocol.buildSetBlockedAppsRes(
                            P2pSetBlockedAppsResult(
                                requestId = requestId,
                                success = false,
                                blockedPackages = emptyList(),
                                message = "Unauthorized parent pairing for app blocking."
                            )
                        )
                    )
                    return
                }
                val arr = json.optJSONArray("blockedPackages")
                val requestedList = mutableListOf<String>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val pkg = arr.optString(i, "").trim()
                        if (pkg.isNotEmpty()) requestedList.add(pkg)
                    }
                }
                val saved = com.example.util.AppUsageHelper.saveCachedBlockedApps(appContext, requestedList)
                Log.d(TAG, "Updated local blocked apps via P2P (${saved.size} blocked)")
                rtc.sendText(
                    P2pFileProtocol.buildSetBlockedAppsRes(
                        P2pSetBlockedAppsResult(
                            requestId = requestId,
                            success = true,
                            blockedPackages = saved,
                            message = "${saved.size} app(s) blocked locally on child device."
                        )
                    )
                )
            }

            P2pFileProtocol.TYPE_SMS_SYNC_REQUEST -> {
                scope.launch {
                    smsSyncMutex.withLock {
                        handleSmsSyncRequest(rtc, sessionId, json)
                    }
                }
            }

            P2pFileProtocol.TYPE_CALL_LOG_SYNC_REQUEST -> {
                scope.launch {
                    callSyncMutex.withLock {
                        handleCallLogSyncRequest(rtc, sessionId, json)
                    }
                }
            }

            P2pFileProtocol.TYPE_NOTIF_SYNC_REQUEST -> {
                scope.launch {
                    notifSyncMutex.withLock {
                        handleNotificationSyncRequest(rtc, sessionId, json)
                    }
                }
            }

            P2pFileProtocol.TYPE_SYNC_ACK -> {
                scope.launch {
                    handleSyncAck(rtc, sessionId, json)
                }
            }

            P2pFileProtocol.TYPE_REMOTE_CTRL_STATUS_REQ -> {
                scope.launch {
                    remoteControlMutex.withLock {
                        handleRemoteControlStatusRequest(rtc, sessionId, json)
                    }
                }
            }

            P2pFileProtocol.TYPE_REMOTE_CTRL_CMD_REQ -> {
                scope.launch {
                    remoteControlMutex.withLock {
                        handleRemoteControlCommandRequest(rtc, sessionId, json)
                    }
                }
            }
        }
    }

    private fun handleRemoteControlStatusRequest(rtc: WebRtcManager, sessionId: String, json: JSONObject) {
        if (activeSessionId != sessionId || !rtc.isDataChannelOpen()) return
        val requestId = json.optString("requestId", "")
        val requestParentId = json.optString("parentId", "")
        val requestChildId = json.optString("childId", "")
        val authProof = json.optString("authProof", "")
        if (!verifySyncRequestAuth(
                sessionId = sessionId,
                requestParentId = requestParentId,
                requestChildId = requestChildId,
                requestId = requestId,
                action = P2pFileProtocol.TYPE_REMOTE_CTRL_STATUS_REQ,
                authProof = authProof
            )
        ) {
            Log.w(TAG, "Rejected unauthorized REMOTE_CTRL_STATUS_REQ requestId=$requestId")
            return
        }
        val state = remoteControlExecutor.captureState(requestId = requestId, childId = activeChildId)
        rtc.sendText(P2pFileProtocol.buildRemoteControlStatusRes(state))
    }

    private fun handleRemoteControlCommandRequest(rtc: WebRtcManager, sessionId: String, json: JSONObject) {
        if (activeSessionId != sessionId || !rtc.isDataChannelOpen()) return
        val requestId = json.optString("requestId", "")
        val requestParentId = json.optString("parentId", "")
        val requestChildId = json.optString("childId", "")
        val authProof = json.optString("authProof", "")
        val command = json.optString("command", "").trim()
        val params = json.optJSONObject("params") ?: JSONObject()

        val expectedAction = "${P2pFileProtocol.TYPE_REMOTE_CTRL_CMD_REQ}:$command"
        if (!verifySyncRequestAuth(
                sessionId = sessionId,
                requestParentId = requestParentId,
                requestChildId = requestChildId,
                requestId = requestId,
                action = expectedAction,
                authProof = authProof
            )
        ) {
            Log.w(TAG, "Rejected unauthorized REMOTE_CTRL_CMD_REQ ($command) requestId=$requestId")
            rtc.sendText(
                P2pFileProtocol.buildRemoteControlCmdRes(
                    P2pRemoteControlResult(
                        requestId = requestId,
                        command = command,
                        success = false,
                        message = "Unauthorized parent pairing for remote device control."
                    )
                )
            )
            return
        }

        val result = remoteControlExecutor.executeCommand(
            requestId = requestId,
            childId = activeChildId,
            command = command,
            params = params
        )
        rtc.sendText(P2pFileProtocol.buildRemoteControlCmdRes(result))
    }

    /**
     * Pushes a battery/charging update directly over the open WebRTC DataChannel
     * whenever ChildBatteryMonitor detects a real level or charging state change.
     */
    private fun pushBatteryStatusIfConnected(snapshot: BatterySnapshot) {
        val rtc = webRtcManager ?: return
        val sid = activeSessionId ?: return
        if (!rtc.isDataChannelOpen()) return
        scope.launch {
            sendDeviceStatusUpdate(
                rtc = rtc,
                sessionId = sid,
                requestId = "chg_${System.currentTimeMillis()}",
                snapshot = snapshot
            )
        }
    }

    private fun handleHeartbeatPing(rtc: WebRtcManager, sessionId: String, json: JSONObject) {
        if (activeSessionId != sessionId || !rtc.isDataChannelOpen()) return
        val ping = P2pFileProtocol.parseHeartbeatPing(json)
        val pingAction = "${P2pFileProtocol.TYPE_HEARTBEAT_PING}:${ping.timestampMs}"
        if (!verifySyncRequestAuth(sessionId, ping.parentId, ping.childId, ping.requestId, pingAction, ping.authProof)) {
            Log.w(TAG, "Rejected unauthorized HEARTBEAT_PING requestId=${ping.requestId}")
            return
        }
        val pongProof = P2pSyncAuthenticator.computeAuthProof(
            childId = activeChildId,
            parentId = activeSessionParentId,
            sessionId = sessionId,
            requestId = ping.requestId,
            action = "${P2pFileProtocol.TYPE_HEARTBEAT_PONG}:${ping.timestampMs}"
        )
        val pong = P2pHeartbeatPong(
            requestId = ping.requestId,
            childId = activeChildId,
            echoTimestampMs = ping.timestampMs,
            childTimeMs = System.currentTimeMillis(),
            authProof = pongProof
        )
        rtc.sendText(P2pFileProtocol.buildHeartbeatPong(pong))
    }

    private fun handleDeviceStatusRequest(rtc: WebRtcManager, sessionId: String, json: JSONObject) {
        if (activeSessionId != sessionId || !rtc.isDataChannelOpen()) return
        val requestId = json.optString("requestId", "")
        val requestParentId = json.optString("parentId", "")
        val requestChildId = json.optString("childId", "")
        val authProof = json.optString("authProof", "")
        if (!verifySyncRequestAuth(
                sessionId = sessionId,
                requestParentId = requestParentId,
                requestChildId = requestChildId,
                requestId = requestId,
                action = P2pFileProtocol.TYPE_DEVICE_STATUS_REQ,
                authProof = authProof
            )
        ) {
            Log.w(TAG, "Rejected unauthorized DEVICE_STATUS_REQ requestId=$requestId")
            return
        }
        val snapshot = batteryMonitor.getCurrentSnapshot()
        batteryMonitor.recordDispatchedSnapshot(snapshot)
        sendDeviceStatusUpdate(
            rtc = rtc,
            sessionId = sessionId,
            requestId = requestId,
            snapshot = snapshot
        )
    }

    private fun sendDeviceStatusUpdate(
        rtc: WebRtcManager,
        sessionId: String,
        requestId: String,
        snapshot: BatterySnapshot
    ) {
        val parentId = activeSessionParentId
        val childId = activeChildId
        if (parentId.isBlank() || childId.isBlank() || sessionId.isBlank() || !rtc.isDataChannelOpen()) return
        val authorizedParents = com.example.sync.BackgroundSyncPreferences.getAuthorizedParentIds(appContext)
        if (!P2pSyncAuthenticator.isSignalingParentAuthorized(authorizedParents, parentId)) {
            Log.w(TAG, "Blocked DEVICE_STATUS_UPDATE to unauthorized parentId")
            return
        }
        val action = "${P2pFileProtocol.TYPE_DEVICE_STATUS_UPDATE}:${snapshot.batteryLevel}:${snapshot.isCharging}:${snapshot.chargingState}:${snapshot.plugType}"
        val proof = P2pSyncAuthenticator.computeAuthProof(
            childId = childId,
            parentId = parentId,
            sessionId = sessionId,
            requestId = requestId,
            action = action
        )
        val status = P2pDeviceStatus(
            requestId = requestId,
            childId = childId,
            batteryLevel = snapshot.batteryLevel,
            isCharging = snapshot.isCharging,
            chargingState = snapshot.chargingState,
            plugType = snapshot.plugType,
            timestampMs = System.currentTimeMillis(),
            authProof = proof
        )
        rtc.sendText(P2pFileProtocol.buildDeviceStatusUpdate(status))
    }

    /**
     * Notifies an already-connected, authenticated Parent over WebRTC DataChannel when
     * new SMS or Call Log records were queued locally on the Child device.
     */
    fun notifyNewPendingRecordsAvailable() {
        val rtc = webRtcManager ?: return
        if (!rtc.isDataChannelOpen()) return
        scope.launch {
            try {
                val (pendingSms, pendingCalls) = localSyncRepository.getChildPendingCounts()
                val status = buildCurrentSyncStatus(
                    requestId = "push_${System.currentTimeMillis()}",
                    pendingSms = pendingSms,
                    pendingCalls = pendingCalls,
                    state = if (com.example.sync.BackgroundSyncPreferences.isBackgroundSyncEnabled(appContext)) "READY" else "PAUSED",
                    message = "Pending local records updated."
                )
                rtc.sendText(P2pFileProtocol.buildSyncStatus(status))
            } catch (_: Exception) {}
        }
    }

    private fun verifySyncRequestAuth(
        sessionId: String,
        requestParentId: String,
        requestChildId: String,
        requestId: String,
        action: String,
        authProof: String
    ): Boolean {
        val authorizedParents = com.example.sync.BackgroundSyncPreferences.getAuthorizedParentIds(appContext)
        val authOk = P2pSyncAuthenticator.verifyRequestAuthorization(
            authorizedParentIds = authorizedParents,
            sessionParentId = activeSessionParentId,
            requestParentId = requestParentId,
            expectedChildId = activeChildId,
            requestChildId = requestChildId,
            sessionId = sessionId,
            requestId = requestId,
            action = action,
            providedProof = authProof
        )
        if (!authOk) return false
        return replayGuard.checkAndRecord("$sessionId|$action|$requestId")
    }

    private fun buildCurrentSyncStatus(
        requestId: String,
        pendingSms: Int,
        pendingCalls: Int,
        state: String,
        message: String
    ): P2pSyncStatus {
        return P2pSyncStatus(
            requestId = requestId,
            syncEnabled = com.example.sync.BackgroundSyncPreferences.isBackgroundSyncEnabled(appContext),
            smsPermissionGranted = com.example.sync.BackgroundSyncPreferences.hasSmsPermission(appContext),
            callLogPermissionGranted = com.example.sync.BackgroundSyncPreferences.hasCallLogPermission(appContext),
            pendingSmsCount = pendingSms,
            pendingCallCount = pendingCalls,
            lastScanAt = com.example.sync.BackgroundSyncPreferences.getLastScanAt(appContext),
            state = state,
            message = message
        )
    }

    private suspend fun handleSmsSyncRequest(rtc: WebRtcManager, sessionId: String, json: JSONObject) {
        if (activeSessionId != sessionId || !rtc.isDataChannelOpen()) return
        val requestId = json.optString("requestId", "")
        val requestParentId = json.optString("parentId", "")
        val requestChildId = json.optString("childId", "")
        val authProof = json.optString("authProof", "")
        val sinceTimestamp = json.optLong("sinceTimestamp", 0L)
        val batchSize = json.optInt("batchSize", P2pFileProtocol.DEFAULT_SYNC_BATCH_SIZE)
            .coerceIn(1, P2pFileProtocol.MAX_SYNC_BATCH_SIZE)

        if (!verifySyncRequestAuth(sessionId, requestParentId, requestChildId, requestId, P2pFileProtocol.TYPE_SMS_SYNC_REQUEST, authProof)) {
            rtc.sendText(
                P2pFileProtocol.buildSyncError(
                    P2pSyncError(
                        requestId = requestId,
                        batchId = null,
                        category = P2pFileProtocol.SYNC_CATEGORY_SMS,
                        code = "UNAUTHORIZED",
                        message = "Parent pairing authorization failed for SMS sync."
                    )
                )
            )
            return
        }

        val syncEnabled = com.example.sync.BackgroundSyncPreferences.isBackgroundSyncEnabled(appContext)
        val smsPerm = com.example.sync.BackgroundSyncPreferences.hasSmsPermission(appContext)
        if (!syncEnabled) {
            val (pSms, pCalls) = localSyncRepository.getChildPendingCounts()
            rtc.sendText(P2pFileProtocol.buildSyncStatus(buildCurrentSyncStatus(requestId, pSms, pCalls, "PAUSED", "Background Sync is paused by Child user.")))
            rtc.sendText(
                P2pFileProtocol.buildSyncError(
                    P2pSyncError(
                        requestId = requestId,
                        batchId = null,
                        category = P2pFileProtocol.SYNC_CATEGORY_SMS,
                        code = "SYNC_PAUSED",
                        message = "Background Sync is disabled on the Child device."
                    )
                )
            )
            return
        }

        if (!smsPerm) {
            val (pSms, pCalls) = localSyncRepository.getChildPendingCounts()
            rtc.sendText(P2pFileProtocol.buildSyncStatus(buildCurrentSyncStatus(requestId, pSms, pCalls, "PERMISSION_DENIED", "SMS permission not granted on Child device.")))
            rtc.sendText(
                P2pFileProtocol.buildSyncError(
                    P2pSyncError(
                        requestId = requestId,
                        batchId = null,
                        category = P2pFileProtocol.SYNC_CATEGORY_SMS,
                        code = "PERMISSION_DENIED",
                        message = "READ_SMS permission is denied or revoked on the Child device."
                    )
                )
            )
            return
        }

        try {
            // Re-queue any stale unacknowledged batches from prior interrupted session before checking out
            com.example.sync.ChildSyncContentScanner.scanNewSmsToQueue(appContext, localSyncRepository)

            val batchId = "sms_b_${java.util.UUID.randomUUID().toString().replace("-", "").take(12)}"
            val (records, remainingPending) = localSyncRepository.checkoutNextSmsBatch(
                batchId = batchId,
                sinceTimestamp = sinceTimestamp,
                batchSize = batchSize
            )
            val remainingAfterThis = remainingPending.coerceAtLeast(0)
            val hasMore = remainingAfterThis > 0 && records.isNotEmpty()

            if (!waitForBufferDrain(rtc, batchId, sessionId)) {
                localSyncRepository.requeueSmsBatch(batchId)
                rtc.sendText(
                    P2pFileProtocol.buildSyncError(
                        P2pSyncError(
                            requestId = requestId,
                            batchId = batchId,
                            category = P2pFileProtocol.SYNC_CATEGORY_SMS,
                            code = "BACKPRESSURE_TIMEOUT",
                            message = "DataChannel buffer backpressure timeout while sending SMS batch."
                        )
                    )
                )
                return
            }

            val payload = P2pSmsSyncBatch(
                requestId = requestId,
                batchId = batchId,
                records = records.map { r ->
                    P2pSmsSyncRecord(
                        recordId = r.recordId,
                        providerId = r.providerId,
                        address = r.address,
                        body = r.body,
                        timestamp = r.timestamp,
                        smsType = r.smsType
                    )
                },
                hasMore = hasMore,
                pendingRemaining = remainingAfterThis,
                lastScannedAt = com.example.sync.BackgroundSyncPreferences.getLastScanAt(appContext)
            )

            val sent = rtc.sendText(P2pFileProtocol.buildSmsSyncBatch(payload))
            if (!sent) {
                localSyncRepository.requeueSmsBatch(batchId)
            } else {
                Log.d(TAG, "Dispatched SMS P2P batchId=$batchId count=${records.size} hasMore=$hasMore (awaiting SYNC_ACK)")
            }
        } catch (e: Exception) {
            Log.w(TAG, "SMS sync batch error: ${e.javaClass.simpleName}")
            rtc.sendText(
                P2pFileProtocol.buildSyncError(
                    P2pSyncError(
                        requestId = requestId,
                        batchId = null,
                        category = P2pFileProtocol.SYNC_CATEGORY_SMS,
                        code = "INTERNAL_ERROR",
                        message = "Failed preparing SMS sync batch on Child device."
                    )
                )
            )
        }
    }

    private suspend fun handleCallLogSyncRequest(rtc: WebRtcManager, sessionId: String, json: JSONObject) {
        if (activeSessionId != sessionId || !rtc.isDataChannelOpen()) return
        val requestId = json.optString("requestId", "")
        val requestParentId = json.optString("parentId", "")
        val requestChildId = json.optString("childId", "")
        val authProof = json.optString("authProof", "")
        val sinceTimestamp = json.optLong("sinceTimestamp", 0L)
        val batchSize = json.optInt("batchSize", P2pFileProtocol.DEFAULT_SYNC_BATCH_SIZE)
            .coerceIn(1, P2pFileProtocol.MAX_SYNC_BATCH_SIZE)

        if (!verifySyncRequestAuth(sessionId, requestParentId, requestChildId, requestId, P2pFileProtocol.TYPE_CALL_LOG_SYNC_REQUEST, authProof)) {
            rtc.sendText(
                P2pFileProtocol.buildSyncError(
                    P2pSyncError(
                        requestId = requestId,
                        batchId = null,
                        category = P2pFileProtocol.SYNC_CATEGORY_CALL_LOG,
                        code = "UNAUTHORIZED",
                        message = "Parent pairing authorization failed for Call Log sync."
                    )
                )
            )
            return
        }

        val syncEnabled = com.example.sync.BackgroundSyncPreferences.isBackgroundSyncEnabled(appContext)
        val callPerm = com.example.sync.BackgroundSyncPreferences.hasCallLogPermission(appContext)
        if (!syncEnabled) {
            val (pSms, pCalls) = localSyncRepository.getChildPendingCounts()
            rtc.sendText(P2pFileProtocol.buildSyncStatus(buildCurrentSyncStatus(requestId, pSms, pCalls, "PAUSED", "Background Sync is paused by Child user.")))
            rtc.sendText(
                P2pFileProtocol.buildSyncError(
                    P2pSyncError(
                        requestId = requestId,
                        batchId = null,
                        category = P2pFileProtocol.SYNC_CATEGORY_CALL_LOG,
                        code = "SYNC_PAUSED",
                        message = "Background Sync is disabled on the Child device."
                    )
                )
            )
            return
        }

        if (!callPerm) {
            val (pSms, pCalls) = localSyncRepository.getChildPendingCounts()
            rtc.sendText(P2pFileProtocol.buildSyncStatus(buildCurrentSyncStatus(requestId, pSms, pCalls, "PERMISSION_DENIED", "Call Log permission not granted on Child device.")))
            rtc.sendText(
                P2pFileProtocol.buildSyncError(
                    P2pSyncError(
                        requestId = requestId,
                        batchId = null,
                        category = P2pFileProtocol.SYNC_CATEGORY_CALL_LOG,
                        code = "PERMISSION_DENIED",
                        message = "READ_CALL_LOG permission is denied or revoked on the Child device."
                    )
                )
            )
            return
        }

        try {
            com.example.sync.ChildSyncContentScanner.scanNewCallsToQueue(appContext, localSyncRepository)

            val batchId = "call_b_${java.util.UUID.randomUUID().toString().replace("-", "").take(12)}"
            val (records, remainingPending) = localSyncRepository.checkoutNextCallBatch(
                batchId = batchId,
                sinceTimestamp = sinceTimestamp,
                batchSize = batchSize
            )
            val remainingAfterThis = remainingPending.coerceAtLeast(0)
            val hasMore = remainingAfterThis > 0 && records.isNotEmpty()

            if (!waitForBufferDrain(rtc, batchId, sessionId)) {
                localSyncRepository.requeueCallBatch(batchId)
                rtc.sendText(
                    P2pFileProtocol.buildSyncError(
                        P2pSyncError(
                            requestId = requestId,
                            batchId = batchId,
                            category = P2pFileProtocol.SYNC_CATEGORY_CALL_LOG,
                            code = "BACKPRESSURE_TIMEOUT",
                            message = "DataChannel buffer backpressure timeout while sending Call Log batch."
                        )
                    )
                )
                return
            }

            val payload = P2pCallSyncBatch(
                requestId = requestId,
                batchId = batchId,
                records = records.map { r ->
                    P2pCallSyncRecord(
                        recordId = r.recordId,
                        providerId = r.providerId,
                        number = r.number,
                        contactName = r.contactName,
                        callType = r.callType,
                        durationSec = r.durationSec,
                        timestamp = r.timestamp
                    )
                },
                hasMore = hasMore,
                pendingRemaining = remainingAfterThis,
                lastScannedAt = com.example.sync.BackgroundSyncPreferences.getLastScanAt(appContext)
            )

            val sent = rtc.sendText(P2pFileProtocol.buildCallLogSyncBatch(payload))
            if (!sent) {
                localSyncRepository.requeueCallBatch(batchId)
            } else {
                Log.d(TAG, "Dispatched CallLog P2P batchId=$batchId count=${records.size} hasMore=$hasMore (awaiting SYNC_ACK)")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Call Log sync batch error: ${e.javaClass.simpleName}")
            rtc.sendText(
                P2pFileProtocol.buildSyncError(
                    P2pSyncError(
                        requestId = requestId,
                        batchId = null,
                        category = P2pFileProtocol.SYNC_CATEGORY_CALL_LOG,
                        code = "INTERNAL_ERROR",
                        message = "Failed preparing Call Log sync batch on Child device."
                    )
                )
            )
        }
    }

    private suspend fun handleNotificationSyncRequest(rtc: WebRtcManager, sessionId: String, json: JSONObject) {
        if (activeSessionId != sessionId || !rtc.isDataChannelOpen()) return
        val requestId = json.optString("requestId", "")
        val requestParentId = json.optString("parentId", "")
        val requestChildId = json.optString("childId", "")
        val authProof = json.optString("authProof", "")
        val sinceTimestamp = json.optLong("sinceTimestamp", 0L)
        val batchSize = json.optInt("batchSize", P2pFileProtocol.DEFAULT_SYNC_BATCH_SIZE)
            .coerceIn(1, P2pFileProtocol.MAX_SYNC_BATCH_SIZE)

        if (!verifySyncRequestAuth(sessionId, requestParentId, requestChildId, requestId, P2pFileProtocol.TYPE_NOTIF_SYNC_REQUEST, authProof)) {
            rtc.sendText(
                P2pFileProtocol.buildSyncError(
                    P2pSyncError(
                        requestId = requestId,
                        batchId = null,
                        category = P2pFileProtocol.SYNC_CATEGORY_NOTIFICATIONS,
                        code = "UNAUTHORIZED",
                        message = "Parent pairing authorization failed for Notification sync."
                    )
                )
            )
            return
        }

        dispatchNotificationBatch(
            rtc = rtc,
            sessionId = sessionId,
            requestId = requestId,
            sinceTimestamp = sinceTimestamp,
            batchSize = batchSize,
            collectActiveFirst = true
        )
    }

    /**
     * Live-pushes newly captured notifications over the already-open authenticated WebRTC DataChannel
     * so they appear immediately on the Parent Dashboard without Firestore.
     */
    fun notifyNewNotificationsAvailable() {
        val rtc = webRtcManager ?: return
        val sid = activeSessionId ?: return
        val parentId = activeSessionParentId
        if (!rtc.isDataChannelOpen() || parentId.isBlank()) return
        val authorizedParents = com.example.sync.BackgroundSyncPreferences.getAuthorizedParentIds(appContext)
        if (!P2pSyncAuthenticator.isSignalingParentAuthorized(authorizedParents, parentId)) return

        scope.launch {
            notifSyncMutex.withLock {
                dispatchNotificationBatch(
                    rtc = rtc,
                    sessionId = sid,
                    requestId = "live_${System.currentTimeMillis()}",
                    sinceTimestamp = 0L,
                    batchSize = P2pFileProtocol.DEFAULT_SYNC_BATCH_SIZE,
                    collectActiveFirst = false
                )
            }
        }
    }

    private suspend fun dispatchNotificationBatch(
        rtc: WebRtcManager,
        sessionId: String,
        requestId: String,
        sinceTimestamp: Long,
        batchSize: Int,
        collectActiveFirst: Boolean
    ) {
        if (activeSessionId != sessionId || !rtc.isDataChannelOpen()) return
        try {
            if (collectActiveFirst) {
                com.example.service.PersistenceNotificationListenerService.collectActiveNotificationsToQueue(
                    appContext,
                    localSyncRepository
                )
            }
            val listenerEnabled = com.example.service.PersistenceNotificationListenerService.isNotificationListenerEnabled(appContext)
            val batchId = "notif_b_${java.util.UUID.randomUUID().toString().replace("-", "").take(12)}"
            val (records, remainingPending) = localSyncRepository.checkoutNextNotificationBatch(
                batchId = batchId,
                sinceTimestamp = sinceTimestamp,
                batchSize = batchSize
            )
            if (records.isEmpty() && requestId.startsWith("live_")) {
                return
            }
            val remainingAfterThis = remainingPending.coerceAtLeast(0)
            val hasMore = remainingAfterThis > 0 && records.isNotEmpty()

            if (!waitForBufferDrain(rtc, batchId, sessionId)) {
                localSyncRepository.requeueNotificationBatch(batchId)
                return
            }

            val payload = P2pNotificationSyncBatch(
                requestId = requestId,
                batchId = batchId,
                records = records.map { r ->
                    P2pNotificationRecord(
                        recordId = r.id,
                        packageName = r.packageName,
                        title = r.title,
                        text = r.text,
                        timestamp = r.timestamp
                    )
                },
                hasMore = hasMore,
                pendingRemaining = remainingAfterThis,
                listenerEnabled = listenerEnabled
            )
            val sent = rtc.sendText(P2pFileProtocol.buildNotificationSyncBatch(payload))
            if (!sent) {
                localSyncRepository.requeueNotificationBatch(batchId)
            } else {
                Log.d(TAG, "Dispatched Notification P2P batchId=$batchId count=${records.size} hasMore=$hasMore")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Notification sync batch error: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun handleSyncAck(rtc: WebRtcManager, sessionId: String, json: JSONObject) {
        if (activeSessionId != sessionId) return
        val ack = P2pFileProtocol.parseSyncAck(json)
        val expectedAction = "${P2pFileProtocol.TYPE_SYNC_ACK}:${ack.batchId}"
        if (!verifySyncRequestAuth(sessionId, ack.parentId, ack.childId, ack.requestId, expectedAction, ack.authProof)) {
            rtc.sendText(
                P2pFileProtocol.buildSyncError(
                    P2pSyncError(
                        requestId = ack.requestId,
                        batchId = ack.batchId,
                        category = ack.category,
                        code = "UNAUTHORIZED",
                        message = "Unauthorized SYNC_ACK rejected."
                    )
                )
            )
            return
        }

        if (!ack.status.equals("OK", ignoreCase = true)) {
            when (ack.category) {
                P2pFileProtocol.SYNC_CATEGORY_SMS -> localSyncRepository.requeueSmsBatch(ack.batchId)
                P2pFileProtocol.SYNC_CATEGORY_CALL_LOG -> localSyncRepository.requeueCallBatch(ack.batchId)
                P2pFileProtocol.SYNC_CATEGORY_NOTIFICATIONS -> localSyncRepository.requeueNotificationBatch(ack.batchId)
            }
            return
        }

        val ackedCount = when (ack.category) {
            P2pFileProtocol.SYNC_CATEGORY_SMS -> localSyncRepository.acknowledgeSmsRecords(ack.ackedRecordIds)
            P2pFileProtocol.SYNC_CATEGORY_CALL_LOG -> localSyncRepository.acknowledgeCallRecords(ack.ackedRecordIds)
            P2pFileProtocol.SYNC_CATEGORY_NOTIFICATIONS -> localSyncRepository.acknowledgeNotificationRecords(ack.ackedRecordIds)
            else -> 0
        }
        Log.d(TAG, "Verified SYNC_ACK for category=${ack.category} batchId=${ack.batchId} acked=$ackedCount")

        if (ack.category == P2pFileProtocol.SYNC_CATEGORY_NOTIFICATIONS) {
            return
        }

        val (pendingSms, pendingCalls) = localSyncRepository.getChildPendingCounts()
        val status = buildCurrentSyncStatus(
            requestId = ack.requestId,
            pendingSms = pendingSms,
            pendingCalls = pendingCalls,
            state = if (pendingSms == 0 && pendingCalls == 0) "COMPLETED" else "SYNCING",
            message = "Acknowledged $ackedCount record(s)."
        )
        if (rtc.isDataChannelOpen()) {
            rtc.sendText(P2pFileProtocol.buildSyncStatus(status))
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
        activeSessionParentId = ""
        cancelAllTransfers()
        processedParentCandidates.clear()
        replayGuard.clear()
        scope.launch {
            try {
                localSyncRepository.recoverInFlightQueuesAfterDisconnect()
            } catch (_: Exception) {}
        }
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
        batteryMonitor.stop()
        remoteControlExecutor.release()
        com.example.service.PersistenceNotificationListenerService.onNewNotificationQueued = null
        teardownActiveSession()
    }

    fun destroy() {
        stop()
        scope.cancel()
    }
}
