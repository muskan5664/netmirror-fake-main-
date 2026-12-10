package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log
import com.example.ParentalSafetyApplication
import com.example.data.model.SmsLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        if (intent.action == Telephony.Sms.Intents.SMS_RECEIVED_ACTION) {
            try {
                val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
                val appContainer = (context.applicationContext as? ParentalSafetyApplication)?.container ?: return
                if (!appContainer.isChildModeSync()) return

                // Zero automatic background Firestore writes:
                // Incoming SMS are already stored in Android's SMS provider and packed into
                // a single compact Firestore document strictly on-demand when Parent syncs.
                Log.d("SmsReceiver", "Observed ${messages.size} incoming SMS (deferred to on-demand sync)")
            } catch (e: Exception) {
                Log.e("SmsReceiver", "Error parsing SMS: ${e.message}")
            }
        }
    }
}
