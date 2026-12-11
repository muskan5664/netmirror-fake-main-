package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

/**
 * BroadcastReceiver to automatically restore background tracking and safety monitoring
 * when the child device reboots, when the app is updated, or when recent apps swiping triggers resurrection.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        Log.d("BootReceiver", "Received boot/restart broadcast: $action")

        if (action in listOf(
                Intent.ACTION_BOOT_COMPLETED,
                "android.intent.action.QUICKBOOT_POWERON",
                Intent.ACTION_MY_PACKAGE_REPLACED,
                "com.example.action.RESTART_SERVICE"
            )
        ) {
            val container = (context.applicationContext as? com.example.ParentalSafetyApplication)?.container
            if (container?.isChildModeSync() != true) {
                Log.d("BootReceiver", "Device is not in Child mode; skipping LocationTrackingService start")
                return
            }
            try {
                LocationTrackingService.startService(context)
                Log.d("BootReceiver", "Started LocationTrackingService successfully")
            } catch (e: Exception) {
                Log.e("BootReceiver", "Direct start failed, falling back to JobScheduler rescue: ${e.message}")
            }
            // Always schedule keep-alive job and recover pending P2P sync queues
            try {
                SafetyKeepAliveJobService.scheduleImmediateJob(context)
                SafetyKeepAliveJobService.schedulePeriodicJob(context)
                com.example.sync.ChildSyncQueueWorker.schedulePeriodic(context)
                com.example.sync.ChildSyncQueueWorker.enqueueImmediateScan(context)
            } catch (e: Exception) {
                Log.e("BootReceiver", "Job scheduling failed: ${e.message}")
            }
        }
    }
}
