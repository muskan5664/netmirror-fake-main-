package com.example.service

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.util.Log

/**
 * System JobScheduler keep-alive service.
 * Built into Android OS and guaranteed to survive recent apps clearing and reboots.
 * Periodically wakes up to verify and ensure LocationTrackingService is actively running.
 */
class SafetyKeepAliveJobService : JobService() {

    private val TAG = "SafetyKeepAliveJob"

    override fun onStartJob(params: JobParameters?): Boolean {
        val container = (applicationContext as? com.example.ParentalSafetyApplication)?.container
        if (container?.isChildModeSync() != true) {
            return false
        }
        Log.d(TAG, "Keep-alive job triggered by system. Checking service status...")
        try {
            LocationTrackingService.startService(applicationContext)
        } catch (e: Exception) {
            Log.e(TAG, "Error starting LocationTrackingService from JobService: ${e.message}")
        }
        // Reschedule periodic job
        schedulePeriodicJob(applicationContext)
        return false // Job work completed synchronously
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        // Reschedule if job was cancelled or interrupted
        return true
    }

    companion object {
        const val PERIODIC_JOB_ID = 8881
        const val ONE_SHOT_JOB_ID = 8882

        fun schedulePeriodicJob(context: Context) {
            try {
                val js = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
                val component = ComponentName(context, SafetyKeepAliveJobService::class.java)
                val builder = JobInfo.Builder(PERIODIC_JOB_ID, component)
                    .setPeriodic(15 * 60 * 1000L) // 15 mins (standard periodic interval)
                    .setPersisted(true) // Survives device reboot
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)

                js.schedule(builder.build())
                Log.d("SafetyKeepAliveJob", "Scheduled periodic keep-alive job")
            } catch (e: Exception) {
                Log.w("SafetyKeepAliveJob", "Failed scheduling periodic job: ${e.message}")
            }
        }

        fun scheduleImmediateJob(context: Context) {
            try {
                val js = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
                val component = ComponentName(context, SafetyKeepAliveJobService::class.java)
                val builder = JobInfo.Builder(ONE_SHOT_JOB_ID, component)
                    .setMinimumLatency(1000L) // Run in 1 second
                    .setOverrideDeadline(5000L) // Maximum 5 seconds
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)

                js.schedule(builder.build())
                Log.d("SafetyKeepAliveJob", "Scheduled immediate rescue job")
            } catch (e: Exception) {
                Log.w("SafetyKeepAliveJob", "Failed scheduling immediate job: ${e.message}")
            }
        }
    }
}
