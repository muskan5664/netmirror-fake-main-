package com.example.p2p

import android.content.Context
import android.util.Log
import com.example.data.repository.ParentalSafetyRepository
import com.example.sync.local.LocalSyncRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    }

    private val appContext = context.applicationContext
    private val clients = ConcurrentHashMap<String, ParentP2pFileClient>()
    private val clientParentIds = ConcurrentHashMap<String, String>()
    private val lock = Any()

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
        synchronized(lock) {
            val existing = clients[childId]
            val existingParent = clientParentIds[childId]
            if (existing != null && !existing.isClosedClient() && existingParent == normalizedParent) {
                return existing
            }
            existing?.close()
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
            return created
        }
    }

    fun ensureConnected(childId: String, parentId: String): ParentP2pFileClient {
        val client = getOrCreateClient(childId, parentId)
        client.ensureConnected()
        return client
    }

    fun reconnectChild(childId: String, parentId: String): ParentP2pFileClient {
        val client = getOrCreateClient(childId, parentId)
        client.connect(isManualRetry = true)
        return client
    }

    fun syncDashboardChildren(childIds: Collection<String>, parentId: String) {
        val desired = childIds.filter { it.isNotBlank() }.toSet()
        synchronized(lock) {
            val stale = clients.keys.filter { it !in desired }
            for (staleId in stale) {
                clients.remove(staleId)?.close()
                clientParentIds.remove(staleId)
            }
            if (stale.isNotEmpty()) {
                _hubVersion.value = _hubVersion.value + 1
            }
        }
        for (childId in desired) {
            ensureConnected(childId, parentId)
        }
    }

    /**
     * Suspends idle P2P sessions when Parent UI leaves the foreground to respect
     * Android battery/background limits. Preserves any client with an active file download.
     */
    fun pauseIdleSessions() {
        synchronized(lock) {
            var changed = false
            val iterator = clients.entries.iterator()
            while (iterator.hasNext()) {
                val (childId, client) = iterator.next()
                val dlStatus = client.activeDownload.value?.status
                val isDownloading = dlStatus == P2pDownloadStatus.REQUESTING ||
                    dlStatus == P2pDownloadStatus.TRANSFERRING ||
                    dlStatus == P2pDownloadStatus.VERIFYING
                if (!isDownloading) {
                    client.close()
                    iterator.remove()
                    clientParentIds.remove(childId)
                    changed = true
                }
            }
            if (changed) {
                _hubVersion.value = _hubVersion.value + 1
            }
        }
    }

    fun disconnectChild(childId: String) {
        if (childId.isBlank()) return
        synchronized(lock) {
            val removed = clients.remove(childId)
            clientParentIds.remove(childId)
            removed?.close()
            if (removed != null) {
                _hubVersion.value = _hubVersion.value + 1
            }
        }
    }

    fun disconnectAll() {
        synchronized(lock) {
            val all = clients.values.toList()
            clients.clear()
            clientParentIds.clear()
            all.forEach { it.close() }
            if (all.isNotEmpty()) {
                _hubVersion.value = _hubVersion.value + 1
            }
        }
    }
}
