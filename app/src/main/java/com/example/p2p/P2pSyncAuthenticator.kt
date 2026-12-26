package com.example.p2p

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Verifies pairing authorization and per-session HMAC-SHA256 request authentication
 * for P2P SMS & Call Log synchronization over WebRTC DataChannel.
 *
 * Ensures the Child device NEVER trusts an arbitrary Firestore session document or
 * unverified DataChannel request without verifying that:
 *  1. The requesting parentId is explicitly in the Child's locally cached paired parent allowlist.
 *  2. The session's signaling parentId matches the request's parentId.
 *  3. The HMAC-SHA256 proof binds (childId, parentId, sessionId, requestId, action).
 */
object P2pSyncAuthenticator {

    private const val HMAC_ALGO = "HmacSHA256"

    fun computeAuthProof(
        childId: String,
        parentId: String,
        sessionId: String,
        requestId: String,
        action: String
    ): String {
        if (childId.isBlank() || parentId.isBlank() || sessionId.isBlank() || requestId.isBlank()) {
            return ""
        }
        val keyMaterial = "parental_safety_p2p_v1|$childId|$parentId".toByteArray(StandardCharsets.UTF_8)
        val payload = "$sessionId|$requestId|$action".toByteArray(StandardCharsets.UTF_8)
        val mac = Mac.getInstance(HMAC_ALGO)
        mac.init(SecretKeySpec(keyMaterial, HMAC_ALGO))
        val digest = mac.doFinal(payload)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(String.format("%02x", b))
        }
        return sb.toString()
    }

    fun verifyRequestAuthorization(
        authorizedParentIds: Set<String>,
        sessionParentId: String,
        requestParentId: String,
        expectedChildId: String,
        requestChildId: String,
        sessionId: String,
        requestId: String,
        action: String,
        providedProof: String
    ): Boolean {
        if (expectedChildId.isBlank() || requestChildId != expectedChildId) return false
        if (sessionParentId.isBlank() || requestParentId.isBlank()) return false
        if (sessionParentId != requestParentId) return false
        if (authorizedParentIds.isEmpty() || requestParentId !in authorizedParentIds) return false
        if (providedProof.isBlank() || sessionId.isBlank() || requestId.isBlank()) return false

        val expectedProof = computeAuthProof(
            childId = expectedChildId,
            parentId = requestParentId,
            sessionId = sessionId,
            requestId = requestId,
            action = action
        )
        if (expectedProof.isEmpty()) return false
        return MessageDigest.isEqual(
            expectedProof.toByteArray(StandardCharsets.UTF_8),
            providedProof.trim().lowercase().toByteArray(StandardCharsets.UTF_8)
        )
    }

    /**
     * Verifies an authenticated response or push frame sent from the Child device to the Parent
     * (e.g., HEARTBEAT_PONG, DEVICE_STATUS_UPDATE) bound to the active pairing & sessionId.
     */
    fun verifyChildResponseProof(
        expectedChildId: String,
        responseChildId: String,
        parentId: String,
        sessionId: String,
        requestId: String,
        action: String,
        providedProof: String
    ): Boolean {
        if (expectedChildId.isBlank() || responseChildId != expectedChildId) return false
        if (parentId.isBlank() || sessionId.isBlank() || requestId.isBlank() || providedProof.isBlank()) {
            return false
        }
        val expectedProof = computeAuthProof(
            childId = expectedChildId,
            parentId = parentId,
            sessionId = sessionId,
            requestId = requestId,
            action = action
        )
        if (expectedProof.isEmpty()) return false
        return MessageDigest.isEqual(
            expectedProof.toByteArray(StandardCharsets.UTF_8),
            providedProof.trim().lowercase().toByteArray(StandardCharsets.UTF_8)
        )
    }

    /**
     * Fail-closed check used before accepting a WebRTC signaling offer or pushing telemetry.
     * Rejects blank parent IDs and empty local pairing allowlists.
     */
    fun isSignalingParentAuthorized(
        authorizedParentIds: Set<String>,
        sessionParentId: String
    ): Boolean {
        val cleanParentId = sessionParentId.trim()
        if (cleanParentId.isEmpty() || authorizedParentIds.isEmpty()) return false
        return cleanParentId in authorizedParentIds
    }
}

/**
 * Thread-safe bounded replay cache preventing re-execution of previously processed
 * authenticated DataChannel requests within a session.
 */
class P2pReplayGuard(private val maxEntries: Int = 2048) {
    private val seenKeys = LinkedHashSet<String>()

    @Synchronized
    fun checkAndRecord(key: String): Boolean {
        val normalized = key.trim()
        if (normalized.isEmpty()) return false
        if (normalized in seenKeys) return false
        if (seenKeys.size >= maxEntries) {
            val iterator = seenKeys.iterator()
            if (iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            }
        }
        seenKeys.add(normalized)
        return true
    }

    @Synchronized
    fun clear() {
        seenKeys.clear()
    }
}


