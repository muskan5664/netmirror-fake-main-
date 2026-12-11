package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.NotificationLog
import com.example.p2p.P2pFileProtocol
import com.example.p2p.P2pNotificationRecord
import com.example.p2p.P2pNotificationSyncBatch
import com.example.p2p.P2pSyncAck
import com.example.sync.local.LocalCryptoHelper
import com.example.sync.local.LocalSyncRepository
import com.example.sync.local.SyncLocalDatabase
import com.example.ui.parent.formatNotificationAppName
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class P2pNotificationSyncTest {

    @Test
    fun protocolRoundTripNotificationRequestBatchAndAck() {
        val reqJson = JSONObject(
            P2pFileProtocol.buildNotificationSyncRequest(
                requestId = "notif_req_1",
                parentId = "parent_1",
                childId = "child_1",
                authProof = "proof_abc",
                batchSize = 25
            )
        )
        assertEquals(P2pFileProtocol.TYPE_NOTIF_SYNC_REQUEST, reqJson.getString("type"))
        assertEquals("notif_req_1", reqJson.getString("requestId"))
        assertEquals(25, reqJson.getInt("batchSize"))

        val batch = P2pNotificationSyncBatch(
            requestId = "live_notif_01",
            batchId = "batch_n_01",
            records = listOf(
                P2pNotificationRecord(
                    recordId = "com.whatsapp_1700000100000_1",
                    packageName = "com.whatsapp",
                    title = "Mom",
                    text = "Reached school safely?",
                    timestamp = 1700000100000L
                ),
                P2pNotificationRecord(
                    recordId = "com.instagram.android_1700000200000_2",
                    packageName = "com.instagram.android",
                    title = "Instagram",
                    text = "New message request",
                    timestamp = 1700000200000L
                )
            ),
            hasMore = true,
            pendingRemaining = 4,
            listenerEnabled = true
        )
        val batchJson = JSONObject(P2pFileProtocol.buildNotificationSyncBatch(batch))
        assertEquals(P2pFileProtocol.TYPE_NOTIF_SYNC_BATCH, batchJson.getString("type"))

        val parsed = P2pFileProtocol.parseNotificationSyncBatch(batchJson)
        assertNotNull(parsed)
        assertEquals(batch, parsed)

        val ack = P2pSyncAck(
            requestId = "live_notif_01",
            batchId = "batch_n_01",
            category = P2pFileProtocol.SYNC_CATEGORY_NOTIFICATIONS,
            ackedRecordIds = listOf("com.whatsapp_1700000100000_1", "com.instagram.android_1700000200000_2"),
            parentId = "parent_1",
            childId = "child_1",
            authProof = "proof_ack"
        )
        val ackJson = JSONObject(P2pFileProtocol.buildSyncAck(ack))
        assertEquals(P2pFileProtocol.TYPE_SYNC_ACK, ackJson.getString("type"))
        assertEquals(P2pFileProtocol.SYNC_CATEGORY_NOTIFICATIONS, ackJson.getString("category"))
        val parsedAck = P2pFileProtocol.parseSyncAck(ackJson)
        assertEquals(ack, parsedAck)
    }

    @Test
    fun childNotificationQueueSupportsBoundedBatchesAckAndDisconnectRecovery() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, SyncLocalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val crypto = LocalCryptoHelper(context)
        val repo = LocalSyncRepository(db, crypto)

        try {
            val n1 = NotificationLog(
                id = "n_1",
                packageName = "com.whatsapp",
                title = "Alice",
                text = "See you at 5pm",
                timestamp = 1700000001000L
            )
            val n2 = NotificationLog(
                id = "n_2",
                packageName = "com.google.android.gm",
                title = "School Notice",
                text = "Exam schedule posted",
                timestamp = 1700000002000L
            )
            val n3 = NotificationLog(
                id = "n_3",
                packageName = "com.instagram.android",
                title = "Bob",
                text = "Check this photo",
                timestamp = 1700000003000L
            )

            // Enqueue with duplicate n1 -> should deduplicate cleanly
            val inserted = repo.enqueueChildNotifications(listOf(n1, n2, n3, n1))
            assertEquals(3, inserted)
            assertEquals(3, repo.countPendingNotifications())

            // Verify raw encrypted storage at rest in SQLite
            val rawRows = db.childSyncQueueDao().getPendingNotificationBatch(limit = 10)
            assertEquals(3, rawRows.size)
            assertNotEquals("See you at 5pm", rawRows.first().textEnc)

            // Checkout bounded batch of 2
            val (checkedOut1, remaining1) = repo.checkoutNextNotificationBatch("batch_1", batchSize = 2)
            assertEquals(2, checkedOut1.size)
            assertEquals(1, remaining1)
            assertEquals(1, db.childSyncQueueDao().countReadyPendingNotifications())

            // Simulate disconnect before ACK -> recover in-flight back to PENDING
            repo.recoverInFlightQueuesAfterDisconnect()
            assertEquals(3, db.childSyncQueueDao().countReadyPendingNotifications())

            // Checkout again and ACK (newest first: n_3, n_2)
            val (checkedOut2, remaining2) = repo.checkoutNextNotificationBatch("batch_2", batchSize = 2)
            assertEquals(2, checkedOut2.size)
            assertEquals(listOf("n_3", "n_2"), checkedOut2.map { it.id })
            assertEquals(1, remaining2)
            repo.acknowledgeNotificationRecords(checkedOut2.map { it.id })
            assertEquals(1, repo.countPendingNotifications())

            // Final batch (oldest remaining: n_1)
            val (checkedOut3, remaining3) = repo.checkoutNextNotificationBatch("batch_3", batchSize = 10)
            assertEquals(1, checkedOut3.size)
            assertEquals(0, remaining3)
            assertEquals("n_1", checkedOut3.first().id)
            repo.acknowledgeNotificationRecords(checkedOut3.map { it.id })
            assertEquals(0, repo.countPendingNotifications())
        } finally {
            db.close()
        }
    }

    @Test
    fun parentNotificationHistoryDeduplicatesPersistsAcrossRestartAndDeletesCleanly() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "test_parent_notif_restart_${System.currentTimeMillis()}.db"
        val crypto = LocalCryptoHelper(context)

        val db1 = Room.databaseBuilder(context, SyncLocalDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        val repo1 = LocalSyncRepository(db1, crypto)

        try {
            val childId = "child_notif_persist"
            val older = NotificationLog(
                id = "rec_old",
                packageName = "com.whatsapp",
                title = "Friend",
                text = "First message",
                timestamp = 1700000010000L
            )
            val newer = NotificationLog(
                id = "rec_new",
                packageName = "com.snapchat.android",
                title = "Snapchat",
                text = "New snap received",
                timestamp = 1700000050000L
            )
            repo1.saveParentNotificationBatch(childId, listOf(older, newer))
            // Duplicate delivery after reconnect must not create duplicate rows
            repo1.saveParentNotificationBatch(childId, listOf(older))

            assertEquals(2, repo1.observeParentNotificationCount(childId).first())
            val ordered = repo1.observeParentNotifications(childId).first()
            assertEquals(2, ordered.size)
            assertEquals("rec_new", ordered[0].id)
            assertEquals("New snap received", ordered[0].text)
            assertEquals("rec_old", ordered[1].id)
        } finally {
            db1.close()
        }

        // Reopen database to simulate app restart
        val db2 = Room.databaseBuilder(context, SyncLocalDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        val repo2 = LocalSyncRepository(db2, crypto)
        try {
            val childId = "child_notif_persist"
            val persisted = repo2.observeParentNotifications(childId).first()
            assertEquals(2, persisted.size)
            assertEquals("rec_new", persisted[0].id)
            assertEquals("Snapchat", persisted[0].title)

            repo2.deleteParentNotifications(childId)
            assertEquals(0, repo2.observeParentNotificationCount(childId).first())
        } finally {
            db2.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun appNameFormatterProducesReadableLabels() {
        assertEquals("WhatsApp", formatNotificationAppName("com.whatsapp"))
        assertEquals("Instagram", formatNotificationAppName("com.instagram.android"))
        assertEquals("Gmail", formatNotificationAppName("com.google.android.gm"))
        assertEquals("Telegram", formatNotificationAppName("org.telegram.messenger"))
        assertEquals("Notes", formatNotificationAppName("com.vendor.notes"))
    }

    @Test
    fun noFirestoreNotificationCollectionReadsOrWritesRemainInSource() {
        val repoFile = File("src/main/java/com/example/data/repository/ParentalSafetyRepositoryImpl.kt")
            .takeIf { it.exists() }
            ?: File("app/src/main/java/com/example/data/repository/ParentalSafetyRepositoryImpl.kt")
        val listenerFile = File("src/main/java/com/example/service/PersistenceNotificationListenerService.kt")
            .takeIf { it.exists() }
            ?: File("app/src/main/java/com/example/service/PersistenceNotificationListenerService.kt")

        assertTrue("Repository source must exist", repoFile.exists())
        assertTrue("NotificationListener source must exist", listenerFile.exists())

        val repoContent = repoFile.readText()
        val listenerContent = listenerFile.readText()

        assertFalse(
            "ParentalSafetyRepositoryImpl must NOT read/write Firestore notificationLogs",
            repoContent.contains("\"notificationLogs\"")
        )
        assertFalse(
            "PersistenceNotificationListenerService must NOT write notifications to Firestore",
            listenerContent.contains("FirebaseFirestore") || listenerContent.contains("\"notificationLogs\"")
        )
    }

    @Test
    fun appUsageCachePersistsAcrossAppRestartInRoomV4() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "test_app_usage_cache_${System.currentTimeMillis()}.db"
        val crypto = LocalCryptoHelper(context)
        val childId = "child_usage_persist"
        val samplePayloadJson = """{"type":"APPS_USAGE_RES","requestId":"r1","usagePermissionGranted":true,"totalScreenTimeMs":3600000,"apps":[]}"""

        val db1 = Room.databaseBuilder(context, SyncLocalDatabase::class.java, dbName)
            .addMigrations(
                SyncLocalDatabase.MIGRATION_1_2,
                SyncLocalDatabase.MIGRATION_2_3,
                SyncLocalDatabase.MIGRATION_3_4
            )
            .allowMainThreadQueries()
            .build()
        val repo1 = LocalSyncRepository(db1, crypto)
        try {
            repo1.saveParentAppUsageCache(childId, samplePayloadJson)
            val saved = repo1.getParentAppUsageCache(childId)
            assertNotNull(saved)
            assertEquals(samplePayloadJson, saved!!.first)
        } finally {
            db1.close()
        }

        // Reopen DB to verify persistence across app restart
        val db2 = Room.databaseBuilder(context, SyncLocalDatabase::class.java, dbName)
            .addMigrations(
                SyncLocalDatabase.MIGRATION_1_2,
                SyncLocalDatabase.MIGRATION_2_3,
                SyncLocalDatabase.MIGRATION_3_4
            )
            .allowMainThreadQueries()
            .build()
        val repo2 = LocalSyncRepository(db2, crypto)
        try {
            val reloaded = repo2.getParentAppUsageCache(childId)
            assertNotNull(reloaded)
            assertEquals(samplePayloadJson, reloaded!!.first)
            repo2.deleteParentAppUsageCache(childId)
            assertEquals(null, repo2.getParentAppUsageCache(childId))
        } finally {
            db2.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun multiBatchCheckoutReportsExactRemainingWithoutDoubleSubtraction() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, SyncLocalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repo = LocalSyncRepository(db, LocalCryptoHelper(context))
        try {
            // Queue 40 notifications (more than 1 batch of 25, less than 2 full batches of 50)
            val records = (1..40).map { i ->
                NotificationLog(
                    id = "notif_batch_$i",
                    packageName = "com.whatsapp",
                    title = "User $i",
                    text = "Message $i",
                    timestamp = 1700000000000L + i * 1000L
                )
            }
            assertEquals(40, repo.enqueueChildNotifications(records))

            // Batch 1 (25 items) MUST report 15 remaining (so hasMore = true!)
            val (batch1, remaining1) = repo.checkoutNextNotificationBatch("b1", batchSize = 25)
            assertEquals(25, batch1.size)
            assertEquals(15, remaining1)
            repo.acknowledgeNotificationRecords(batch1.map { it.id })

            // Batch 2 (remaining 15 items) MUST report 0 remaining (hasMore = false)
            val (batch2, remaining2) = repo.checkoutNextNotificationBatch("b2", batchSize = 25)
            assertEquals(15, batch2.size)
            assertEquals(0, remaining2)
            repo.acknowledgeNotificationRecords(batch2.map { it.id })

            // Next sync MUST return 0 items (nothing re-syncs!)
            val (batch3, remaining3) = repo.checkoutNextNotificationBatch("b3", batchSize = 25)
            assertEquals(0, batch3.size)
            assertEquals(0, remaining3)
            assertEquals(0, repo.countPendingNotifications())
        } finally {
            db.close()
        }
    }
}

