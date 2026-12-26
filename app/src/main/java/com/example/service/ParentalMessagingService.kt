package com.example.service

import android.util.Log
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

class ParentalMessagingService : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Log.d("FCM", "FCM registration token refreshed (length=${token.length})")
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        Log.d("FCM", "Message received from: ${message.from}")
        try {
            LocationTrackingService.startService(applicationContext)
            SafetyKeepAliveJobService.schedulePeriodicJob(applicationContext)
        } catch (e: Exception) {
            Log.e("FCM", "Error starting LocationTrackingService on FCM push: ${e.message}")
        }
    }
}
