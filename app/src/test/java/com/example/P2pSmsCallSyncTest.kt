package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.p2p.P2pCallSyncBatch
import com.example.p2p.P2pCallSyncRecord
import com.example.p2p.P2pFileProtocol
import com.example.p2p.P2pSmsSyncBatch
import com.example.p2p.P2pSmsSyncRecord
import com.example.p2p.P2pSyncAck
import com.example.p2p.P2pSyncAuthenticator
import com.example.p2p.P2pSyncError
import com.example.p2p.P2pSyncStatus
import com.example.sync.BackgroundSyncPreferences
import com.example.sync.ChildSyncContentScanner
import com.example.sync.local.DecryptedCallRecord
import com.example.sync.local.DecryptedSmsRecord
import com.example.sync.local.LocalCryptoHelper
import com.example.sync.local.LocalSyncRepository
import com.example.sync.local.SyncLocalDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class P2pSmsCallSyncTest {

    private lateinit var context: Context
    private lateinit var db: SyncLocalDatabase
    private lateinit var crypto: LocalCryptoHelper
    private lateinit var localRepo: LocalSyncRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, SyncLocalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        crypto = LocalCryptoHelper(context)
        localRepo = LocalSyncRepository(db, crypto)
        BackgroundSyncPreferences.setBackgroundSyncEnabled(context, false)
        BackgroundSyncPreferences.saveAuthorizedParentIds(context, emptyList())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun localRoomStorage_encryptsSensitiveFieldsAtRest_andDecryptsAccurately() = runBlocking {
        val secretNumber = "+15559876543"
        val secretBody = "OTP verification code is 994411 - do not share"
        val secretContact = "Mom Home"

        val insertedSms = localRepo.enqueueChildSms(
            listOf(
                DecryptedSmsRecord(
                    recordId = "sms_101",
                    providerId = 101L,
                    address = secretNumber,
                    body = secretBody,
                    timestamp = 1_700_000_100_000L,
                    smsType = "INCOMING"
                )
            )
        )
        assertEquals(1, insertedSms)

        // Verify raw Child Room row is encrypted (does not contain plaintext)
        val rawChildSms = db.childSyncQueueDao().getPendingSmsBatch(0L, 10)
        assertEquals(1, rawChildSms.size)
        assertFalse(rawChildSms[0].addressEnc.contains(secretNumber))
        assertFalse(rawChildSms[0].bodyEnc.contains("994411"))
        assertTrue(rawChildSms[0].bodyEnc.startsWith("v2:") || rawChildSms[0].bodyEnc.startsWith("v1:"))

        // Save to Parent Room DB and verify raw Parent row is also encrypted
        localRepo.saveParentSmsBatch(
            childId = "child_alpha",
            records = listOf(
                DecryptedSmsRecord(
                    recordId = "sms_101",
                    providerId = 101L,
                    address = secretNumber,
                    body = secretBody,
                    timestamp = 1_700_000_100_000L,
                    smsType = "INCOMING"
                )
            )
        )
        localRepo.saveParentCallBatch(
            childId = "child_alpha",
            records = listOf(
                DecryptedCallRecord(
                    recordId = "call_501",
                    providerId = 501L,
                    number = secretNumber,
                    contactName = secretContact,
                    callType = "MISSED",
                    durationSec = 0L,
                    timestamp = 1_700_000_200_000L
                )
            )
        )

        val rawParentSms = db.parentHistoryDao().getSmsPage("child_alpha", 10, 0)
        assertEquals(1, rawParentSms.size)
        assertFalse(rawParentSms[0].bodyEnc.contains("994411"))
        assertFalse(rawParentSms[0].addressEnc.contains(secretNumber))

        val rawParentCalls = db.parentHistoryDao().getCallsPage("child_alpha", 10, 0)
        assertEquals(1, rawParentCalls.size)
        assertFalse(rawParentCalls[0].numberEnc.contains(secretNumber))
        assertFalse(rawParentCalls[0].contactNameEnc.contains(secretContact))

        // Decrypted flows return exact original values
        val observedSms = localRepo.observeParentSms("child_alpha").first()
        assertEquals(1, observedSms.size)
        assertEquals(secretNumber, observedSms[0].sender)
        assertEquals(secretBody, observedSms[0].body)
        assertEquals("INCOMING", observedSms[0].type)

        val observedCalls = localRepo.observeParentCalls("child_alpha").first()
        assertEquals(1, observedCalls.size)
        assertEquals(secretNumber, observedCalls[0].number)
        assertEquals(secretContact, observedCalls[0].name)
        assertEquals("MISSED", observedCalls[0].type)
    }

    @Test
    fun largeBatches_paginateCleanly_andPreserveAllCallAndSmsTypes() = runBlocking {
        val smsTypes = listOf("INCOMING", "SENT", "OUTBOX", "INCOMING")
        val smsRecords = (1..80).map { i ->
            DecryptedSmsRecord(
                recordId = "sms_$i",
                providerId = i.toLong(),
                address = "+1555000${String.format("%04d", i)}",
                body = "Message body #$i for P2P batch verification",
                timestamp = 1_700_000_000_000L + i * 1000L,
                smsType = smsTypes[i % smsTypes.size]
            )
        }
        val callTypes = listOf("INCOMING", "OUTGOING", "MISSED", "REJECTED", "BLOCKED")
        val callRecords = (1..65).map { i ->
            DecryptedCallRecord(
                recordId = "call_$i",
                providerId = i.toLong(),
                number = "+1555111${String.format("%04d", i)}",
                contactName = "Contact $i",
                callType = callTypes[i % callTypes.size],
                durationSec = if (callTypes[i % callTypes.size] == "MISSED") 0L else (i * 15L),
                timestamp = 1_700_000_000_000L + i * 2000L
            )
        }

        assertEquals(80, localRepo.enqueueChildSms(smsRecords))
        assertEquals(65, localRepo.enqueueChildCalls(callRecords))

        // Drain SMS in bounded batches of 25 -> 25 + 25 + 25 + 5 = 80
        var totalSmsSynced = 0
        var smsBatches = 0
        while (true) {
            val (batch, remaining) = localRepo.checkoutNextSmsBatch("sms_batch_$smsBatches", batchSize = 25)
            if (batch.isEmpty()) break
            smsBatches++
            localRepo.saveParentSmsBatch("child_batch", batch)
            localRepo.acknowledgeSmsRecords(batch.map { it.recordId })
            totalSmsSynced += batch.size
            if (remaining == 0) break
        }
        assertEquals(4, smsBatches)
        assertEquals(80, totalSmsSynced)
        assertEquals(0, localRepo.getChildPendingCounts().first)

        // Drain Calls in bounded batches of 25 -> 25 + 25 + 15 = 65
        var totalCallsSynced = 0
        var callBatches = 0
        while (true) {
            val (batch, remaining) = localRepo.checkoutNextCallBatch("call_batch_$callBatches", batchSize = 25)
            if (batch.isEmpty()) break
            callBatches++
            localRepo.saveParentCallBatch("child_batch", batch)
            localRepo.acknowledgeCallRecords(batch.map { it.recordId })
            totalCallsSynced += batch.size
            if (remaining == 0) break
        }
        assertEquals(3, callBatches)
        assertEquals(65, totalCallsSynced)
        assertEquals(0, localRepo.getChildPendingCounts().second)

        // Parent pagination returns ordered non-overlapping slices
        val page1 = localRepo.getParentSmsPage("child_batch", limit = 30, offset = 0)
        val page2 = localRepo.getParentSmsPage("child_batch", limit = 30, offset = 30)
        val page3 = localRepo.getParentSmsPage("child_batch", limit = 30, offset = 60)
        assertEquals(30, page1.size)
        assertEquals(30, page2.size)
        assertEquals(20, page3.size)
        assertTrue(page1.first().timestamp > page2.first().timestamp)
        assertTrue(page2.first().timestamp > page3.first().timestamp)

        val callPage1 = localRepo.getParentCallsPage("child_batch", limit = 30, offset = 0)
        assertEquals(30, callPage1.size)
        assertTrue(callPage1.any { it.type == "MISSED" })
        assertTrue(callPage1.any { it.type == "INCOMING" })
        assertTrue(callPage1.any { it.type == "OUTGOING" })
    }

    @Test
    fun disconnectBeforeAck_neverMarksSynced_andRecoversWithoutDuplicates() = runBlocking {
        val records = (1..10).map { i ->
            DecryptedSmsRecord(
                recordId = "sms_rec_$i",
                providerId = i.toLong(),
                address = "+1555222000$i",
                body = "Unacked message $i",
                timestamp = 1_700_000_000_000L + i * 500L,
                smsType = "INCOMING"
            )
        }
        localRepo.enqueueChildSms(records)

        // Checkout 5 records -> IN_FLIGHT (simulate P2P disconnect before SYNC_ACK arrives)
        val (inFlightBatch, pendingAfterCheckout) = localRepo.checkoutNextSmsBatch("batch_drop_1", batchSize = 5)
        assertEquals(5, inFlightBatch.size)
        assertEquals(5, pendingAfterCheckout)

        // Suppose Parent actually persisted them right before the channel dropped (so SYNC_ACK was lost)
        localRepo.saveParentSmsBatch("child_recover", inFlightBatch)

        // Child reconnects / restarts -> recovers all unacknowledged IN_FLIGHT records back to PENDING
        val (smsRecovered, _) = localRepo.recoverInFlightQueuesAfterDisconnect()
        assertEquals(5, smsRecovered)
        assertEquals(10, localRepo.getChildPendingCounts().first)

        // Re-sync all 10 records and ACK them
        val (retryBatch, remaining) = localRepo.checkoutNextSmsBatch("batch_retry_2", batchSize = 25)
        assertEquals(10, retryBatch.size)
        assertEquals(0, remaining)
        localRepo.saveParentSmsBatch("child_recover", retryBatch)
        localRepo.acknowledgeSmsRecords(retryBatch.map { it.recordId })

        // Verify Parent DB has ZERO duplicates (still exactly 10 unique records)
        val parentStored = localRepo.observeParentSms("child_recover").first()
        assertEquals(10, parentStored.size)

        // Verify Child does NOT re-queue already-synced records on subsequent scan
        val reInserted = localRepo.enqueueChildSms(records)
        assertEquals(0, reInserted)
        assertEquals(0, localRepo.getChildPendingCounts().first)
        assertEquals(10L, localRepo.getMaxSmsProviderId())
    }

    @Test
    fun p2pSyncAuthenticator_enforcesStrictPairingAndHmacProof() {
        val authorizedParents = setOf("parent_verified_1", "parent_verified_2")
        val childId = "child_xyz"
        val sessionId = "sess_98765"
        val requestId = "req_111"
        val action = P2pFileProtocol.TYPE_SMS_SYNC_REQUEST

        val validProof = P2pSyncAuthenticator.computeAuthProof(
            childId = childId,
            parentId = "parent_verified_1",
            sessionId = sessionId,
            requestId = requestId,
            action = action
        )
        assertTrue(validProof.length == 64)

        // Valid paired parent passes
        assertTrue(
            P2pSyncAuthenticator.verifyRequestAuthorization(
                authorizedParentIds = authorizedParents,
                sessionParentId = "parent_verified_1",
                requestParentId = "parent_verified_1",
                expectedChildId = childId,
                requestChildId = childId,
                sessionId = sessionId,
                requestId = requestId,
                action = action,
                providedProof = validProof
            )
        )

        // Unpaired attacker rejected even if they compute proof for their own ID
        val attackerProof = P2pSyncAuthenticator.computeAuthProof(
            childId = childId,
            parentId = "parent_attacker",
            sessionId = sessionId,
            requestId = requestId,
            action = action
        )
        assertFalse(
            P2pSyncAuthenticator.verifyRequestAuthorization(
                authorizedParentIds = authorizedParents,
                sessionParentId = "parent_attacker",
                requestParentId = "parent_attacker",
                expectedChildId = childId,
                requestChildId = childId,
                sessionId = sessionId,
                requestId = requestId,
                action = action,
                providedProof = attackerProof
            )
        )

        // Mismatched session parent rejected
        assertFalse(
            P2pSyncAuthenticator.verifyRequestAuthorization(
                authorizedParentIds = authorizedParents,
                sessionParentId = "parent_verified_2",
                requestParentId = "parent_verified_1",
                expectedChildId = childId,
                requestChildId = childId,
                sessionId = sessionId,
                requestId = requestId,
                action = action,
                providedProof = validProof
            )
        )

        // Tampered proof or wrong action rejected
        assertFalse(
            P2pSyncAuthenticator.verifyRequestAuthorization(
                authorizedParentIds = authorizedParents,
                sessionParentId = "parent_verified_1",
                requestParentId = "parent_verified_1",
                expectedChildId = childId,
                requestChildId = childId,
                sessionId = sessionId,
                requestId = requestId,
                action = P2pFileProtocol.TYPE_CALL_LOG_SYNC_REQUEST,
                providedProof = validProof
            )
        )
        assertFalse(
            P2pSyncAuthenticator.verifyRequestAuthorization(
                authorizedParentIds = authorizedParents,
                sessionParentId = "parent_verified_1",
                requestParentId = "parent_verified_1",
                expectedChildId = childId,
                requestChildId = childId,
                sessionId = sessionId,
                requestId = requestId,
                action = action,
                providedProof = validProof.replaceFirstChar { if (it == 'a') 'b' else 'a' }
            )
        )
    }

    @Test
    fun childBackgroundSyncToggleAndMissingPermissions_blockScanningTruthfully() = runBlocking {
        // 1. Toggle OFF blocks scanning immediately
        BackgroundSyncPreferences.setBackgroundSyncEnabled(context, false)
        val disabledResult = ChildSyncContentScanner.scanAllIncremental(context, localRepo)
        assertFalse(disabledResult.syncEnabled)
        assertEquals(0, disabledResult.newlyQueuedSms)
        assertEquals(0, disabledResult.newlyQueuedCalls)

        // 2. Toggle ON without SMS / Call Log runtime permissions gracefully skips without throwing
        BackgroundSyncPreferences.setBackgroundSyncEnabled(context, true)
        val noPermResult = ChildSyncContentScanner.scanAllIncremental(context, localRepo)
        assertTrue(noPermResult.syncEnabled)
        assertFalse(noPermResult.smsPermissionGranted)
        assertFalse(noPermResult.callLogPermissionGranted)
        assertEquals(0, noPermResult.newlyQueuedSms)
        assertEquals(0, noPermResult.newlyQueuedCalls)

        // 3. Verify SMS and Call type mapping helpers cover incoming, outgoing, missed, rejected, blocked
        assertEquals("INCOMING", ChildSyncContentScanner.mapSmsType(android.provider.Telephony.Sms.MESSAGE_TYPE_INBOX))
        assertEquals("SENT", ChildSyncContentScanner.mapSmsType(android.provider.Telephony.Sms.MESSAGE_TYPE_SENT))
        assertEquals("INCOMING", ChildSyncContentScanner.mapCallType(android.provider.CallLog.Calls.INCOMING_TYPE))
        assertEquals("OUTGOING", ChildSyncContentScanner.mapCallType(android.provider.CallLog.Calls.OUTGOING_TYPE))
        assertEquals("MISSED", ChildSyncContentScanner.mapCallType(android.provider.CallLog.Calls.MISSED_TYPE))
        assertEquals("REJECTED", ChildSyncContentScanner.mapCallType(android.provider.CallLog.Calls.REJECTED_TYPE))
        assertEquals("BLOCKED", ChildSyncContentScanner.mapCallType(android.provider.CallLog.Calls.BLOCKED_TYPE))
    }

    @Test
    fun protocolMessages_roundTripAllSevenSyncTypesCleanly() {
        val smsReqJson = JSONObject(
            P2pFileProtocol.buildSmsSyncRequest(
                requestId = "req_sms_1",
                parentId = "parent_1",
                childId = "child_1",
                authProof = "abcdef1234",
                sinceTimestamp = 12345L,
                batchSize = 25
            )
        )
        assertEquals(P2pFileProtocol.TYPE_SMS_SYNC_REQUEST, smsReqJson.getString("type"))
        assertEquals(25, smsReqJson.getInt("batchSize"))

        val callReqJson = JSONObject(
            P2pFileProtocol.buildCallLogSyncRequest(
                requestId = "req_call_1",
                parentId = "parent_1",
                childId = "child_1",
                authProof = "abcdef1234",
                sinceTimestamp = 67890L,
                batchSize = 20
            )
        )
        assertEquals(P2pFileProtocol.TYPE_CALL_LOG_SYNC_REQUEST, callReqJson.getString("type"))
        assertEquals(20, callReqJson.getInt("batchSize"))

        val smsBatch = P2pSmsSyncBatch(
            requestId = "req_sms_1",
            batchId = "batch_s1",
            records = listOf(
                P2pSmsSyncRecord("sms_1", 1L, "+1234567890", "Hello parent", 1_700_000_000_000L, "SENT")
            ),
            hasMore = true,
            pendingRemaining = 14,
            lastScannedAt = 1_700_000_005_000L
        )
        val parsedSmsBatch = P2pFileProtocol.parseSmsSyncBatch(JSONObject(P2pFileProtocol.buildSmsSyncBatch(smsBatch)))
        assertEquals(smsBatch, parsedSmsBatch)

        val callBatch = P2pCallSyncBatch(
            requestId = "req_call_1",
            batchId = "batch_c1",
            records = listOf(
                P2pCallSyncRecord("call_1", 1L, "+1234567890", "Dad", "OUTGOING", 125L, 1_700_000_000_000L)
            ),
            hasMore = false,
            pendingRemaining = 0,
            lastScannedAt = 1_700_000_006_000L
        )
        val parsedCallBatch = P2pFileProtocol.parseCallLogSyncBatch(JSONObject(P2pFileProtocol.buildCallLogSyncBatch(callBatch)))
        assertEquals(callBatch, parsedCallBatch)

        val ack = P2pSyncAck(
            requestId = "req_sms_1",
            batchId = "batch_s1",
            category = "SMS",
            parentId = "parent_1",
            childId = "child_1",
            authProof = "proof_xyz",
            ackedRecordIds = listOf("sms_1", "sms_2"),
            status = "OK"
        )
        val parsedAck = P2pFileProtocol.parseSyncAck(JSONObject(P2pFileProtocol.buildSyncAck(ack)))
        assertEquals(ack, parsedAck)

        val status = P2pSyncStatus(
            requestId = "status_1",
            syncEnabled = true,
            smsPermissionGranted = true,
            callLogPermissionGranted = false,
            pendingSmsCount = 3,
            pendingCallCount = 0,
            lastScanAt = 1_700_000_009_000L,
            state = "ACTIVE",
            message = "Ready"
        )
        val parsedStatus = P2pFileProtocol.parseSyncStatus(JSONObject(P2pFileProtocol.buildSyncStatus(status)))
        assertEquals(status, parsedStatus)

        val err = P2pSyncError(
            requestId = "req_call_1",
            batchId = "batch_c1",
            category = "CALL_LOG",
            code = "PERMISSION_DENIED",
            message = "Call log permission denied on Child"
        )
        val parsedErr = P2pFileProtocol.parseSyncError(JSONObject(P2pFileProtocol.buildSyncError(err)))
        assertEquals(err, parsedErr)
    }

    @Test
    fun syncMetadata_persistsLastSyncTimeAndErrorsLocally() = runBlocking {
        localRepo.updateSyncMetadata("child_meta") { meta ->
            meta.copy(
                lastSmsSyncAt = 1_700_000_555_000L,
                lastCallSyncAt = 1_700_000_666_000L,
                childSyncEnabled = true,
                smsPermissionGranted = true,
                callLogPermissionGranted = false,
                pendingSmsCount = 4,
                lastErrorMessage = "Call log permission denied"
            )
        }
        val stored = localRepo.getSyncMetadata("child_meta")
        assertNotNull(stored)
        assertEquals(1_700_000_555_000L, stored!!.lastSmsSyncAt)
        assertEquals(1_700_000_666_000L, stored.lastCallSyncAt)
        assertEquals(4, stored.pendingSmsCount)
        assertFalse(stored.callLogPermissionGranted)
        assertEquals("Call log permission denied", stored.lastErrorMessage)
    }
}
