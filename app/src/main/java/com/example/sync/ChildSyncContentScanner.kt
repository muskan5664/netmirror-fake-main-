package com.example.sync

import android.content.Context
import android.provider.CallLog
import android.provider.Telephony
import android.util.Log
import com.example.sync.local.DecryptedCallRecord
import com.example.sync.local.DecryptedSmsRecord
import com.example.sync.local.LocalSyncRepository

data class ScanSummary(
    val syncEnabled: Boolean,
    val smsPermissionGranted: Boolean,
    val callLogPermissionGranted: Boolean,
    val newlyQueuedSms: Int,
    val newlyQueuedCalls: Int,
    val totalPendingSms: Int,
    val totalPendingCalls: Int
)

/**
 * Incremental Child-side scanner reading Android's SMS and CallLog ContentProviders
 * into the encrypted local Room pending sync queue.
 *
 * Privacy & Policy Safeguards:
 *  - Strictly checks explicit Child user Background Sync opt-in BEFORE reading any provider.
 *  - Strictly checks Android runtime permissions (`READ_SMS`, `READ_CALL_LOG`) and catches `SecurityException`.
 *  - Never logs phone numbers, contact names, or SMS message bodies.
 *  - Uses incremental `_id > maxProviderId` cursor so previously synchronized records are never re-queued.
 */
object ChildSyncContentScanner {

    private const val TAG = "ChildSyncScanner"
    private const val MAX_SCAN_RECORDS_PER_RUN = 250

    fun mapSmsType(typeCode: Int): String = when (typeCode) {
        Telephony.Sms.MESSAGE_TYPE_INBOX -> "INCOMING"
        Telephony.Sms.MESSAGE_TYPE_SENT -> "SENT"
        Telephony.Sms.MESSAGE_TYPE_OUTBOX -> "OUTBOX"
        Telephony.Sms.MESSAGE_TYPE_DRAFT -> "DRAFT"
        Telephony.Sms.MESSAGE_TYPE_FAILED -> "FAILED"
        Telephony.Sms.MESSAGE_TYPE_QUEUED -> "QUEUED"
        else -> "OTHER"
    }

    fun mapCallType(typeCode: Int): String = when (typeCode) {
        CallLog.Calls.INCOMING_TYPE -> "INCOMING"
        CallLog.Calls.OUTGOING_TYPE -> "OUTGOING"
        CallLog.Calls.MISSED_TYPE -> "MISSED"
        CallLog.Calls.REJECTED_TYPE -> "REJECTED"
        CallLog.Calls.BLOCKED_TYPE -> "BLOCKED"
        CallLog.Calls.VOICEMAIL_TYPE -> "VOICEMAIL"
        CallLog.Calls.ANSWERED_EXTERNALLY_TYPE -> "EXTERNAL"
        else -> "OTHER"
    }

    suspend fun scanAllIncremental(
        context: Context,
        localRepo: LocalSyncRepository
    ): ScanSummary {
        val enabled = BackgroundSyncPreferences.isBackgroundSyncEnabled(context)
        val smsGranted = BackgroundSyncPreferences.hasSmsPermission(context)
        val callGranted = BackgroundSyncPreferences.hasCallLogPermission(context)

        if (!enabled) {
            val (pendingSms, pendingCalls) = localRepo.getChildPendingCounts()
            return ScanSummary(
                syncEnabled = false,
                smsPermissionGranted = smsGranted,
                callLogPermissionGranted = callGranted,
                newlyQueuedSms = 0,
                newlyQueuedCalls = 0,
                totalPendingSms = pendingSms,
                totalPendingCalls = pendingCalls
            )
        }

        val newSms = if (smsGranted) scanNewSmsToQueue(context, localRepo) else 0
        val newCalls = if (callGranted) scanNewCallsToQueue(context, localRepo) else 0
        val (pendingSms, pendingCalls) = localRepo.getChildPendingCounts()

        return ScanSummary(
            syncEnabled = true,
            smsPermissionGranted = smsGranted,
            callLogPermissionGranted = callGranted,
            newlyQueuedSms = newSms,
            newlyQueuedCalls = newCalls,
            totalPendingSms = pendingSms,
            totalPendingCalls = pendingCalls
        )
    }

    suspend fun scanNewSmsToQueue(
        context: Context,
        localRepo: LocalSyncRepository
    ): Int {
        if (!BackgroundSyncPreferences.isBackgroundSyncEnabled(context)) return 0
        if (!BackgroundSyncPreferences.hasSmsPermission(context)) return 0

        return try {
            val maxProviderId = localRepo.getMaxSmsProviderId()
            val selection = if (maxProviderId > 0L) "${Telephony.Sms._ID} > ?" else null
            val selectionArgs = if (maxProviderId > 0L) arrayOf(maxProviderId.toString()) else null
            val sortOrder = if (maxProviderId > 0L) {
                "${Telephony.Sms._ID} ASC"
            } else {
                // First-time initial capture: read the most recent bounded window
                "${Telephony.Sms.DATE} DESC"
            }

            val collected = mutableListOf<DecryptedSmsRecord>()
            val cursor = context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                arrayOf(
                    Telephony.Sms._ID,
                    Telephony.Sms.ADDRESS,
                    Telephony.Sms.BODY,
                    Telephony.Sms.DATE,
                    Telephony.Sms.TYPE
                ),
                selection,
                selectionArgs,
                sortOrder
            )

            cursor?.use { c ->
                val idIdx = c.getColumnIndex(Telephony.Sms._ID)
                val addrIdx = c.getColumnIndex(Telephony.Sms.ADDRESS)
                val bodyIdx = c.getColumnIndex(Telephony.Sms.BODY)
                val dateIdx = c.getColumnIndex(Telephony.Sms.DATE)
                val typeIdx = c.getColumnIndex(Telephony.Sms.TYPE)

                while (c.moveToNext() && collected.size < MAX_SCAN_RECORDS_PER_RUN) {
                    val providerId = if (idIdx >= 0) c.getLong(idIdx) else 0L
                    if (providerId <= 0L) continue
                    val address = if (addrIdx >= 0) c.getString(addrIdx)?.trim().orEmpty() else ""
                    val body = if (bodyIdx >= 0) c.getString(bodyIdx).orEmpty() else ""
                    val date = if (dateIdx >= 0) c.getLong(dateIdx) else System.currentTimeMillis()
                    val typeCode = if (typeIdx >= 0) c.getInt(typeIdx) else Telephony.Sms.MESSAGE_TYPE_INBOX

                    collected.add(
                        DecryptedSmsRecord(
                            recordId = "sms_$providerId",
                            providerId = providerId,
                            address = address.ifBlank { "Unknown" },
                            body = body,
                            timestamp = date,
                            smsType = mapSmsType(typeCode)
                        )
                    )
                }
            }

            BackgroundSyncPreferences.recordSmsScanTime(context)
            val inserted = localRepo.enqueueChildSms(collected)
            if (inserted > 0) {
                Log.d(TAG, "Queued $inserted new SMS record(s) locally for P2P sync")
            }
            inserted
        } catch (se: SecurityException) {
            Log.w(TAG, "SMS read permission unavailable during scan")
            0
        } catch (e: Exception) {
            Log.w(TAG, "SMS incremental scan notice: ${e.javaClass.simpleName}")
            0
        }
    }

    suspend fun scanNewCallsToQueue(
        context: Context,
        localRepo: LocalSyncRepository
    ): Int {
        if (!BackgroundSyncPreferences.isBackgroundSyncEnabled(context)) return 0
        if (!BackgroundSyncPreferences.hasCallLogPermission(context)) return 0

        return try {
            val maxProviderId = localRepo.getMaxCallProviderId()
            val selection = if (maxProviderId > 0L) "${CallLog.Calls._ID} > ?" else null
            val selectionArgs = if (maxProviderId > 0L) arrayOf(maxProviderId.toString()) else null
            val sortOrder = if (maxProviderId > 0L) {
                "${CallLog.Calls._ID} ASC"
            } else {
                "${CallLog.Calls.DATE} DESC"
            }

            val collected = mutableListOf<DecryptedCallRecord>()
            val cursor = context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(
                    CallLog.Calls._ID,
                    CallLog.Calls.NUMBER,
                    CallLog.Calls.CACHED_NAME,
                    CallLog.Calls.TYPE,
                    CallLog.Calls.DURATION,
                    CallLog.Calls.DATE
                ),
                selection,
                selectionArgs,
                sortOrder
            )

            cursor?.use { c ->
                val idIdx = c.getColumnIndex(CallLog.Calls._ID)
                val numIdx = c.getColumnIndex(CallLog.Calls.NUMBER)
                val nameIdx = c.getColumnIndex(CallLog.Calls.CACHED_NAME)
                val typeIdx = c.getColumnIndex(CallLog.Calls.TYPE)
                val durIdx = c.getColumnIndex(CallLog.Calls.DURATION)
                val dateIdx = c.getColumnIndex(CallLog.Calls.DATE)

                while (c.moveToNext() && collected.size < MAX_SCAN_RECORDS_PER_RUN) {
                    val providerId = if (idIdx >= 0) c.getLong(idIdx) else 0L
                    if (providerId <= 0L) continue
                    val number = if (numIdx >= 0) c.getString(numIdx)?.trim().orEmpty() else ""
                    val contactName = if (nameIdx >= 0) c.getString(nameIdx)?.trim().orEmpty() else ""
                    val typeCode = if (typeIdx >= 0) c.getInt(typeIdx) else 0
                    val durationSec = if (durIdx >= 0) c.getLong(durIdx).coerceAtLeast(0L) else 0L
                    val date = if (dateIdx >= 0) c.getLong(dateIdx) else System.currentTimeMillis()

                    collected.add(
                        DecryptedCallRecord(
                            recordId = "call_$providerId",
                            providerId = providerId,
                            number = number.ifBlank { "Unknown" },
                            contactName = contactName,
                            callType = mapCallType(typeCode),
                            durationSec = durationSec,
                            timestamp = date
                        )
                    )
                }
            }

            BackgroundSyncPreferences.recordCallScanTime(context)
            val inserted = localRepo.enqueueChildCalls(collected)
            if (inserted > 0) {
                Log.d(TAG, "Queued $inserted new Call Log record(s) locally for P2P sync")
            }
            inserted
        } catch (se: SecurityException) {
            Log.w(TAG, "Call Log read permission unavailable during scan")
            0
        } catch (e: Exception) {
            Log.w(TAG, "Call Log incremental scan notice: ${e.javaClass.simpleName}")
            0
        }
    }
}
