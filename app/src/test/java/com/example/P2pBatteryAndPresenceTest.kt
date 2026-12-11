package com.example

import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.repository.ParentalSafetyRepository
import com.example.p2p.BatterySnapshot
import com.example.p2p.ChildBatteryMonitor
import com.example.p2p.HeartbeatPresenceTracker
import com.example.p2p.P2pDeviceStatus
import com.example.p2p.P2pFileProtocol
import com.example.p2p.P2pHeartbeatPing
import com.example.p2p.P2pHeartbeatPong
import com.example.p2p.P2pSyncAuthenticator
import com.example.p2p.ParentP2pSessionHub
import com.example.sync.local.LocalCryptoHelper
import com.example.sync.local.LocalSyncRepository
import com.example.sync.local.SyncLocalDatabase
import com.example.ui.parent.formatChargingStateLabel
import com.example.ui.parent.formatLastSeen
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import java.lang.reflect.Proxy
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class P2pBatteryAndPresenceTest {

    @Test
    fun batteryMonitorParsesChargingStatesAndDeduplicatesNoisyBroadcasts() {
        val acIntent = Intent(Intent.ACTION_BATTERY_CHANGED).apply {
            putExtra(BatteryManager.EXTRA_LEVEL, 73)
            putExtra(BatteryManager.EXTRA_SCALE, 100)
            putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_CHARGING)
            putExtra(BatteryManager.EXTRA_PLUGGED, BatteryManager.BATTERY_PLUGGED_AC)
        }
        val acSnap = ChildBatteryMonitor.parseBatteryIntent(acIntent)
        assertNotNull(acSnap)
        assertEquals(73, acSnap!!.batteryLevel)
        assertTrue(acSnap.isCharging)
        assertEquals(ChildBatteryMonitor.STATE_CHARGING, acSnap.chargingState)
        assertEquals(ChildBatteryMonitor.PLUG_AC, acSnap.plugType)

        val usbDischargingIntent = Intent(Intent.ACTION_BATTERY_CHANGED).apply {
            putExtra(BatteryManager.EXTRA_LEVEL, 3)
            putExtra(BatteryManager.EXTRA_SCALE, 4)
            putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_DISCHARGING)
            putExtra(BatteryManager.EXTRA_PLUGGED, 0)
        }
        val dischargingSnap = ChildBatteryMonitor.parseBatteryIntent(usbDischargingIntent)
        assertNotNull(dischargingSnap)
        assertEquals(75, dischargingSnap!!.batteryLevel)
        assertFalse(dischargingSnap.isCharging)
        assertEquals(ChildBatteryMonitor.STATE_DISCHARGING, dischargingSnap.chargingState)
        assertEquals(ChildBatteryMonitor.PLUG_NONE, dischargingSnap.plugType)

        val fullPluggedIntent = Intent(Intent.ACTION_BATTERY_CHANGED).apply {
            putExtra(BatteryManager.EXTRA_LEVEL, 100)
            putExtra(BatteryManager.EXTRA_SCALE, 100)
            putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_FULL)
            putExtra(BatteryManager.EXTRA_PLUGGED, BatteryManager.BATTERY_PLUGGED_WIRELESS)
        }
        val fullSnap = ChildBatteryMonitor.parseBatteryIntent(fullPluggedIntent)
        assertNotNull(fullSnap)
        assertEquals(100, fullSnap!!.batteryLevel)
        assertTrue(fullSnap.isCharging)
        assertEquals(ChildBatteryMonitor.STATE_FULL, fullSnap.chargingState)
        assertEquals(ChildBatteryMonitor.PLUG_WIRELESS, fullSnap.plugType)

        // Verify strict deduplication on noisy broadcasts (e.g. voltage/temperature ticks with same level+state)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val monitor = ChildBatteryMonitor(context)
        val emitted = mutableListOf<BatterySnapshot>()
        monitor.start { emitted.add(it) }
        try {
            assertTrue(monitor.emitIfChanged(acSnap))
            assertFalse(monitor.emitIfChanged(acSnap.copy())) // Duplicate must be ignored
            assertTrue(monitor.emitIfChanged(acSnap.copy(batteryLevel = 74))) // Level changed
            assertFalse(monitor.emitIfChanged(acSnap.copy(batteryLevel = 74))) // Duplicate ignored
            assertTrue(monitor.emitIfChanged(acSnap.copy(batteryLevel = 74, isCharging = false, chargingState = ChildBatteryMonitor.STATE_DISCHARGING, plugType = ChildBatteryMonitor.PLUG_NONE))) // Charging state changed

            assertEquals(3, emitted.size)
            assertEquals(73, emitted[0].batteryLevel)
            assertEquals(74, emitted[1].batteryLevel)
            assertFalse(emitted[2].isCharging)
        } finally {
            monitor.stop()
        }
    }

    @Test
    fun protocolRoundTripHeartbeatAndDeviceStatus() {
        val ping = P2pHeartbeatPing(
            requestId = "hb_001",
            parentId = "parent_alpha",
            childId = "child_beta",
            authProof = "deadbeef",
            timestampMs = 1700000123456L
        )
        val pingJson = JSONObject(P2pFileProtocol.buildHeartbeatPing(ping))
        assertEquals(P2pFileProtocol.TYPE_HEARTBEAT_PING, pingJson.getString("type"))
        assertEquals(ping, P2pFileProtocol.parseHeartbeatPing(pingJson))

        val pong = P2pHeartbeatPong(
            requestId = "hb_001",
            childId = "child_beta",
            echoTimestampMs = 1700000123456L,
            childTimeMs = 1700000123500L,
            authProof = "cafebabe"
        )
        val pongJson = JSONObject(P2pFileProtocol.buildHeartbeatPong(pong))
        assertEquals(P2pFileProtocol.TYPE_HEARTBEAT_PONG, pongJson.getString("type"))
        assertEquals(pong, P2pFileProtocol.parseHeartbeatPong(pongJson))

        val status = P2pDeviceStatus(
            requestId = "bat_002",
            childId = "child_beta",
            batteryLevel = 62,
            isCharging = true,
            chargingState = ChildBatteryMonitor.STATE_CHARGING,
            plugType = ChildBatteryMonitor.PLUG_USB,
            timestampMs = 1700000124000L,
            authProof = "01234567"
        )
        val statusJson = JSONObject(P2pFileProtocol.buildDeviceStatusUpdate(status))
        assertEquals(P2pFileProtocol.TYPE_DEVICE_STATUS_UPDATE, statusJson.getString("type"))
        assertEquals(status, P2pFileProtocol.parseDeviceStatusUpdate(statusJson))
    }

    @Test
    fun authenticatorVerifiesParentAndChildProofsAndRejectsTampering() {
        val childId = "child_99"
        val parentId = "parent_77"
        val sessionId = "sess_abc123"
        val requestId = "hb_req_1"
        val ts = 1700000500000L

        val pingAction = "${P2pFileProtocol.TYPE_HEARTBEAT_PING}:$ts"
        val pingProof = P2pSyncAuthenticator.computeAuthProof(childId, parentId, sessionId, requestId, pingAction)

        assertTrue(
            P2pSyncAuthenticator.verifyRequestAuthorization(
                authorizedParentIds = setOf(parentId),
                sessionParentId = parentId,
                requestParentId = parentId,
                expectedChildId = childId,
                requestChildId = childId,
                sessionId = sessionId,
                requestId = requestId,
                action = pingAction,
                providedProof = pingProof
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
                requestId = requestId,
                action = pingAction,
                providedProof = pingProof
            )
        )

        // Child -> Parent DEVICE_STATUS_UPDATE proof binds exact battery values
        val statusAction = "${P2pFileProtocol.TYPE_DEVICE_STATUS_UPDATE}:45:true:CHARGING:AC"
        val statusProof = P2pSyncAuthenticator.computeAuthProof(childId, parentId, sessionId, "init_1", statusAction)

        assertTrue(
            P2pSyncAuthenticator.verifyChildResponseProof(
                expectedChildId = childId,
                responseChildId = childId,
                parentId = parentId,
                sessionId = sessionId,
                requestId = "init_1",
                action = statusAction,
                providedProof = statusProof
            )
        )
        // Tampered battery level (45 -> 99) rejected
        assertFalse(
            P2pSyncAuthenticator.verifyChildResponseProof(
                expectedChildId = childId,
                responseChildId = childId,
                parentId = parentId,
                sessionId = sessionId,
                requestId = "init_1",
                action = "${P2pFileProtocol.TYPE_DEVICE_STATUS_UPDATE}:99:true:CHARGING:AC",
                providedProof = statusProof
            )
        )
    }

    @Test
    fun heartbeatPresenceTrackerHandlesConnectOnlineTimeoutAndReconnect() {
        var fakeNow = 1_000_000L
        val tracker = HeartbeatPresenceTracker(
            heartbeatTimeoutMs = 25_000L,
            clock = { fakeNow }
        )

        // Initially offline with zero lastSeen
        assertFalse(tracker.isAuthenticatedOnline)
        assertEquals(0L, tracker.lastSeenAtMs)

        // DataChannel opens -> still NOT online until verified heartbeat arrives
        tracker.onChannelOpened()
        assertTrue(tracker.isChannelOpen)
        assertFalse(tracker.isAuthenticatedOnline)

        // Verified heartbeat pong arrives after 120ms RTT
        fakeNow += 120L
        val seen1 = tracker.onVerifiedHeartbeatPong(echoTimestampMs = 1_000_000L)
        assertTrue(tracker.isAuthenticatedOnline)
        assertEquals(1_000_120L, seen1)
        assertEquals(120L, tracker.lastLatencyMs)

        // 20s later (< 25s timeout) -> still online
        fakeNow += 20_000L
        assertFalse(tracker.checkHeartbeatTimeout())
        assertTrue(tracker.isAuthenticatedOnline)

        // Another 6s later (26s > 25s timeout) -> timed out, immediately Offline, lastSeen preserved
        fakeNow += 6_000L
        assertTrue(tracker.checkHeartbeatTimeout())
        assertFalse(tracker.isAuthenticatedOnline)
        assertEquals(1_000_120L, tracker.lastSeenAtMs)

        // Disconnect clears channel state
        tracker.onDisconnected()
        assertFalse(tracker.isChannelOpen)
        assertFalse(tracker.isAuthenticatedOnline)

        // Reconnect + initial authenticated device status restores Online and updates lastSeen
        fakeNow += 5_000L
        tracker.onChannelOpened()
        assertFalse(tracker.isAuthenticatedOnline)
        val seen2 = tracker.onVerifiedDeviceStatus()
        assertTrue(tracker.isAuthenticatedOnline)
        assertEquals(fakeNow, seen2)
        assertTrue(seen2 > seen1)
    }

    @Test
    fun roomPersistsBatteryAndLastSeenAcrossAppRestart() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "test_device_status_restart_${System.nanoTime()}.db"
        val dbFile = context.getDatabasePath(dbName)
        try {
            val db1 = Room.databaseBuilder(context, SyncLocalDatabase::class.java, dbName)
                .addMigrations(SyncLocalDatabase.MIGRATION_1_2)
                .allowMainThreadQueries()
                .build()
            val repo1 = LocalSyncRepository(db1, LocalCryptoHelper(context))

            repo1.saveParentDeviceStatus(
                childId = "child_restart_1",
                batteryLevel = 38,
                isCharging = true,
                chargingState = ChildBatteryMonitor.STATE_CHARGING,
                plugType = ChildBatteryMonitor.PLUG_AC,
                seenAt = 1700001000000L
            )
            repo1.updateParentLastSeen("child_restart_1", 1700001055000L)
            db1.close()

            // Simulate app restart by opening a fresh Room instance against the same DB file
            val db2 = Room.databaseBuilder(context, SyncLocalDatabase::class.java, dbName)
                .addMigrations(SyncLocalDatabase.MIGRATION_1_2)
                .allowMainThreadQueries()
                .build()
            val repo2 = LocalSyncRepository(db2, LocalCryptoHelper(context))

            val restored = repo2.getParentDeviceStatus("child_restart_1")
            assertNotNull(restored)
            assertEquals(38, restored!!.batteryLevel)
            assertTrue(restored.isCharging)
            assertEquals(ChildBatteryMonitor.STATE_CHARGING, restored.chargingState)
            assertEquals(ChildBatteryMonitor.PLUG_AC, restored.plugType)
            assertEquals(1700001055000L, restored.lastSeenAt)

            // Deleting child clears local status cleanly
            repo2.deleteParentDeviceStatus("child_restart_1")
            assertNull(repo2.getParentDeviceStatus("child_restart_1"))
            db2.close()
        } finally {
            dbFile.delete()
            File("${dbFile.path}-wal").delete()
            File("${dbFile.path}-shm").delete()
        }
    }

    @Test
    fun parentP2pSessionHubReusesSingleConnectionPerChild() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val inMemoryDb = Room.inMemoryDatabaseBuilder(context, SyncLocalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val localRepo = LocalSyncRepository(inMemoryDb, LocalCryptoHelper(context))
        val stubRepo = Proxy.newProxyInstance(
            ParentalSafetyRepository::class.java.classLoader,
            arrayOf(ParentalSafetyRepository::class.java)
        ) { _, method, _ ->
            when (method.returnType) {
                kotlinx.coroutines.flow.Flow::class.java -> emptyFlow<Any>()
                Boolean::class.javaPrimitiveType -> false
                String::class.java -> ""
                else -> Unit
            }
        } as ParentalSafetyRepository
        val hub = ParentP2pSessionHub(context, stubRepo, localRepo)
        try {
            val dashboardClient = hub.getOrCreateClient("child_shared_1", "parent_1")
            val fileExplorerClient = hub.getOrCreateClient("child_shared_1", "parent_1")
            val appBlockerClient = hub.getOrCreateClient("child_shared_1", "parent_1")
            val smsSyncClient = hub.getOrCreateClient("child_shared_1", "parent_1")

            assertSame(dashboardClient, fileExplorerClient)
            assertSame(dashboardClient, appBlockerClient)
            assertSame(dashboardClient, smsSyncClient)

            val otherChildClient = hub.getOrCreateClient("child_shared_2", "parent_1")
            assertNotSame(dashboardClient, otherChildClient)

            hub.disconnectChild("child_shared_1")
            assertNull(hub.getExistingClient("child_shared_1"))
            assertNotNull(hub.getExistingClient("child_shared_2"))
        } finally {
            hub.disconnectAll()
            inMemoryDb.close()
        }
    }

    @Test
    fun uiFormattingHelpersShowTruthfulLabels() {
        assertEquals("Not connected yet", formatLastSeen(0L, 1_000_000L))
        assertEquals("Last seen just now", formatLastSeen(980_000L, 1_000_000L))
        assertEquals("Last seen 5m ago", formatLastSeen(700_000L, 1_000_000L))
        assertEquals("Charging (AC)", formatChargingStateLabel(true, "CHARGING", "AC"))
        assertEquals("Charging (USB)", formatChargingStateLabel(true, "CHARGING", "USB"))
        assertEquals("Full (Wireless)", formatChargingStateLabel(true, "FULL", "WIRELESS"))
        assertEquals("Not Charging", formatChargingStateLabel(false, "DISCHARGING", "NONE"))
    }

    @Test
    fun firestoreRepositoryContainsZeroBatteryOnlineOrLastSeenWrites() {
        // Locate ParentalSafetyRepositoryImpl.kt relative to module or project root
        val candidates = listOf(
            File("src/main/java/com/example/data/repository/ParentalSafetyRepositoryImpl.kt"),
            File("app/src/main/java/com/example/data/repository/ParentalSafetyRepositoryImpl.kt")
        )
        val repoFile = candidates.firstOrNull { it.exists() }
        assertNotNull("Expected ParentalSafetyRepositoryImpl.kt to exist", repoFile)
        val source = repoFile!!.readText()

        // Ensure zero Firestore key-value map writes for batteryLevel, isCharging, isOnline, lastSyncTime
        assertFalse(
            "Firestore write must not include batteryLevel",
            source.contains("\"batteryLevel\" to")
        )
        assertFalse(
            "Firestore write must not include isCharging",
            source.contains("\"isCharging\" to")
        )
        assertFalse(
            "Firestore write must not include isOnline",
            source.contains("\"isOnline\" to")
        )
        assertFalse(
            "Firestore write must not include lastSyncTime",
            source.contains("\"lastSyncTime\" to")
        )
    }
}
