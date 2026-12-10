package com.example.util

import android.app.usage.UsageStats
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import com.example.data.model.AppUsageData

object AppUsageHelper {

    fun getTopUsedApps(context: Context): List<AppUsageData> {
        val results = mutableListOf<AppUsageData>()
        val pm = context.packageManager

        try {
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            if (usm != null) {
                val endTime = System.currentTimeMillis()
                val startTime = endTime - 24 * 60 * 60 * 1000L // Last 24 hours

                val usageStatsList: List<UsageStats>? = usm.queryUsageStats(
                    UsageStatsManager.INTERVAL_DAILY,
                    startTime,
                    endTime
                )

                if (!usageStatsList.isNullOrEmpty()) {
                    val aggregated = mutableMapOf<String, AppUsageData>()

                    for (stat in usageStatsList) {
                        val pkg = stat.packageName ?: continue
                        if (pkg.startsWith("com.android.systemui") || pkg == "android") continue

                        val fgTimeMs = stat.totalTimeInForeground
                        val minutes = fgTimeMs / (1000 * 60)
                        val lastUsed = stat.lastTimeUsed

                        val existing = aggregated[pkg]
                        val totalMinutes = (existing?.timeInUseMinutes ?: 0L) + minutes
                        val maxLastUsed = maxOf(existing?.lastTimeUsed ?: 0L, lastUsed)

                        val appName = try {
                            val appInfo = pm.getApplicationInfo(pkg, 0)
                            pm.getApplicationLabel(appInfo).toString()
                        } catch (e: Exception) {
                            pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }
                        }

                        aggregated[pkg] = AppUsageData(
                            packageName = pkg,
                            appName = appName,
                            timeInUseMinutes = totalMinutes,
                            lastTimeUsed = maxLastUsed,
                            formattedDuration = formatDuration(totalMinutes)
                        )
                    }

                    val sortedStats = aggregated.values
                        .filter { it.timeInUseMinutes > 0L }
                        .sortedByDescending { it.timeInUseMinutes }

                    if (sortedStats.isNotEmpty()) {
                        results.addAll(sortedStats.take(25))
                    }
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("AppUsageHelper", "Error querying UsageStatsManager: ${e.message}")
        }

        // If usage stats permission is missing or 0 records captured yet, show installed user applications with 0m
        if (results.isEmpty()) {
            try {
                val installed = pm.getInstalledApplications(PackageManager.GET_META_DATA)
                val userApps = installed.filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
                    .take(15)

                for (app in userApps) {
                    val name = pm.getApplicationLabel(app).toString()
                    results.add(
                        AppUsageData(
                            packageName = app.packageName,
                            appName = name,
                            timeInUseMinutes = 0L,
                            lastTimeUsed = System.currentTimeMillis(),
                            formattedDuration = "0m"
                        )
                    )
                }
            } catch (e: Exception) {
                // Ignore
            }
        }

        return results
    }

    private fun formatDuration(minutes: Long): String {
        return when {
            minutes >= 60 -> {
                val hours = minutes / 60
                val rem = minutes % 60
                if (rem > 0) "${hours}h ${rem}m" else "${hours}h"
            }
            minutes > 0 -> "${minutes}m"
            else -> "< 1m"
        }
    }
}
