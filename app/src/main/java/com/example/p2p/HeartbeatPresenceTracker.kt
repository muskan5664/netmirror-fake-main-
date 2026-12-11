package com.example.p2p

/**
 * Pure, deterministic presence and heartbeat timeout tracker used by ParentP2pFileClient.
 *
 * Guarantees truthful Online/Offline state:
 * - Online ONLY when DataChannel is open AND an authenticated heartbeat/status has been
 *   verified in the current session within [heartbeatTimeoutMs].
 * - Offline immediately upon disconnect, close, or heartbeat timeout.
 * - [lastSeenAt] updates ONLY on verified authenticated Child heartbeat/status frames.
 */
class HeartbeatPresenceTracker(
    private val heartbeatTimeoutMs: Long = DEFAULT_HEARTBEAT_TIMEOUT_MS,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    companion object {
        const val DEFAULT_HEARTBEAT_INTERVAL_MS = 10_000L
        const val DEFAULT_HEARTBEAT_TIMEOUT_MS = 25_000L
    }

    @Volatile
    var isChannelOpen: Boolean = false
        private set

    @Volatile
    var isAuthenticatedOnline: Boolean = false
        private set

    @Volatile
    var channelOpenedAtMs: Long = 0L
        private set

    @Volatile
    var lastHeartbeatAckAtMs: Long = 0L
        private set

    @Volatile
    var lastSeenAtMs: Long = 0L
        private set

    @Volatile
    var lastLatencyMs: Long? = null
        private set

    private val lock = Any()

    fun onChannelOpened() {
        synchronized(lock) {
            isChannelOpen = true
            // Do NOT claim Online yet until at least one authenticated heartbeat/status arrives
            isAuthenticatedOnline = false
            channelOpenedAtMs = clock()
            lastHeartbeatAckAtMs = 0L
            lastLatencyMs = null
        }
    }

    fun onVerifiedHeartbeatPong(echoTimestampMs: Long): Long {
        synchronized(lock) {
            val now = clock()
            lastHeartbeatAckAtMs = now
            lastSeenAtMs = maxOf(lastSeenAtMs, now)
            if (echoTimestampMs > 0L && now >= echoTimestampMs) {
                lastLatencyMs = now - echoTimestampMs
            }
            if (isChannelOpen) {
                isAuthenticatedOnline = true
            }
            return lastSeenAtMs
        }
    }

    fun onVerifiedDeviceStatus(): Long {
        synchronized(lock) {
            val now = clock()
            lastHeartbeatAckAtMs = now
            lastSeenAtMs = maxOf(lastSeenAtMs, now)
            if (isChannelOpen) {
                isAuthenticatedOnline = true
            }
            return lastSeenAtMs
        }
    }

    /**
     * Checks whether the active channel has exceeded [heartbeatTimeoutMs] without a verified
     * heartbeat response. Returns true if timed out (and transitions online state to false).
     */
    fun checkHeartbeatTimeout(): Boolean {
        synchronized(lock) {
            if (!isChannelOpen) return false
            val now = clock()
            val referenceMs = if (lastHeartbeatAckAtMs > 0L) lastHeartbeatAckAtMs else channelOpenedAtMs
            if (referenceMs <= 0L) return false
            if (now - referenceMs > heartbeatTimeoutMs) {
                isAuthenticatedOnline = false
                return true
            }
            return false
        }
    }

    fun onDisconnected() {
        synchronized(lock) {
            isChannelOpen = false
            isAuthenticatedOnline = false
            channelOpenedAtMs = 0L
            lastLatencyMs = null
        }
    }
}
