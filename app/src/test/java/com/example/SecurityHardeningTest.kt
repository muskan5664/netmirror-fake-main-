package com.example

import com.example.p2p.DownloadedFileSaver
import com.example.p2p.P2pFileProtocol
import com.example.p2p.P2pReplayGuard
import com.example.p2p.P2pSyncAuthenticator
import com.example.ui.child.PinUnlockVerifier
import com.example.ui.parent.LiveMapSecurity
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecurityHardeningTest {

    @Test
    fun pinUnlockVerifier_rejectsHardcoded1234BackdoorAndArbitraryPins() {
        // Configured PIN is 8492 — universal "1234" backdoor MUST fail
        assertFalse(PinUnlockVerifier.verifyPin("1234", "8492"))
        assertFalse(PinUnlockVerifier.verifyPin("0000", "8492"))
        // Blank configured PIN must NOT accept arbitrary 4-digit input
        assertFalse(PinUnlockVerifier.verifyPin("9999", ""))
        assertFalse(PinUnlockVerifier.verifyPin("", "8492"))
        // Exact configured PIN succeeds
        assertTrue(PinUnlockVerifier.verifyPin("8492", "8492"))
        assertTrue(PinUnlockVerifier.verifyPin(" 8492 ", "8492"))
    }

    @Test
    fun liveMapSecurity_escapesHtmlScriptInjectionAndEnforcesUrlAllowlist() {
        val maliciousName = "Kid<img src=x onerror=alert('xss')>\"&"
        val escaped = LiveMapSecurity.escapeHtmlText(maliciousName)
        assertFalse(escaped.contains("<"))
        assertFalse(escaped.contains(">"))
        assertFalse(escaped.contains("\""))
        assertFalse(escaped.contains("'"))
        assertEquals(
            "Kid&lt;img src=x onerror=alert(&#39;xss&#39;)&gt;&quot;&amp;",
            escaped
        )

        // Allowed OpenStreetMap HTTPS URLs
        assertTrue(LiveMapSecurity.isAllowedMapUrl("https://www.openstreetmap.org/export/embed.html?bbox=1,2,3,4"))
        assertTrue(LiveMapSecurity.isAllowedMapUrl("https://tile.openstreetmap.org/1/2/3.png"))
        assertTrue(LiveMapSecurity.isAllowedMapUrl("https://openstreetmap.org/"))

        // Disallowed / dangerous schemes and hosts
        assertFalse(LiveMapSecurity.isAllowedMapUrl("javascript:alert(1)"))
        assertFalse(LiveMapSecurity.isAllowedMapUrl("file:///etc/passwd"))
        assertFalse(LiveMapSecurity.isAllowedMapUrl("http://www.openstreetmap.org/"))
        assertFalse(LiveMapSecurity.isAllowedMapUrl("https://evil-openstreetmap.org/"))
        assertFalse(LiveMapSecurity.isAllowedMapUrl("https://www.openstreetmap.org@evil.com/"))
        assertFalse(LiveMapSecurity.isAllowedMapUrl("data:text/html,<script>alert(1)</script>"))
    }

    @Test
    fun downloadedFileSaver_blocksPathTraversalAndDotNames() {
        val traversed = DownloadedFileSaver.sanitizeFileName("../../etc/passwd")
        assertFalse(traversed.contains(".."))
        assertFalse(traversed.contains("/"))
        assertEquals("passwd", traversed)

        val dotOnly = DownloadedFileSaver.sanitizeFileName("..")
        assertTrue(dotOnly.startsWith("downloaded_file_"))

        val hiddenDot = DownloadedFileSaver.sanitizeFileName("...bashrc")
        assertFalse(hiddenDot.startsWith("."))
        assertFalse(hiddenDot.contains(".."))
    }

    @Test
    fun p2pSignalingAuthorization_failsClosedWhenUnpairedOrBlank() {
        val paired = setOf("parent_alpha_01")
        assertTrue(P2pSyncAuthenticator.isSignalingParentAuthorized(paired, "parent_alpha_01"))
        assertFalse(P2pSyncAuthenticator.isSignalingParentAuthorized(paired, "attacker_parent"))
        assertFalse(P2pSyncAuthenticator.isSignalingParentAuthorized(paired, ""))
        assertFalse(P2pSyncAuthenticator.isSignalingParentAuthorized(emptySet(), "parent_alpha_01"))
        assertFalse(P2pSyncAuthenticator.isSignalingParentAuthorized(emptySet(), ""))
    }

    @Test
    fun p2pReplayGuard_blocksDuplicateRequestIdsWithinSession() {
        val guard = P2pReplayGuard(maxEntries = 4)
        assertFalse(guard.checkAndRecord(""))
        assertTrue(guard.checkAndRecord("sess1|LIST_DIR_REQ|dir_101"))
        // Immediate replay of exact same requestId MUST be rejected
        assertFalse(guard.checkAndRecord("sess1|LIST_DIR_REQ|dir_101"))
        // Distinct requestId is allowed
        assertTrue(guard.checkAndRecord("sess1|LIST_DIR_REQ|dir_102"))
        // After clear (new session), guard resets cleanly
        guard.clear()
        assertTrue(guard.checkAndRecord("sess1|LIST_DIR_REQ|dir_101"))
    }

    @Test
    fun p2pFileAndAppRequests_includeVerifiableAuthProofs() {
        val childId = "child_demo_100"
        val parentId = "parent_demo_200"
        val sessionId = "sess_xyz_789"
        val reqId = "dir_abc123"
        val transferId = P2pFileProtocol.normalizeTransferId("trf_9988776655443322")
        val targetPath = "/storage/emulated/0/Download/report.pdf"

        val listProof = P2pSyncAuthenticator.computeAuthProof(
            childId = childId,
            parentId = parentId,
            sessionId = sessionId,
            requestId = reqId,
            action = P2pFileProtocol.TYPE_LIST_DIR_REQ
        )
        val listJson = JSONObject(
            P2pFileProtocol.buildListDirReq(
                requestId = reqId,
                path = "/storage/emulated/0/Download",
                parentId = parentId,
                childId = childId,
                authProof = listProof
            )
        )
        assertTrue(
            P2pSyncAuthenticator.verifyRequestAuthorization(
                authorizedParentIds = setOf(parentId),
                sessionParentId = parentId,
                requestParentId = listJson.getString("parentId"),
                expectedChildId = childId,
                requestChildId = listJson.getString("childId"),
                sessionId = sessionId,
                requestId = listJson.getString("requestId"),
                action = P2pFileProtocol.TYPE_LIST_DIR_REQ,
                providedProof = listJson.getString("authProof")
            )
        )

        val fileProof = P2pSyncAuthenticator.computeAuthProof(
            childId = childId,
            parentId = parentId,
            sessionId = sessionId,
            requestId = transferId,
            action = "${P2pFileProtocol.TYPE_FILE_GET_REQ}:$targetPath"
        )
        val fileJson = JSONObject(
            P2pFileProtocol.buildFileGetReq(
                transferId = transferId,
                path = targetPath,
                parentId = parentId,
                childId = childId,
                authProof = fileProof
            )
        )
        // Valid path succeeds
        assertTrue(
            P2pSyncAuthenticator.verifyRequestAuthorization(
                authorizedParentIds = setOf(parentId),
                sessionParentId = parentId,
                requestParentId = fileJson.getString("parentId"),
                expectedChildId = childId,
                requestChildId = fileJson.getString("childId"),
                sessionId = sessionId,
                requestId = fileJson.getString("transferId"),
                action = "${P2pFileProtocol.TYPE_FILE_GET_REQ}:$targetPath",
                providedProof = fileJson.getString("authProof")
            )
        )
        // Tampering with requested file path invalidates the HMAC proof
        assertFalse(
            P2pSyncAuthenticator.verifyRequestAuthorization(
                authorizedParentIds = setOf(parentId),
                sessionParentId = parentId,
                requestParentId = fileJson.getString("parentId"),
                expectedChildId = childId,
                requestChildId = fileJson.getString("childId"),
                sessionId = sessionId,
                requestId = fileJson.getString("transferId"),
                action = "${P2pFileProtocol.TYPE_FILE_GET_REQ}:/storage/emulated/0/DCIM/other.jpg",
                providedProof = fileJson.getString("authProof")
            )
        )
    }
}
