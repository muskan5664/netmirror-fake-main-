package com.example.util

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import com.example.data.model.AppUsageData
import java.util.Calendar
import java.util.Locale

data class InstalledAppUsageInfo(
    val packageName: String,
    val appName: String,
    val isSystemApp: Boolean,
    val isLaunchable: Boolean,
    val usageTimeMs: Long,
    val lastTimeUsed: Long,
    val formattedDuration: String,
    val isBlocked: Boolean
)

data class InstalledAppUsageSnapshot(
    val usagePermissionGranted: Boolean,
    val totalScreenTimeMs: Long,
    val windowStartMs: Long,
    val windowEndMs: Long,
    val blockedPackages: List<String>,
    val apps: List<InstalledAppUsageInfo>
)

data class UsageEventSample(
    val packageName: String,
    val eventType: Int,
    val timestampMs: Long
)

data class ComputedUsageSummary(
    val totalScreenTimeMs: Long,
    val perAppDurationMs: Map<String, Long>,
    val perAppLastUsedMs: Map<String, Long>
)

/**
 * Local on-device installed-app scanner and exact daily Screen Time calculator.
 * Operates 100% locally via PackageManager, UsageStatsManager, and SharedPreferences
 * (zero Firestore reads/writes).
 */
object AppUsageHelper {

    private const val PREF_SESSION = "parental_safety_session"
    private const val KEY_CACHED_BLOCKED_APPS = "cached_blocked_apps"
    private const val KEY_P2P_BLOCKED_UPDATED_AT = "p2p_blocked_apps_updated_at"

    const val EVENT_ACTIVITY_RESUMED = UsageEvents.Event.ACTIVITY_RESUMED
    const val EVENT_ACTIVITY_PAUSED = UsageEvents.Event.ACTIVITY_PAUSED
    const val EVENT_ACTIVITY_STOPPED = UsageEvents.Event.ACTIVITY_STOPPED
    const val EVENT_SCREEN_NON_INTERACTIVE = UsageEvents.Event.SCREEN_NON_INTERACTIVE
    const val EVENT_DEVICE_SHUTDOWN = UsageEvents.Event.DEVICE_SHUTDOWN

    fun hasUsageAccessPermission(context: Context): Boolean {
        return try {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            }
            mode == AppOpsManager.MODE_ALLOWED
        } catch (_: Exception) {
            false
        }
    }

    fun openUsageAccessSettings(context: Context) {
        val intents = listOf(
            Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
            },
            Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (intent in intents) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return
            } catch (_: Exception) {
                // Try fallback
            }
        }
    }

    fun getCachedBlockedApps(context: Context): List<String> {
        val prefs = context.getSharedPreferences(PREF_SESSION, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_CACHED_BLOCKED_APPS, "") ?: ""
        return raw.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    fun saveCachedBlockedApps(context: Context, packages: List<String>): List<String> {
        val normalized = packages
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != context.packageName }
            .distinct()
        val prefs = context.getSharedPreferences(PREF_SESSION, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_CACHED_BLOCKED_APPS, normalized.joinToString(","))
            .putLong(KEY_P2P_BLOCKED_UPDATED_AT, System.currentTimeMillis())
            .apply()
        return normalized
    }

    fun hasLocalP2pBlockedOverride(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREF_SESSION, Context.MODE_PRIVATE)
        return prefs.getLong(KEY_P2P_BLOCKED_UPDATED_AT, 0L) > 0L
    }

    /**
     * Pure deterministic calculation of exact per-app foreground time and total phone screen time
     * from a chronological stream of UsageEvents within [windowStartMs, windowEndMs].
     */
    fun computeUsageFromEvents(
        events: List<UsageEventSample>,
        windowStartMs: Long,
        windowEndMs: Long,
        ignoredPackages: Set<String> = emptySet()
    ): ComputedUsageSummary {
        val perAppDuration = mutableMapOf<String, Long>()
        val perAppLastUsed = mutableMapOf<String, Long>()

        var activePkg: String? = null
        var activeStartMs = 0L

        fun closeActiveSession(endMs: Long) {
            val pkg = activePkg ?: return
            val clampedEnd = endMs.coerceIn(windowStartMs, windowEndMs)
            val clampedStart = activeStartMs.coerceIn(windowStartMs, windowEndMs)
            if (clampedEnd > clampedStart && !isIgnoredSystemPackage(pkg, ignoredPackages)) {
                val delta = clampedEnd - clampedStart
                perAppDuration[pkg] = (perAppDuration[pkg] ?: 0L) + delta
                perAppLastUsed[pkg] = maxOf(perAppLastUsed[pkg] ?: 0L, clampedEnd)
            }
            activePkg = null
            activeStartMs = 0L
        }

        val sorted = events.sortedBy { it.timestampMs }
        for (ev in sorted) {
            val ts = ev.timestampMs.coerceIn(windowStartMs, windowEndMs)
            when (ev.eventType) {
                EVENT_ACTIVITY_RESUMED -> {
                    if (activePkg != null && activePkg != ev.packageName) {
                        closeActiveSession(ts)
                    }
                    if (activePkg == null) {
                        activePkg = ev.packageName
                        activeStartMs = ts
                    }
                    if (!isIgnoredSystemPackage(ev.packageName, ignoredPackages)) {
                        perAppLastUsed[ev.packageName] = maxOf(perAppLastUsed[ev.packageName] ?: 0L, ts)
                    }
                }
                EVENT_ACTIVITY_PAUSED,
                EVENT_ACTIVITY_STOPPED -> {
                    if (activePkg == ev.packageName) {
                        closeActiveSession(ts)
                    }
                }
                EVENT_SCREEN_NON_INTERACTIVE,
                EVENT_DEVICE_SHUTDOWN -> {
                    closeActiveSession(ts)
                }
            }
        }

        // If an app is still in foreground right now, count up to windowEndMs (capped cleanly)
        if (activePkg != null && windowEndMs > activeStartMs) {
            closeActiveSession(windowEndMs)
        }

        val maxPossible = (windowEndMs - windowStartMs).coerceAtLeast(0L)
        val totalScreenTimeMs = perAppDuration.values.sum().coerceAtMost(maxPossible)

        return ComputedUsageSummary(
            totalScreenTimeMs = totalScreenTimeMs,
            perAppDurationMs = perAppDuration,
            perAppLastUsedMs = perAppLastUsed
        )
    }

    private fun isIgnoredSystemPackage(pkg: String, ignoredPackages: Set<String>): Boolean {
        if (pkg.isBlank()) return true
        if (pkg in ignoredPackages) return true
        if (pkg == "android" || pkg == "com.android.systemui") return true
        return false
    }

    /**
     * Collects ALL installed apps (both launchable user apps and system apps) plus
     * exact today's screen time (from local midnight to now) and local blocked state.
     */
    fun getInstalledAppsAndUsage(context: Context): InstalledAppUsageSnapshot {
        val now = System.currentTimeMillis()
        val startOfDay = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val pm = context.packageManager
        val usageGranted = hasUsageAccessPermission(context)
        val blockedSet = getCachedBlockedApps(context).toSet()

        // Identify default home/launcher packages so home-screen idle isn't inflated into screen time
        val launcherHomePackages = try {
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            pm.queryIntentActivities(homeIntent, 0)
                .mapNotNull { it.activityInfo?.packageName }
                .toSet()
        } catch (_: Exception) {
            emptySet()
        }

        val perAppDurationMs = mutableMapOf<String, Long>()
        val perAppLastUsedMs = mutableMapOf<String, Long>()
        var totalScreenTimeMs = 0L

        if (usageGranted) {
            try {
                val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
                if (usm != null) {
                    val rawEvents = mutableListOf<UsageEventSample>()
                    val usageEvents = usm.queryEvents(startOfDay, now)
                    val eventObj = UsageEvents.Event()
                    while (usageEvents.hasNextEvent()) {
                        usageEvents.getNextEvent(eventObj)
                        val pkg = eventObj.packageName ?: continue
                        val type = eventObj.eventType
                        if (type == EVENT_ACTIVITY_RESUMED ||
                            type == EVENT_ACTIVITY_PAUSED ||
                            type == EVENT_ACTIVITY_STOPPED ||
                            type == EVENT_SCREEN_NON_INTERACTIVE ||
                            type == EVENT_DEVICE_SHUTDOWN
                        ) {
                            rawEvents.add(UsageEventSample(pkg, type, eventObj.timeStamp))
                        }
                    }

                    val computed = computeUsageFromEvents(
                        events = rawEvents,
                        windowStartMs = startOfDay,
                        windowEndMs = now,
                        ignoredPackages = launcherHomePackages
                    )
                    perAppDurationMs.putAll(computed.perAppDurationMs)
                    perAppLastUsedMs.putAll(computed.perAppLastUsedMs)
                    totalScreenTimeMs = computed.totalScreenTimeMs

                    // OEM fallback: if queryEvents yielded nothing, query aggregated daily stats
                    if (perAppDurationMs.isEmpty()) {
                        val aggregated = usm.queryAndAggregateUsageStats(startOfDay, now)
                        if (!aggregated.isNullOrEmpty()) {
                            for ((pkg, stat) in aggregated) {
                                if (isIgnoredSystemPackage(pkg, launcherHomePackages)) continue
                                val fgMs = stat.totalTimeInForeground
                                if (fgMs > 0L) {
                                    perAppDurationMs[pkg] = fgMs
                                    perAppLastUsedMs[pkg] = stat.lastTimeUsed
                                }
                            }
                            totalScreenTimeMs = perAppDurationMs.values.sum()
                                .coerceAtMost((now - startOfDay).coerceAtLeast(0L))
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("AppUsageHelper", "Error computing daily usage stats: ${e.message}")
            }
        }

        // 1. Discover ALL launchable apps (every app visible in launcher/app drawer)
        val launchableMap = linkedMapOf<String, String>()
        try {
            val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolveInfos = pm.queryIntentActivities(mainIntent, 0)
            for (ri in resolveInfos) {
                val pkg = ri.activityInfo?.packageName ?: continue
                if (pkg == context.packageName) continue
                val label = try {
                    ri.loadLabel(pm).toString().trim()
                } catch (_: Exception) {
                    pkg
                }
                if (label.isNotEmpty()) {
                    launchableMap[pkg] = label
                }
            }
        } catch (e: Exception) {
            android.util.Log.w("AppUsageHelper", "queryIntentActivities notice: ${e.message}")
        }

        // 2. Discover ALL installed applications (requires QUERY_ALL_PACKAGES on API 30+)
        val appInfoMap = linkedMapOf<String, ApplicationInfo>()
        try {
            val installed = pm.getInstalledApplications(PackageManager.GET_META_DATA)
            for (info in installed) {
                if (info.packageName == context.packageName) continue
                appInfoMap[info.packageName] = info
            }
        } catch (e: Exception) {
            android.util.Log.w("AppUsageHelper", "getInstalledApplications notice: ${e.message}")
        }

        val allPackages = linkedSetOf<String>().apply {
            addAll(launchableMap.keys)
            addAll(appInfoMap.keys)
            addAll(perAppDurationMs.keys)
            addAll(blockedSet)
        }
        allPackages.remove(context.packageName)

        val apps = allPackages.mapNotNull { pkg ->
            if (pkg.isBlank() || pkg == "android") return@mapNotNull null
            val info = appInfoMap[pkg]
            val isLaunchable = launchableMap.containsKey(pkg)
            val isSystem = if (info != null) {
                (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                    (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
            } else {
                false
            }
            val durationMs = perAppDurationMs[pkg] ?: 0L
            val lastUsed = perAppLastUsedMs[pkg] ?: 0L
            val isBlocked = pkg in blockedSet

            // Keep all launchable apps, all user-installed apps, all apps with usage today, and all blocked apps.
            // Also keep non-launchable system apps only if they have usage or are blocked, to keep payload crisp.
            if (!isLaunchable && isSystem && durationMs == 0L && !isBlocked) {
                return@mapNotNull null
            }

            val label = launchableMap[pkg]
                ?: info?.let {
                    try {
                        pm.getApplicationLabel(it).toString().trim()
                    } catch (_: Exception) {
                        null
                    }
                }
                ?: pkg.substringAfterLast('.').replaceFirstChar { it.uppercase(Locale.US) }

            InstalledAppUsageInfo(
                packageName = pkg,
                appName = label.ifBlank { pkg },
                isSystemApp = isSystem,
                isLaunchable = isLaunchable,
                usageTimeMs = durationMs,
                lastTimeUsed = lastUsed,
                formattedDuration = formatDurationMs(durationMs),
                isBlocked = isBlocked
            )
        }.sortedWith(
            compareByDescending<InstalledAppUsageInfo> { it.usageTimeMs }
                .thenByDescending { it.isBlocked }
                .thenBy { it.appName.lowercase(Locale.US) }
        )

        return InstalledAppUsageSnapshot(
            usagePermissionGranted = usageGranted,
            totalScreenTimeMs = totalScreenTimeMs,
            windowStartMs = startOfDay,
            windowEndMs = now,
            blockedPackages = blockedSet.sorted(),
            apps = apps
        )
    }

    /**
     * Backwards-compatible helper returning AppUsageData list.
     */
    fun getTopUsedApps(context: Context): List<AppUsageData> {
        val snapshot = getInstalledAppsAndUsage(context)
        return snapshot.apps.map { app ->
            AppUsageData(
                packageName = app.packageName,
                appName = app.appName,
                timeInUseMinutes = app.usageTimeMs / 60_000L,
                lastTimeUsed = app.lastTimeUsed,
                formattedDuration = app.formattedDuration
            )
        }
    }

    fun formatDurationMs(durationMs: Long): String {
        if (durationMs <= 0L) return "0m"
        val totalSeconds = durationMs / 1000L
        if (totalSeconds < 60L) return "< 1m"
        val totalMinutes = totalSeconds / 60L
        val hours = totalMinutes / 60L
        val mins = totalMinutes % 60L
        return when {
            hours > 0L && mins > 0L -> "${hours}h ${mins}m"
            hours > 0L -> "${hours}h"
            else -> "${mins}m"
        }
    }
}
