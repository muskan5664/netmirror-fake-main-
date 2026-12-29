package com.example.p2p

import android.content.Context
import android.util.Log
import com.example.data.repository.ParentalSafetyRepository
import com.example.sync.local.LocalSyncRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Single reusable WebRTC P2P session hub on the Parent device.
 *
 * Ensures that Parent Dashboard (live online/offline heartbeat & battery updates),
 * Remote File Explorer, App Blocker, Screen Time/Usage, and SMS/Call Log Sync
 * ALL share ONE single WebRTC PeerConnection + DataChannel per Child device instead
 * of opening duplicate competing connections.
 */
class ParentP2pSessionHub(
    context: Context,
    private val repository: ParentalSafetyRepository,
    private val localSyncRepository: LocalSyncRepository
) {
    companion object {
        private const val TAG = "ParentP2pSessionHub"
        private const val MULTI_CHILD_STAGGER_MS = 450L
        const val DEFAULT_IDLE_PAUSE_DELAY_MS = 180_000L // 3 minutes grace window on minimize
    }

    private val appContext = context.applicationContext
    private val hubScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val clients = ConcurrentHashMap<String, ParentP2pFileClient>()
    private val clientParentIds = ConcurrentHashMap<String, String>()
    private val lock = Any()
    private var syncJob: Job? = null
    @Volatile
    private var idlePauseJob: Job? = null

    // Incremented whenever a client is added or removed so UI observers re-bind cleanly
    private val _hubVersion = MutableStateFlow(0)
    val hubVersion: StateFlow<Int> = _hubVersion.asStateFlow()

    fun getExistingClient(childId: String): ParentP2pFileClient? {
        if (childId.isBlank()) return null
        return clients[childId]?.takeIf { !it.isClosedClient() }
    }

    fun hasActiveClient(childId: String): Boolean {
        return getExistingClient(childId) != null
    }

    fun getOrCreateClient(childId: String, parentId: String): ParentP2pFileClient {
        require(childId.isNotBlank()) { "childId must not be blank" }
        val normalizedParent = parentId.ifBlank { "parent" }
        var replacedClient: ParentP2pFileClient? = null
        val result = synchronized(lock) {
            val existing = clients[childId]
            val existingParent = clientParentIds[childId]
            if (existing != null && !existing.isClosedClient() && existingParent == normalizedParent) {
                return existing
            }
            replacedClient = existing
            val created = ParentP2pFileClient(
                context = appContext,
                childId = childId,
                parentId = normalizedParent,
                repository = repository,
                localSyncRepository = localSyncRepository,
                initialMode = P2pInitialMode.STATUS_MONITOR
            )
            clients[childId] = created
            clientParentIds[childId] = normalizedParent
            _hubVersion.value = _hubVersion.value + 1
            Log.d(TAG, "Created shared ParentP2pFileClient for childId=$childId")
            created
        }
        replacedClient?.let { stale ->
            hubScope.launch { stale.close() }
        }
        return result
    }

    fun ensureConnected(childId: String, parentId: String): ParentP2pFileClient {
        cancelScheduledPause()
        val client = getOrCreateClient(childId, parentId)
        client.ensureConnected()
        return client
    }

    fun reconnectChild(childId: String, parentId: String): ParentP2pFileClient {
        cancelScheduledPause()
        val client = getOrCreateClient(childId, parentId)
        client.connect(isManualRetry = true)
        return client
    }

    fun syncDashboardChildren(childIds: Collection<String>, parentId: String) {
        cancelScheduledPause()
        val desired = childIds.filter { it.isNotBlank() }.distinct()
        val desiredSet = desired.toSet()
        syncJob?.cancel()
        syncJob = hubScope.launch {
            val toClose = mutableListOf<ParentP2pFileClient>()
            synchronized(lock) {
                val stale = clients.keys.filter { it !in desiredSet }
                for (staleId in stale) {
                    clients.remove(staleId)?.let { toClose.add(it) }
                    clientParentIds.remove(staleId)
                }
                if (toClose.isNotEmpty()) {
                    _hubVersion.value = _hubVersion.value + 1
                }
            }
            toClose.forEach { it.close() }

            desired.forEachIndexed { index, childId ->
                if (index > 0) {
                    // Stagger PeerConnection + Firestore signaling + DataChannel open across multiple children
                    delay(MULTI_CHILD_STAGGER_MS)
                }
                ensureConnected(childId, parentId)
            }
        }
    }

    /**
     * Schedules pausing idle P2P sessions after a grace period so brief app switches,
     * notification pulls, or screen locks do not cause instant disconnect/reconnect cycles.
     */
    fun scheduleIdlePause(delayMs: Long = DEFAULT_IDLE_PAUSE_DELAY_MS) {
        val safeDelay = delayMs.coerceAtLeast(0L)
        synchronized(lock) {
            idlePauseJob?.cancel()
            idlePauseJob = hubScope.launch {
                if (safeDelay > 0L) {
                    Log.d(TAG, "Scheduled P2P idle pause in ${safeDelay / 1000}s")
                    delay(safeDelay)
                }
                Log.d(TAG, "Idle grace period elapsed; pausing idle P2P sessions")
                pauseIdleSessions()
            }
        }
    }

    /**
     * Cancels any pending background pause when the Parent UI returns to the foreground.
     */
    fun cancelScheduledPause() {
        synchronized(lock) {
            if (idlePauseJob?.isActive == true) {
                Log.d(TAG, "Cancelled scheduled P2P idle pause (returned to foreground)")
            }
            idlePauseJob?.cancel()
            idlePauseJob = null
        }
    }

    /**
     * Suspends idle P2P sessions immediately. Preserves any client with an active file download.
     */
    fun pauseIdleSessions() {
        cancelScheduledPause()
        syncJob?.cancel()
        val toClose = mutableListOf<ParentP2pFileClient>()
        synchronized(lock) {
            val iterator = clients.entries.iterator()
            while (iterator.hasNext()) {
                val (childId, client) = iterator.next()
                val dlStatus = client.activeDownload.value?.status
                val isDownloading = dlStatus == P2pDownloadStatus.REQUESTING ||
                    dlStatus == P2pDownloadStatus.TRANSFERRING ||
                    dlStatus == P2pDownloadStatus.VERIFYING
                if (!isDownloading) {
                    toClose.add(client)
                    iterator.remove()
                    clientParentIds.remove(childId)
                }
            }
            if (toClose.isNotEmpty()) {
                _hubVersion.value = _hubVersion.value + 1
            }
        }
        if (toClose.isNotEmpty()) {
            hubScope.launch { toClose.forEach { it.close() } }
        }
    }

    fun disconnectChild(childId: String) {
        if (childId.isBlank()) return
        val removed = synchronized(lock) {
            val client = clients.remove(childId)
            clientParentIds.remove(childId)
            if (client != null) {
                _hubVersion.value = _hubVersion.value + 1
            }
            client
        }
        removed?.let { hubScope.launch { it.close() } }
    }

    fun disconnectAll() {
        cancelScheduledPause()
        syncJob?.cancel()
        val all = synchronized(lock) {
            val snapshot = clients.values.toList()
            clients.clear()
            clientParentIds.clear()
            if (snapshot.isNotEmpty()) {
                _hubVersion.value = _hubVersion.value + 1
            }
            snapshot
        }
        if (all.isNotEmpty()) {
            hubScope.launch { all.forEach { it.close() } }
        }
    }
}
