package com.example.service

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Device Admin Receiver for Parental Safety.
 * Adding app as a Device Administrator prevents users or third-party task killers
 * from force stopping the app or easily killing background operations.
 */
class SafetyDeviceAdminReceiver : DeviceAdminReceiver() {
    override fun onEnabled(context: Context, intent: Intent) {
        super.onEnabled(context, intent)
        Log.d("SafetyDeviceAdminReceiver", "Device Admin enabled for Parental Safety")
        try {
            LocationTrackingService.startService(context)
        } catch (e: Exception) {
            Log.e("SafetyDeviceAdminReceiver", "Error starting LocationTrackingService on Device Admin enable: ${e.message}", e)
        }
    }

    override fun onDisabled(context: Context, intent: Intent) {
        super.onDisabled(context, intent)
        Log.w("SafetyDeviceAdminReceiver", "Device Admin disabled for Parental Safety")
    }
}
