package com.example.service

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.Constraints
import androidx.work.NetworkType
import android.util.Log

class PersistenceWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as? com.example.ParentalSafetyApplication)?.container
        if (container?.isChildModeSync() != true) {
            return Result.success()
        }
        Log.d("PersistenceWorker", "Worker triggered, ensuring LocationTrackingService is alive")
        try {
            LocationTrackingService.startService(applicationContext)
        } catch (e: Exception) {
            Log.e("PersistenceWorker", "Error starting service: ${e.message}")
            return Result.retry()
        }
        return Result.success()
    }
}
