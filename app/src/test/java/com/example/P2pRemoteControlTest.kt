package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.p2p.ChildRemoteControlExecutor
import com.example.p2p.P2pFileProtocol
import com.example.p2p.P2pRemoteControlResult
import com.example.p2p.P2pRemoteControlState
import com.example.p2p.P2pSyncAuthenticator
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class P2pRemoteControlTest {

    @Test
    fun remoteControlStateAndResultRoundTripJsonSerialization() {
        val state = P2pRemoteControlState(
            requestId = "rcs_123",
            childId = "child_42",
            flashlightOn = true,
            flashlightSupported = true,
            ringerMode = "VIBRATE",
            mediaVolume = 9,
            mediaMaxVolume = 15,
            ringVolume = 4,
            ringMaxVolume = 7,
            alarmVolume = 6,
            alarmMaxVolume = 7,
            dndEnabled = true,
            dndPermissionGranted = true,
            brightnessPercent = 72,
            autoBrightness = false,
            autoRotate = true,
            screenTimeoutSec = 120,
            writeSettingsPermissionGranted = true,
            screenInteractive = true,
            wifiEnabled = true,
            bluetoothEnabled = null,
            deviceAdminActive = true,
            accessibilityActive = true,
            findPhoneRinging = false,
            timestampMs = 1_700_000_000_000L
        )

        val statusRaw = P2pFileProtocol.buildRemoteControlStatusRes(state)
        val statusJson = JSONObject(statusRaw)
        assertEquals(P2pFileProtocol.TYPE_REMOTE_CTRL_STATUS_RES, statusJson.getString("type"))
        val parsedState = P2pFileProtocol.parseRemoteControlState(statusJson)
        assertEquals(state, parsedState)
        assertNull(parsedState.bluetoothEnabled)

        val result = P2pRemoteControlResult(
            requestId = "rcm_99",
            command = P2pFileProtocol.CMD_SET_TORCH,
            success = true,
            message = "Flashlight turned ON.",
            updatedState = state
        )
        val resRaw = P2pFileProtocol.buildRemoteControlCmdRes(result)
        val resJson = JSONObject(resRaw)
        assertEquals(P2pFileProtocol.TYPE_REMOTE_CTRL_CMD_RES, resJson.getString("type"))
        val parsedRes = P2pFileProtocol.parseRemoteControlCmdRes(resJson)
        assertEquals(result, parsedRes)
        assertNotNull(parsedRes.updatedState)
        assertTrue(parsedRes.updatedState!!.flashlightOn)
    }

    @Test
    fun remoteControlCommandAuthRejectsTamperedOrUnauthorizedParent() {
        val childId = "child_abc"
        val parentId = "parent_ok"
        val sessionId = "sess_1"
        val reqId = "rcm_1"
        val action = "${P2pFileProtocol.TYPE_REMOTE_CTRL_CMD_REQ}:${P2pFileProtocol.CMD_LOCK_SCREEN}"

        val validProof = P2pSyncAuthenticator.computeAuthProof(
            childId = childId,
            parentId = parentId,
            sessionId = sessionId,
            requestId = reqId,
            action = action
        )

        assertTrue(
            P2pSyncAuthenticator.verifyRequestAuthorization(
                authorizedParentIds = setOf(parentId),
                sessionParentId = parentId,
                requestParentId = parentId,
                expectedChildId = childId,
                requestChildId = childId,
                sessionId = sessionId,
                requestId = reqId,
                action = action,
                providedProof = validProof
            )
        )

        // Tampering command name invalidates HMAC
        val tamperedAction = "${P2pFileProtocol.TYPE_REMOTE_CTRL_CMD_REQ}:${P2pFileProtocol.CMD_SET_TORCH}"
        assertFalse(
            P2pSyncAuthenticator.verifyRequestAuthorization(
                authorizedParentIds = setOf(parentId),
                sessionParentId = parentId,
                requestParentId = parentId,
                expectedChildId = childId,
                requestChildId = childId,
                sessionId = sessionId,
                requestId = reqId,
                action = tamperedAction,
                providedProof = validProof
            )
        )

        // Unpaired parent rejected
        assertFalse(
            P2pSyncAuthenticator.verifyRequestAuthorization(
                authorizedParentIds = setOf("other_parent"),
                sessionParentId = parentId,
                requestParentId = parentId,
                expectedChildId = childId,
                requestChildId = childId,
                sessionId = sessionId,
                requestId = reqId,
                action = action,
                providedProof = validProof
            )
        )
    }

    @Test
    fun childRemoteControlExecutorCapturesStateAndValidatesCommandsSafely() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val executor = ChildRemoteControlExecutor(context)
        try {
            val state = executor.captureState("req_1", "child_1")
            assertEquals("req_1", state.requestId)
            assertEquals("child_1", state.childId)
            assertTrue(state.mediaMaxVolume >= 1)
            assertTrue(state.brightnessPercent in 0..100)

            val unknownRes = executor.executeCommand("req_2", "child_1", "NON_EXISTENT_CMD", JSONObject())
            assertFalse(unknownRes.success)
            assertNotNull(unknownRes.updatedState)

            val emptyTts = executor.executeCommand(
                "req_3",
                "child_1",
                P2pFileProtocol.CMD_SPEAK_TTS,
                JSONObject().put("text", "   ")
            )
            assertFalse(emptyTts.success)

            val volRes = executor.executeCommand(
                "req_4",
                "child_1",
                P2pFileProtocol.CMD_SET_VOLUME,
                JSONObject().put("stream", "MEDIA").put("level", 3)
            )
            assertTrue(volRes.success)
            assertEquals(3, volRes.updatedState?.mediaVolume)
        } finally {
            executor.release()
        }
    }
}
