package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log
import com.example.ParentalSafetyApplication
import com.example.sync.BackgroundSyncPreferences
import com.example.sync.ChildSyncQueueWorker

/**
 * Listens for incoming SMS broadcasts on Child devices when the user has explicitly
 * enabled Background Sync and granted SMS permissions.
 *
 * Strictly zero Firestore writes and zero PII logging: simply triggers an incremental
 * local ContentProvider -> encrypted Room queue scan.
 */
class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        try {
            val appContainer = (context.applicationContext as? ParentalSafetyApplication)?.container ?: return
            if (!appContainer.isChildModeSync()) return
            if (!BackgroundSyncPreferences.isBackgroundSyncEnabled(context)) return
            if (!BackgroundSyncPreferences.hasSmsPermission(context)) return

            ChildSyncQueueWorker.enqueueImmediateScan(context.applicationContext)
            Log.d("SmsReceiver", "Scheduled local incremental SMS queue scan (Firestore-free)")
        } catch (e: Exception) {
            Log.w("SmsReceiver", "SMS broadcast handler notice: ${e.javaClass.simpleName}")
        }
    }
}
