package com.example.util

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import com.example.service.SafetyAccessibilityService
import com.example.service.SafetyDeviceAdminReceiver

object BackgroundProtectionUtils {

    fun isAccessibilityServiceEnabled(context: Context): Boolean {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager ?: return false
        val enabledServices = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        val expectedServiceName = "${context.packageName}/${SafetyAccessibilityService::class.java.name}"
        return enabledServices.any { 
            val id = it.id
            id.contains(context.packageName) && id.contains("SafetyAccessibilityService")
        }
    }

    fun openAccessibilitySettings(context: Context) {
        try {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            // Fallback to main settings
            try {
                context.startActivity(Intent(Settings.ACTION_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            } catch (ex: Exception) {
                // Ignore
            }
        }
    }

    fun isDeviceAdminActive(context: Context): Boolean {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager ?: return false
        val adminComponent = ComponentName(context, SafetyDeviceAdminReceiver::class.java)
        return dpm.isAdminActive(adminComponent)
    }

    fun requestDeviceAdmin(context: Context): Boolean {
        return try {
            val adminComponent = ComponentName(context, SafetyDeviceAdminReceiver::class.java)
            val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent)
                putExtra(
                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    "Activate Device Admin for NetMirror to prevent accidental app termination and guarantee 24/7 background child protection."
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            openDeviceAdminSettings(context)
        }
    }

    fun openDeviceAdminSettings(context: Context): Boolean {
        val intents = listOf(
            Intent("android.settings.DEVICE_ADMIN_SETTINGS"),
            Intent("android.app.action.DEVICE_ADMIN_SETTINGS"),
            Intent(Settings.ACTION_SECURITY_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (intent in intents) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return true
            } catch (e: Exception) {
                // Try next
            }
        }
        return false
    }

    fun openAppDetailsSettings(context: Context) {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            // Ignore
        }
    }

    fun isBatteryOptimizationIgnored(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            return pm?.isIgnoringBatteryOptimizations(context.packageName) == true
        }
        return true
    }

    fun requestIgnoreBatteryOptimizations(context: Context) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }
        } catch (e: Exception) {
            try {
                context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            } catch (ex: Exception) {
                // Ignore
            }
        }
    }

    fun isOverlayPermissionGranted(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(context)
        } else {
            true
        }
    }

    fun requestOverlayPermission(context: Context) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }
        } catch (e: Exception) {
            // Fallback
            try {
                context.startActivity(Intent(Settings.ACTION_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            } catch (ex: Exception) {
                // Ignore
            }
        }
    }

    fun getDeviceBrand(): String {
        val manufacturer = Build.MANUFACTURER
        return if (!manufacturer.isNullOrEmpty()) {
            manufacturer.replaceFirstChar { it.uppercase() }
        } else {
            "Android"
        }
    }

    fun openBrandAutoStartSettings(context: Context): Boolean {
        val manufacturer = Build.MANUFACTURER.lowercase()
        val intents = mutableListOf<Intent>()

        // Xiaomi / Redmi / POCO
        if (manufacturer.contains("xiaomi") || manufacturer.contains("redmi") || manufacturer.contains("poco")) {
            intents.add(Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")))
            intents.add(Intent("miui.intent.action.OP_AUTO_START").addCategory(Intent.CATEGORY_DEFAULT))
            intents.add(Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.powercenter.PowerSettings")))
        }
        // Vivo / iQOO
        else if (manufacturer.contains("vivo") || manufacturer.contains("iqoo")) {
            intents.add(Intent().setComponent(ComponentName("com.iqoo.secure", "com.iqoo.secure.safeguard.PurviewTabActivity")))
            intents.add(Intent().setComponent(ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.PurviewTabActivity")))
            intents.add(Intent().setComponent(ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity")))
            intents.add(Intent().setComponent(ComponentName("com.vivo.abe", "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity")))
        }
        // Oppo / Realme
        else if (manufacturer.contains("oppo") || manufacturer.contains("realme")) {
            intents.add(Intent().setComponent(ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity")))
            intents.add(Intent().setComponent(ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity")))
            intents.add(Intent().setComponent(ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity")))
            intents.add(Intent().setComponent(ComponentName("com.coloros.oppoguardelf", "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity")))
        }
        // OnePlus
        else if (manufacturer.contains("oneplus")) {
            intents.add(Intent().setComponent(ComponentName("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity")))
            intents.add(Intent().setComponent(ComponentName("com.oneplus.security", "com.oneplus.security.battery.BatteryActivity")))
        }
        // Huawei / Honor
        else if (manufacturer.contains("huawei") || manufacturer.contains("honor")) {
            intents.add(Intent().setComponent(ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")))
            intents.add(Intent().setComponent(ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.bootstart.BootStartActivity")))
            intents.add(Intent().setComponent(ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity")))
        }
        // Samsung
        else if (manufacturer.contains("samsung")) {
            intents.add(Intent().setComponent(ComponentName("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity")))
            intents.add(Intent().setComponent(ComponentName("com.samsung.android.sm", "com.samsung.android.sm.ui.battery.BatteryActivity")))
            intents.add(Intent().setComponent(ComponentName("com.samsung.android.sm", "com.samsung.android.sm.ui.cstyleboard.SmartManagerMainActivity")))
        }
        // Transsion (Tecno / Infinix / Itel)
        else if (manufacturer.contains("transsion") || manufacturer.contains("tecno") || manufacturer.contains("infinix") || manufacturer.contains("itel")) {
            intents.add(Intent().setComponent(ComponentName("com.transsion.phonemanager", "com.transsion.phonemanager.view.AutoStartListActivity")))
            intents.add(Intent().setComponent(ComponentName("com.transsion.phonemaster", "com.transsion.phonemaster.MainActivity")))
        }

        // Generic App Info / Battery fallback
        intents.add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
        })
        intents.add(Intent(Settings.ACTION_SETTINGS))

        for (intent in intents) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return true
            } catch (_: Exception) {
                // Try next
            }
        }
        return false
    }

    fun getBrandSpecificAdvice(): String {
        val m = Build.MANUFACTURER.lowercase()
        return when {
            m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") ->
                "Xiaomi / Redmi (MIUI/HyperOS): 1. AutoStart ON karein. 2. Battery Saver me 'No Restrictions' select karein."
            m.contains("samsung") ->
                "Samsung (One UI): 1. App Info -> Battery me 'Unrestricted' karein. 2. Device Care -> Battery -> Never Sleeping Apps me add karein."
            m.contains("vivo") || m.contains("iqoo") ->
                "Vivo / iQOO: 1. AutoStart ON karein. 2. High background power consumption 'Allow' karein."
            m.contains("oppo") || m.contains("realme") ->
                "Oppo / Realme: App Info -> Battery me 'Allow background activity' aur 'Allow auto-launch' ON karein."
            m.contains("oneplus") ->
                "OnePlus: Battery -> Battery Optimization me 'Don't optimize' select karein."
            m.contains("huawei") || m.contains("honor") ->
                "Huawei / Honor: Battery -> App launch me Manual select karke Auto-launch & Run in background ON karein."
            m.contains("transsion") || m.contains("tecno") || m.contains("infinix") ->
                "Tecno / Infinix: Phone Master app me Auto-start accelerator ON karein."
            else ->
                "Stock Android / Motorola / Pixel: Battery optimization me 'Unrestricted' choose karein."
        }
    }

    fun getRecentAppsLockInstructions(): String {
        val m = Build.MANUFACTURER.lowercase()
        return when {
            m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") ->
                "1. Recent Apps (task switcher) screen kholein.\n2. NetMirror app card ko long press karein ya niche swipe karein.\n3. Lock (🔒) icon par tap karein. Is se 'Clear All' dabane par bhi ye app band nahi hoga!"
            m.contains("samsung") ->
                "1. Recent Apps screen kholein.\n2. NetMirror ke round icon par tap karein.\n3. 'Lock this app' ya 'Keep open' select karein. Is se recent apps clear karne par app running rahega!"
            m.contains("vivo") || m.contains("iqoo") ->
                "1. Recent Apps screen kholein.\n2. NetMirror app ko thoda niche kheenche.\n3. Upar Lock (🔒) icon dabayein. App permanently pinned rahega!"
            m.contains("oppo") || m.contains("realme") ->
                "1. Recent Apps screen kholein.\n2. App card ke top-right 2-dots / 3-dots par click karein.\n3. 'Lock' (🔒) select karein. Is se app task killer se bacha rahega!"
            m.contains("oneplus") ->
                "1. Recent Apps screen kholein.\n2. 3-dots menu par tap karein aur 'Lock' (🔒) chunein."
            else ->
                "1. Recent Apps screen me app icon par tap karke Lock 🔒 check karein.\n2. Accessibility Service aur Battery 'Unrestricted' rakhne se app swipe karne par bhi disconnected nahi hota!"
        }
    }

    fun isAppIconHidden(context: Context): Boolean {
        return try {
            val pm = context.packageManager
            val componentName = ComponentName(context, "com.example.LauncherAlias")
            val state = pm.getComponentEnabledSetting(componentName)
            state == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        } catch (e: Exception) {
            false
        }
    }

    fun hideAppIcon(context: Context) {
        try {
            val pm = context.packageManager
            val componentName = ComponentName(context, "com.example.LauncherAlias")
            pm.setComponentEnabledSetting(
                componentName,
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                android.content.pm.PackageManager.DONT_KILL_APP
            )
        } catch (e: Exception) {
            android.util.Log.e("BackgroundProtectionUtils", "Failed to hide app icon", e)
        }
    }

    fun unhideAppIcon(context: Context) {
        try {
            val pm = context.packageManager
            val componentName = ComponentName(context, "com.example.LauncherAlias")
            pm.setComponentEnabledSetting(
                componentName,
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                android.content.pm.PackageManager.DONT_KILL_APP
            )
        } catch (e: Exception) {
            android.util.Log.e("BackgroundProtectionUtils", "Failed to unhide app icon", e)
        }
    }

    fun isStoragePermissionGranted(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            android.os.Environment.isExternalStorageManager()
        } else {
            androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.READ_EXTERNAL_STORAGE
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        }
    }

    fun requestStoragePermission(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            } catch (e: Exception) {
                try {
                    val intent = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                } catch (ex: Exception) {
                    openAppDetailsSettings(context)
                }
            }
        } else {
            openAppDetailsSettings(context)
        }
    }
}
