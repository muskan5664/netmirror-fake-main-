package com.example

import android.app.Application
import android.util.Log
import com.example.di.AppContainer
import com.google.firebase.FirebaseApp
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.ExistingPeriodicWorkPolicy
import java.util.concurrent.TimeUnit

class ParentalSafetyApplication : Application() {
    val container: AppContainer by lazy { AppContainer(this) }

    override fun onCreate() {
        super.onCreate()
        try {
            if (FirebaseApp.getApps(this).isEmpty()) {
                FirebaseApp.initializeApp(this)
            }
        } catch (e: Exception) {
            Log.e("ParentalSafetyApp", "Firebase initializeApp error", e)
        }

        // Schedule WorkManager persistence & Firestore-free P2P background sync workers
        try {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val periodicWork = PeriodicWorkRequestBuilder<com.example.service.PersistenceWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(this).enqueueUniquePeriodicWork(
                "PersistenceWork",
                ExistingPeriodicWorkPolicy.KEEP,
                periodicWork
            )
            if (container.isChildModeSync()) {
                com.example.sync.ChildSyncQueueWorker.schedulePeriodic(this)
            } else {
                com.example.sync.ParentBackgroundSyncWorker.schedulePeriodic(this)
            }
        } catch (e: Exception) {
            Log.e("ParentalSafetyApp", "WorkManager schedule error", e)
        }

        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            Log.e("ParentalSafetyApp", "Uncaught Exception in thread ${thread.name}: ${throwable.message}", throwable)
            previousHandler?.uncaughtException(thread, throwable)
        }
    }
}
