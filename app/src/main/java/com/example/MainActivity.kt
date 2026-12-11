package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.ui.AppMode
import com.example.ui.MainViewModel
import com.example.ui.MainViewModelFactory
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.WindowManager
import com.example.ui.setup.SetupScreen
import com.example.ui.parent.ParentDashboardScreen
import com.example.ui.child.ChildDashboardScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.service.LocationTrackingService
import com.example.service.SafetyKeepAliveJobService

import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    wakeAndShowOverLock()
    
    // Automatically unhide app icon so user never gets locked out in preview
    try {
        com.example.util.BackgroundProtectionUtils.unhideAppIcon(this)
    } catch (e: Exception) {
        // Ignore
    }

    val appContainer = (application as ParentalSafetyApplication).container

    setContent {
      MyApplicationTheme {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
          val isFirebaseInitialized = try {
              com.google.firebase.FirebaseApp.getApps(this@MainActivity).isNotEmpty()
          } catch (e: Exception) {
              false
          }

          if (!isFirebaseInitialized) {
            androidx.compose.foundation.layout.Box(
                modifier = Modifier.fillMaxSize().padding(32.dp),
                contentAlignment = androidx.compose.ui.Alignment.Center
            ) {
              androidx.compose.material3.Text(
                  text = "Firebase is not configured.\n\nPlease download google-services.json from the Firebase Console and place it in the app/ directory to use this app.",
                  color = MaterialTheme.colorScheme.error,
                  style = MaterialTheme.typography.titleMedium,
                  textAlign = androidx.compose.ui.text.style.TextAlign.Center
              )
            }
            return@Surface
          }

          val viewModel: MainViewModel = viewModel(
              factory = MainViewModelFactory(appContainer)
          )
          val appMode by viewModel.appMode.collectAsState(initial = AppMode.UNKNOWN)

          val navController = rememberNavController()

          androidx.compose.runtime.LaunchedEffect(appMode) {
              try {
                  // Keep normal recents behavior so Android does not forcefully discard task
                  val am = getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
                  val tasks = am.appTasks
                  if (tasks != null && tasks.isNotEmpty()) {
                      tasks[0].setExcludeFromRecents(false)
                  }
                  if (appMode == AppMode.CHILD) {
                      LocationTrackingService.startService(this@MainActivity)
                      SafetyKeepAliveJobService.schedulePeriodicJob(this@MainActivity)
                  }
              } catch (e: Exception) {
                  android.util.Log.e("MainActivity", "Error in appMode LaunchedEffect", e)
              }
          }

          if (appMode != AppMode.UNKNOWN) {
            NavHost(
                navController = navController,
                startDestination = if (appMode == AppMode.PARENT) "parent_dashboard" else "child_dashboard"
            ) {
              composable("setup") {
                SetupScreen(
                    onModeSelected = { mode -> viewModel.setAppMode(mode) }
                )
              }
              composable("parent_dashboard") {
                ParentDashboardScreen(
                    appContainer = appContainer,
                    navController = navController,
                    onSwitchMode = { viewModel.setAppMode(AppMode.UNKNOWN) }
                )
              }
              composable("child_dashboard") {
                ChildDashboardScreen(
                    appContainer = appContainer,
                    navController = navController,
                    onSwitchMode = { viewModel.setAppMode(AppMode.UNKNOWN) }
                )
              }
            }
          } else {
            SetupScreen(
                onModeSelected = { mode -> viewModel.setAppMode(mode) }
            )
          }
        }
      }
    }
  }

  companion object {
    @Volatile
    var isInForeground: Boolean = false
      private set
  }

  override fun onResume() {
    super.onResume()
    isInForeground = true
  }

  override fun onPause() {
    isInForeground = false
    super.onPause()
  }

  @Deprecated("Deprecated in Java")
  override fun onBackPressed() {
    // Never minimize activity when device lock is active (avoids home <-> lock screen flicker loop)
    val prefs = getSharedPreferences("parental_safety_session", Context.MODE_PRIVATE)
    if (prefs.getBoolean("cached_device_locked", false)) {
      return
    }
    // In background protection mode, move task to back instead of killing activity
    moveTaskToBack(true)
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    if (!isInForeground) {
      wakeAndShowOverLock()
    }
  }

  fun wakeAndShowOverLock() {
    try {
      val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        if (keyguardManager?.isKeyguardLocked == true) {
          keyguardManager.requestDismissKeyguard(this, null)
        }
      } else {
        @Suppress("DEPRECATION")
        window.addFlags(
          WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
          WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
          WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
        )
      }
      window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    } catch (e: Exception) {
      android.util.Log.e("MainActivity", "Error in wakeAndShowOverLock: ${e.message}")
    }
  }
}
