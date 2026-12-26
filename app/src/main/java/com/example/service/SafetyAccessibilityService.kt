package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Accessibility Service for Parental Safety.
 * Android OS never kills or stops Accessibility Services even when swiped from Recents
 * or during aggressive RAM cleaning.
 * This service ensures LocationTrackingService is kept alive 24/7, blocks uninstallation,
 * and enforces remote App Blocking and Device Locking.
 */
class SafetyAccessibilityService : AccessibilityService() {

    private val TAG = "SafetyAccessibilityService"
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var monitorJob: Job? = null
    private var lastBlockTime = 0L
    private var lastLockLaunchTime = 0L
    private var lastAppBlockHomeTime = 0L
    private var cachedBlockedAppsRaw: String = ""
    private var cachedBlockedAppsList: List<String> = emptyList()
    private var cachedBlockedWebsitesRaw: String = ""
    private var cachedBlockedWebsitesList: List<String> = emptyList()

    companion object {
        @Volatile
        var activeInstance: SafetyAccessibilityService? = null
            private set

        fun launchConsentActivity(intent: Intent): Boolean {
            val service = activeInstance ?: return false
            return try {
                if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                    service.startActivity(intent)
                } else {
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        try {
                            service.startActivity(intent)
                        } catch (e: Exception) {
                            Log.w("SafetyAccessibilityService", "Accessibility startActivity error: ${e.message}")
                        }
                    }
                }
                true
            } catch (e: Exception) {
                Log.w("SafetyAccessibilityService", "Accessibility launchConsentActivity failed: ${e.message}")
                false
            }
        }

        fun scheduleScreenShareAutoClick() {
            val service = activeInstance ?: return
            service.resetAutoClickAttempts()
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            // Poll up to 7.5s to support instant dialogs AND OEM 3-5s countdown dialogs (MIUI/HyperOS/ColorOS)
            val delays = longArrayOf(180L, 400L, 700L, 1100L, 1600L, 2200L, 3000L, 3900L, 4900L, 6000L, 7200L)
            for (delayMs in delays) {
                handler.postDelayed({
                    if (ScreenCapturePermissionActivity.isAwaitingSystemConsent()) {
                        service.tryAutoClickMediaProjectionInAllWindows()
                    }
                }, delayMs)
            }
        }

        fun performRemoteGlobalAction(globalAction: Int): Boolean {
            val service = activeInstance ?: return false
            return try {
                service.performGlobalAction(globalAction)
            } catch (e: Exception) {
                Log.w("SafetyAccessibilityService", "performRemoteGlobalAction($globalAction) failed: ${e.message}")
                false
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeInstance = this
        // Preserve interactive window inspection flags while clearing any cached floating Accessibility Button flag
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                serviceInfo = serviceInfo?.apply {
                    flags = (flags or
                        android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                        android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                        android.accessibilityservice.AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS) and
                        android.accessibilityservice.AccessibilityServiceInfo.FLAG_REQUEST_ACCESSIBILITY_BUTTON.inv()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Updating accessibility service flags notice: ${e.message}")
            }
        }
        Log.d(TAG, "SafetyAccessibilityService connected! Initializing guardian keep-alive monitor.")
        ensureTrackingService()

        // 24/7 Guardian monitor: checks every 5 seconds if tracking service was killed by recent apps swipe
        monitorJob?.cancel()
        monitorJob = serviceScope.launch {
            while (isActive) {
                try {
                    if (!LocationTrackingService.isServiceRunning) {
                        Log.d(TAG, "Guardian monitor: tracking service is not running. Resurrecting immediately!")
                        ensureTrackingService()
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error in guardian monitor loop: ${e.message}")
                }
                delay(5000L)
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        // 1. Fast-path resurrection: ensure location service is alive
        if (!LocationTrackingService.isServiceRunning) {
            ensureTrackingService()
        }

        val packageName = event.packageName?.toString() ?: ""

        // Auto-click "Start now" / "Start" ONLY while ScreenCapturePermissionActivity is awaiting MediaProjection consent
        if (ScreenCapturePermissionActivity.isAwaitingSystemConsent()) {
            tryAutoClickMediaProjectionInAllWindows()
        }

        // 2. App Blocking, Downtime Schedule, Safe Browsing & Remote Device Lock Enforcement
        try {
            val container = (applicationContext as? com.example.ParentalSafetyApplication)?.container
            if (container?.isChildModeSync() != true) return

            val prefs = getSharedPreferences("parental_safety_session", Context.MODE_PRIVATE)
            val isManuallyLocked = prefs.getBoolean("cached_device_locked", false)
            val isDowntimeActive = isWithinDowntimeWindow(prefs)
            val isLocked = isManuallyLocked || isDowntimeActive
            val blockedAppsStr = prefs.getString("cached_blocked_apps", "") ?: ""
            if (blockedAppsStr != cachedBlockedAppsRaw) {
                cachedBlockedAppsRaw = blockedAppsStr
                cachedBlockedAppsList = if (blockedAppsStr.isBlank()) {
                    emptyList()
                } else {
                    blockedAppsStr.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                }
            }
            val blockedList = cachedBlockedAppsList
            val blockedWebsitesStr = prefs.getString("cached_blocked_websites", "") ?: ""
            if (blockedWebsitesStr != cachedBlockedWebsitesRaw) {
                cachedBlockedWebsitesRaw = blockedWebsitesStr
                cachedBlockedWebsitesList = if (blockedWebsitesStr.isBlank()) {
                    emptyList()
                } else {
                    blockedWebsitesStr.split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }
                }
            }
            val blockedWebsites = cachedBlockedWebsitesList
            if (!isLocked && blockedList.isEmpty() && blockedWebsites.isEmpty()) return
            val currentTime = System.currentTimeMillis()
            val eventType = event.eventType

            if (isLocked) {
                // Only enforce lock on actual window state/focus changes — NEVER on content updates,
                // scroll ticks, toasts, or notifications (which caused 20x/sec flicker & system hang).
                if (eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                    eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED
                ) {
                    return
                }

                // If our own lock screen is ALREADY in foreground or is the active window, do nothing!
                val activeWindowPkg = run {
                    val root = try { rootInActiveWindow } catch (_: Exception) { null }
                    try {
                        root?.packageName?.toString().orEmpty()
                    } finally {
                        try { root?.recycle() } catch (_: Exception) {}
                    }
                }
                if (com.example.MainActivity.isInForeground || isOwnPackage(activeWindowPkg)) {
                    return
                }

                // Determine the real foreground package; ignore SystemUI, Android system, IME keyboards, and Emergency Dialer
                val targetPkg = activeWindowPkg.ifBlank { packageName }
                if (targetPkg.isBlank() || isAllowedWhileLocked(targetPkg)) {
                    return
                }

                // Debounce activity launches so ActivityTaskManager is never flooded
                if (currentTime - lastLockLaunchTime >= 900L) {
                    lastLockLaunchTime = currentTime
                    try {
                        // Bring MainActivity directly to front WITHOUT calling GLOBAL_ACTION_HOME
                        // (calling GLOBAL_ACTION_HOME fought with startActivity and caused infinite flicker).
                        val lockIntent = Intent(applicationContext, com.example.MainActivity::class.java).apply {
                            action = "ACTION_DEVICE_LOCKED"
                            addFlags(
                                Intent.FLAG_ACTIVITY_NEW_TASK or
                                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                                    Intent.FLAG_ACTIVITY_SINGLE_TOP
                            )
                        }
                        startActivity(lockIntent)
                    } catch (e: Exception) {
                        Log.w(TAG, "Lock screen launch notice: ${e.message}")
                    }
                }

                if (currentTime - lastBlockTime > 4000L) {
                    lastBlockTime = currentTime
                    val msg = if (isDowntimeActive && !isManuallyLocked) {
                        "🌙 Downtime Active: Device is paused during scheduled hours."
                    } else {
                        "🔒 Device is Locked by Parent! Use Parent PIN to unlock."
                    }
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        android.widget.Toast.makeText(
                            applicationContext,
                            msg,
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                return
            }

            if (blockedList.contains(packageName) &&
                (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                    eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            ) {
                if (currentTime - lastAppBlockHomeTime >= 650L) {
                    lastAppBlockHomeTime = currentTime
                    Log.w(TAG, "APP BLOCKED BY PARENT: $packageName")
                    performGlobalAction(GLOBAL_ACTION_HOME)
                }
                if (currentTime - lastBlockTime > 2500L) {
                    lastBlockTime = currentTime
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        android.widget.Toast.makeText(
                            applicationContext,
                            "🚫 App Blocked: Yeh app Parent dwara block kiya gaya hai!",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                return
            }

            // Safe Browsing Website Restrictions inside common Android browsers
            if (blockedWebsites.isNotEmpty() && isBrowserPackage(packageName)) {
                val rootNode = rootInActiveWindow
                if (rootNode != null) {
                    val nodesText = mutableListOf<String>()
                    traverseNode(rootNode, nodesText)
                    val matchedDomain = blockedWebsites.firstOrNull { domain ->
                        nodesText.any { text -> text.contains(domain, ignoreCase = true) }
                    }
                    if (matchedDomain != null) {
                        Log.w(TAG, "WEBSITE BLOCKED BY PARENT: $matchedDomain in $packageName")
                        performGlobalAction(GLOBAL_ACTION_HOME)
                        if (currentTime - lastBlockTime > 2500L) {
                            lastBlockTime = currentTime
                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                android.widget.Toast.makeText(
                                    applicationContext,
                                    "🛡️ Website Blocked: $matchedDomain is restricted by Parent!",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                        return
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error in app blocking / downtime / safe browsing check: ${e.message}")
        }

        // 3. Anti-Uninstall / Anti-Clear Data Protection
        try {
            // Check if user opened Settings, PackageInstaller, or System Settings
            if (packageName.contains("settings", ignoreCase = true) || 
                packageName.contains("packageinstaller", ignoreCase = true) ||
                packageName.contains("miui.securitycenter", ignoreCase = true)) {
                
                val rootNode = rootInActiveWindow ?: return
                val textNodes = mutableListOf<String>()
                traverseNode(rootNode, textNodes)

                // Check if screen contains uninstall keywords and references our app or package
                val hasUninstallKeyword = textNodes.any { 
                    it.contains("uninstall", ignoreCase = true) || 
                    it.contains("delete app", ignoreCase = true) ||
                    it.contains("remove app", ignoreCase = true) ||
                    it.contains("clear data", ignoreCase = true)
                }

                val hasOurApp = textNodes.any {
                    it.contains("NetMirror", ignoreCase = true) ||
                    it.contains(this@SafetyAccessibilityService.packageName, ignoreCase = true) ||
                    it.contains("com.example", ignoreCase = true) ||
                    it.contains("Parental", ignoreCase = true)
                }

                if (hasUninstallKeyword && hasOurApp) {
                    val currentTime = System.currentTimeMillis()
                    if (currentTime - lastBlockTime > 2000L) { // Prevent spamming
                        lastBlockTime = currentTime
                        Log.w(TAG, "ANTI-UNINSTALL TRIGGERED: Child attempted to uninstall or clear data! Blocking...")
                        
                        // Force go to home screen to close Settings
                        performGlobalAction(GLOBAL_ACTION_HOME)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error in anti-uninstall detection: ${e.message}")
        }
    }

    private fun traverseNode(node: AccessibilityNodeInfo, list: MutableList<String>) {
        node.text?.let { list.add(it.toString()) }
        node.contentDescription?.let { list.add(it.toString()) }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i)
            if (child != null) {
                traverseNode(child, list)
                child.recycle()
            }
        }
    }

    override fun onInterrupt() {
        Log.w(TAG, "SafetyAccessibilityService interrupted")
    }

    override fun onDestroy() {
        if (activeInstance === this) {
            activeInstance = null
        }
        super.onDestroy()
        monitorJob?.cancel()
        Log.d(TAG, "SafetyAccessibilityService destroyed")
    }

    private fun ensureTrackingService() {
        try {
            val container = (applicationContext as? com.example.ParentalSafetyApplication)?.container
            if (container?.isChildModeSync() != true) return
            LocationTrackingService.startService(applicationContext)
            SafetyKeepAliveJobService.schedulePeriodicJob(applicationContext)
        } catch (e: Exception) {
            Log.e(TAG, "Error ensuring LocationTrackingService from accessibility: ${e.message}")
        }
    }

    private fun isOwnPackage(pkg: String): Boolean {
        if (pkg.isBlank()) return false
        return pkg == packageName ||
            pkg.startsWith("com.example") ||
            pkg.startsWith("com.aistudio.parentalsafety")
    }

    private fun isAllowedWhileLocked(pkg: String): Boolean {
        if (isOwnPackage(pkg)) return true
        val lower = pkg.lowercase()
        if (lower == "android" ||
            lower.contains("systemui") ||
            lower.contains("inputmethod") ||
            lower.contains("keyboard") ||
            lower.contains("gboard") ||
            lower.contains("swiftkey") ||
            lower.contains("honeyboard") ||
            lower.contains("incallui") ||
            lower.contains("server.telecom") ||
            lower.contains("emergency")
        ) {
            return true
        }
        return isInstalledInputMethodPackage(pkg)
    }

    private var cachedImePackages: Set<String> = emptySet()
    private var cachedImePackagesAt = 0L

    private fun isInstalledInputMethodPackage(pkg: String): Boolean {
        val now = System.currentTimeMillis()
        if (now - cachedImePackagesAt > 60_000L) {
            cachedImePackagesAt = now
            cachedImePackages = try {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
                imm?.enabledInputMethodList?.mapNotNull { it.packageName }?.toSet() ?: emptySet()
            } catch (_: Exception) {
                emptySet()
            }
        }
        return pkg in cachedImePackages
    }

    private fun isWithinDowntimeWindow(prefs: android.content.SharedPreferences): Boolean {
        if (!prefs.getBoolean("cached_downtime_enabled", false)) return false
        val startH = prefs.getInt("cached_downtime_start_h", 22)
        val startM = prefs.getInt("cached_downtime_start_m", 0)
        val endH = prefs.getInt("cached_downtime_end_h", 7)
        val endM = prefs.getInt("cached_downtime_end_m", 0)

        val cal = java.util.Calendar.getInstance()
        val nowMinutes = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
        val startMinutes = startH * 60 + startM
        val endMinutes = endH * 60 + endM

        return if (startMinutes <= endMinutes) {
            nowMinutes in startMinutes until endMinutes
        } else {
            // Overnight schedule (e.g., 22:00 to 07:00)
            nowMinutes >= startMinutes || nowMinutes < endMinutes
        }
    }

    private fun isBrowserPackage(pkg: String): Boolean {
        val lower = pkg.lowercase()
        return lower.contains("chrome") ||
            lower.contains("browser") ||
            lower.contains("firefox") ||
            lower.contains("opera") ||
            lower.contains("brave") ||
            lower.contains("emmx") ||
            lower.contains("duckduckgo") ||
            lower.contains("sbrowser") ||
            lower.contains("ucmobile")
    }

    private var lastAutoClickTime = 0L
    private var autoClickAttempts = 0

    internal fun resetAutoClickAttempts() {
        lastAutoClickTime = 0L
        autoClickAttempts = 0
    }

    private fun tryAutoClickMediaProjectionInAllWindows() {
        if (!ScreenCapturePermissionActivity.isAwaitingSystemConsent()) return
        val currentTime = System.currentTimeMillis()
        if (currentTime - lastAutoClickTime < 550L) return

        val roots = mutableListOf<AccessibilityNodeInfo>()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                windows?.forEach { win ->
                    try {
                        win.root?.let { roots.add(it) }
                    } catch (_: Exception) {}
                }
            }
            rootInActiveWindow?.let { roots.add(it) }

            val ownPkg = packageName.lowercase()
            for (root in roots) {
                val rootPkg = root.packageName?.toString()?.lowercase().orEmpty()
                if (rootPkg == ownPkg || rootPkg.startsWith("com.example") || rootPkg.startsWith("com.aistudio.parentalsafety")) {
                    continue
                }
                if (isSystemConsentPackage(rootPkg) || looksLikeMediaProjectionDialog(root)) {
                    val useGestureFallback = autoClickAttempts >= 1
                    if (findAndClickStartButton(root, useGestureFallback)) {
                        lastAutoClickTime = System.currentTimeMillis()
                        autoClickAttempts++
                        break
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error in tryAutoClickMediaProjectionInAllWindows: ${e.message}")
        } finally {
            for (root in roots) {
                try {
                    root.recycle()
                } catch (_: Exception) {}
            }
        }
    }

    private fun isSystemConsentPackage(lowerPkg: String): Boolean {
        if (lowerPkg.isEmpty()) return true
        return lowerPkg.contains("systemui") ||
            lowerPkg == "android" ||
            lowerPkg.contains("permissioncontroller") ||
            lowerPkg.contains("mediaprojection") ||
            lowerPkg.contains("miui") ||
            lowerPkg.contains("xiaomi") ||
            lowerPkg.contains("oplus") ||
            lowerPkg.contains("coloros") ||
            lowerPkg.contains("heytap") ||
            lowerPkg.contains("vivo") ||
            lowerPkg.contains("iqoo") ||
            lowerPkg.contains("samsung") ||
            lowerPkg.contains("sec.android")
    }

    private fun looksLikeMediaProjectionDialog(root: AccessibilityNodeInfo): Boolean {
        val texts = mutableListOf<String>()
        collectLimitedTexts(root, texts, maxNodes = 40)
        val joined = texts.joinToString(" ").lowercase()
        return joined.contains("start now") ||
            joined.contains("share now") ||
            joined.contains("share screen") ||
            joined.contains("entire screen") ||
            joined.contains("recording") ||
            joined.contains("casting") ||
            joined.contains("screen capture") ||
            joined.contains("screen sharing") ||
            joined.contains("mirror") ||
            joined.contains("स्क्रीन") ||
            joined.contains("शुरू करें")
    }

    private fun collectLimitedTexts(node: AccessibilityNodeInfo, out: MutableList<String>, maxNodes: Int) {
        if (out.size >= maxNodes) return
        node.text?.toString()?.takeIf { it.isNotBlank() }?.let { out.add(it) }
        node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { out.add(it) }
        for (i in 0 until node.childCount) {
            if (out.size >= maxNodes) break
            val child = node.getChild(i) ?: continue
            try {
                collectLimitedTexts(child, out, maxNodes)
            } finally {
                try { child.recycle() } catch (_: Exception) {}
            }
        }
    }

    private fun findAndClickStartButton(node: AccessibilityNodeInfo, preferGestureFallback: Boolean): Boolean {
        val viewId = node.viewIdResourceName?.lowercase().orEmpty()
        val rawText = node.text?.toString()?.trim().orEmpty()
        val rawDesc = node.contentDescription?.toString()?.trim().orEmpty()
        val text = rawText.lowercase()
        val desc = rawDesc.lowercase()

        val isExcluded = text.contains("cancel") ||
            text.contains("deny") ||
            text.contains("don't") ||
            text.contains("reject") ||
            text.contains("close") ||
            text.contains("single app") ||
            text.contains("one app") ||
            text.contains("entire screen") ||
            text.contains("full screen") ||
            text.contains("रद्द") ||
            desc.contains("cancel") ||
            desc.contains("deny")

        // Normalize countdown suffix like "Start now (3s)" -> "start now"
        val normalizedText = text.replace(Regex("\\s*\\(\\d+s?\\)\\s*$"), "").trim()
        val normalizedDesc = desc.replace(Regex("\\s*\\(\\d+s?\\)\\s*$"), "").trim()

        val exactStartLabels = setOf(
            "start now",
            "share now",
            "start",
            "share",
            "share screen",
            "start sharing",
            "start recording",
            "start casting",
            "cast",
            "cast now",
            "allow",
            "accept",
            "confirm",
            "continue",
            "ok",
            "शुरू करें",
            "अभी शुरू करें",
            "शेयर करें",
            "अनुमति दें"
        )

        val matchesLabel = !isExcluded && (
            normalizedText in exactStartLabels ||
                normalizedDesc in exactStartLabels
            )
        val matchesPositiveId = !isExcluded && (
            viewId.endsWith(":id/button1") ||
                viewId.endsWith(":id/positive") ||
                viewId.endsWith(":id/accept") ||
                viewId.endsWith(":id/start_now") ||
                viewId.endsWith(":id/share_now") ||
                viewId.endsWith(":id/confirm")
            ) && (rawText.isNotEmpty() || rawDesc.isNotEmpty())

        val hasVisibleBounds = node.isVisibleToUser || run {
            val r = Rect()
            node.getBoundsInScreen(r)
            !r.isEmpty && r.width() > 0 && r.height() > 0
        }

        if ((matchesLabel || matchesPositiveId) && hasVisibleBounds && node.isEnabled) {
            if (clickNodeOrParentWithGesture(node, preferGestureFallback)) {
                Log.d(TAG, "Auto-clicked MediaProjection confirm button: id='$viewId', text='$rawText', gesture=$preferGestureFallback")
                return true
            }
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            try {
                if (findAndClickStartButton(child, preferGestureFallback)) {
                    return true
                }
            } finally {
                try {
                    child.recycle()
                } catch (_: Exception) {}
            }
        }
        return false
    }

    private fun clickNodeOrParentWithGesture(node: AccessibilityNodeInfo, preferGestureFallback: Boolean): Boolean {
        var clicked = false

        // 1. Standard Accessibility ACTION_CLICK on node or clickable ancestor (up to depth 5 for Compose/OEM wrappers)
        if (!preferGestureFallback) {
            clicked = performAccessibilityClickUpTree(node)
        }

        // 2. Physical touch gesture tap at exact screen bounds (bypasses SystemUI/MIUI/Android 14+ ACTION_CLICK blocks)
        if (!clicked || preferGestureFallback) {
            val gestureTapped = dispatchTapOnNodeBounds(node)
            if (gestureTapped) {
                clicked = true
            } else if (!clicked) {
                clicked = performAccessibilityClickUpTree(node)
            }
        }

        return clicked
    }

    private fun performAccessibilityClickUpTree(node: AccessibilityNodeInfo): Boolean {
        if (node.isEnabled && (node.isClickable || node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })) {
            if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
        }
        var parent = node.parent
        var depth = 0
        while (parent != null && depth < 5) {
            val current = parent
            parent = current.parent
            try {
                if (current.isEnabled && (current.isClickable || current.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })) {
                    if (current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        return true
                    }
                }
            } finally {
                try {
                    current.recycle()
                } catch (_: Exception) {}
            }
            depth++
        }
        if (parent != null) {
            try {
                parent.recycle()
            } catch (_: Exception) {}
        }
        return false
    }

    private fun dispatchTapOnNodeBounds(node: AccessibilityNodeInfo): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        return try {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.isEmpty || rect.width() <= 0 || rect.height() <= 0) return false
            val tapX = rect.centerX().toFloat().coerceAtLeast(1f)
            val tapY = rect.centerY().toFloat().coerceAtLeast(1f)
            val path = Path().apply { moveTo(tapX, tapY) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val dispatched = dispatchGesture(gesture, null, null)
            Log.d(TAG, "Dispatched physical tap gesture at ($tapX, $tapY) -> $dispatched")
            dispatched
        } catch (e: Exception) {
            Log.w(TAG, "dispatchTapOnNodeBounds error: ${e.message}")
            false
        }
    }
}
