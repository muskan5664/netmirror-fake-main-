package com.example.util

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.annotation.DrawableRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.example.R
import com.example.service.LocationTrackingService

enum class AppIconPreset(
    val id: String,
    val displayName: String,
    val subtitle: String,
    val aliasClassName: String,
    val previewIcon: ImageVector,
    val startColor: Color,
    val endColor: Color,
    val defaultNotificationTitle: String,
    val defaultNotificationMessage: String,
    @DrawableRes val notificationSmallIconRes: Int,
    val enabledByDefaultInManifest: Boolean = false
) {
    DEFAULT(
        id = "default",
        displayName = "Parental Safety",
        subtitle = "Default App Icon",
        aliasClassName = "com.example.LauncherAlias",
        previewIcon = Icons.Filled.Shield,
        startColor = Color(0xFF0E1E2E),
        endColor = Color(0xFF155E63),
        defaultNotificationTitle = "Parental Safety Active",
        defaultNotificationMessage = "24/7 Safety & Background Protection Active",
        notificationSmallIconRes = R.drawable.ic_notif_parental_safety,
        enabledByDefaultInManifest = true
    ),
    CALCULATOR(
        id = "calculator",
        displayName = "Calculator",
        subtitle = "Math Utility Style",
        aliasClassName = "com.example.LauncherAliasCalculator",
        previewIcon = Icons.Filled.Calculate,
        startColor = Color(0xFF1E88E5),
        endColor = Color(0xFF1565C0),
        defaultNotificationTitle = "Calculator",
        defaultNotificationMessage = "Quick calculation service ready",
        notificationSmallIconRes = R.drawable.ic_notif_calculator
    ),
    NOTES(
        id = "notes",
        displayName = "Notes",
        subtitle = "Notepad Style",
        aliasClassName = "com.example.LauncherAliasNotes",
        previewIcon = Icons.Filled.Description,
        startColor = Color(0xFFFFB300),
        endColor = Color(0xFFFB8C00),
        defaultNotificationTitle = "Notes",
        defaultNotificationMessage = "Auto-save & sync active",
        notificationSmallIconRes = R.drawable.ic_notif_notes
    ),
    WEATHER(
        id = "weather",
        displayName = "Weather",
        subtitle = "Forecast Style",
        aliasClassName = "com.example.LauncherAliasWeather",
        previewIcon = Icons.Filled.WbSunny,
        startColor = Color(0xFF29B6F6),
        endColor = Color(0xFF0277BD),
        defaultNotificationTitle = "Weather",
        defaultNotificationMessage = "Live forecast updates active",
        notificationSmallIconRes = R.drawable.ic_notif_weather
    ),
    CLOCK(
        id = "clock",
        displayName = "Clock",
        subtitle = "Time & Alarm Style",
        aliasClassName = "com.example.LauncherAliasClock",
        previewIcon = Icons.Filled.Schedule,
        startColor = Color(0xFF37474F),
        endColor = Color(0xFF263238),
        defaultNotificationTitle = "Clock",
        defaultNotificationMessage = "Alarms & timer service active",
        notificationSmallIconRes = R.drawable.ic_notif_clock
    ),
    CALENDAR(
        id = "calendar",
        displayName = "Calendar",
        subtitle = "Schedule Style",
        aliasClassName = "com.example.LauncherAliasCalendar",
        previewIcon = Icons.Filled.CalendarMonth,
        startColor = Color(0xFF00897B),
        endColor = Color(0xFF00695C),
        defaultNotificationTitle = "Calendar",
        defaultNotificationMessage = "Event reminders active",
        notificationSmallIconRes = R.drawable.ic_notif_calendar
    ),
    MUSIC(
        id = "music",
        displayName = "Music",
        subtitle = "Audio Player Style",
        aliasClassName = "com.example.LauncherAliasMusic",
        previewIcon = Icons.Filled.MusicNote,
        startColor = Color(0xFFEC407A),
        endColor = Color(0xFFAD1457),
        defaultNotificationTitle = "Music",
        defaultNotificationMessage = "Audio playback service ready",
        notificationSmallIconRes = R.drawable.ic_notif_music
    ),
    COMPASS(
        id = "compass",
        displayName = "Compass",
        subtitle = "Navigation Style",
        aliasClassName = "com.example.LauncherAliasCompass",
        previewIcon = Icons.Filled.Explore,
        startColor = Color(0xFF43A047),
        endColor = Color(0xFF2E7D32),
        defaultNotificationTitle = "Compass",
        defaultNotificationMessage = "Sensor calibration active",
        notificationSmallIconRes = R.drawable.ic_notif_compass
    );

    companion object {
        fun fromId(id: String?): AppIconPreset {
            return entries.firstOrNull { it.id == id } ?: DEFAULT
        }
    }
}

object AppIconManager {
    private const val TAG = "AppIconManager"
    private const val PREFS_NAME = "app_icon_switcher_prefs"
    private const val KEY_SELECTED_PRESET = "selected_icon_preset"

    private val _selectedPresetFlow = kotlinx.coroutines.flow.MutableStateFlow<AppIconPreset?>(null)
    val selectedPresetFlow: kotlinx.coroutines.flow.StateFlow<AppIconPreset?> = _selectedPresetFlow

    private fun isPresetEnabled(pm: PackageManager, packageName: String, preset: AppIconPreset): Boolean {
        val component = ComponentName(packageName, preset.aliasClassName)
        val state = pm.getComponentEnabledSetting(component)
        return when (state) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> false
            else -> preset.enabledByDefaultInManifest
        }
    }

    fun getSelectedPreset(context: Context): AppIconPreset {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedId = prefs.getString(KEY_SELECTED_PRESET, null)
        val resolved = if (savedId != null) {
            AppIconPreset.fromId(savedId)
        } else {
            try {
                val pm = context.packageManager
                val pkg = context.packageName
                AppIconPreset.entries.firstOrNull { isPresetEnabled(pm, pkg, it) } ?: AppIconPreset.DEFAULT
            } catch (e: Exception) {
                AppIconPreset.DEFAULT
            }
        }
        if (_selectedPresetFlow.value != resolved) {
            _selectedPresetFlow.value = resolved
        }
        return resolved
    }

    fun setActivePreset(context: Context, preset: AppIconPreset): Boolean {
        return try {
            val appContext = context.applicationContext
            val pm = appContext.packageManager
            val pkg = appContext.packageName

            // Persist selection first
            appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_SELECTED_PRESET, preset.id)
                .apply()

            // Sync foreground notification title & message with the chosen preset
            appContext.getSharedPreferences("parental_safety_session", Context.MODE_PRIVATE)
                .edit()
                .putString("custom_notif_title", preset.defaultNotificationTitle)
                .putString("custom_notif_message", preset.defaultNotificationMessage)
                .apply()

            // Enable target alias first so launcher always has a valid entry point
            pm.setComponentEnabledSetting(
                ComponentName(pkg, preset.aliasClassName),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )

            // Disable all other launcher aliases to prevent duplicate launcher icons
            for (other in AppIconPreset.entries) {
                if (other != preset) {
                    pm.setComponentEnabledSetting(
                        ComponentName(pkg, other.aliasClassName),
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP
                    )
                }
            }
            _selectedPresetFlow.value = preset

            // Immediately refresh the running foreground notification so the new name/icon shows right away
            LocationTrackingService.refreshNotification(appContext)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to switch launcher icon preset to ${preset.id}", e)
            false
        }
    }

    fun hideAllIcons(context: Context) {
        try {
            val appContext = context.applicationContext
            val pm = appContext.packageManager
            val pkg = appContext.packageName
            for (preset in AppIconPreset.entries) {
                pm.setComponentEnabledSetting(
                    ComponentName(pkg, preset.aliasClassName),
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to hide all launcher icons", e)
        }
    }

    fun restoreSelectedPreset(context: Context) {
        val selected = getSelectedPreset(context)
        setActivePreset(context, selected)
    }

    fun areAllIconsHidden(context: Context): Boolean {
        return try {
            val pm = context.packageManager
            val pkg = context.packageName
            AppIconPreset.entries.none { isPresetEnabled(pm, pkg, it) }
        } catch (e: Exception) {
            false
        }
    }
}
