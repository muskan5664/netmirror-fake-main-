package com.example.p2p

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.util.Log

/**
 * Immutable snapshot of real Android battery telemetry read from BatteryManager / ACTION_BATTERY_CHANGED.
 * Never persisted to Firestore — transmitted strictly over the authenticated WebRTC P2P DataChannel.
 */
data class BatterySnapshot(
    val batteryLevel: Int,
    val isCharging: Boolean,
    val chargingState: String,
    val plugType: String
) {
    fun hasSameReportedValues(other: BatterySnapshot?): Boolean {
        if (other == null) return false
        return batteryLevel == other.batteryLevel &&
            isCharging == other.isCharging &&
            chargingState == other.chargingState &&
            plugType == other.plugType
    }
}

/**
 * Monitors real Android battery percentage, charging status, and charging state on the Child device
 * using ACTION_BATTERY_CHANGED / ACTION_POWER_CONNECTED / ACTION_POWER_DISCONNECTED broadcasts
 * with BatteryManager fallback.
 *
 * Strictly deduplicates broadcasts so noisy voltage/temperature updates do not spam the WebRTC
 * DataChannel — callbacks fire ONLY when level, charging status, chargingState, or plugType changes.
 */
class ChildBatteryMonitor(context: Context) {

    companion object {
        private const val TAG = "ChildBatteryMonitor"

        const val STATE_CHARGING = "CHARGING"
        const val STATE_DISCHARGING = "DISCHARGING"
        const val STATE_FULL = "FULL"
        const val STATE_NOT_CHARGING = "NOT_CHARGING"
        const val STATE_UNKNOWN = "UNKNOWN"

        const val PLUG_AC = "AC"
        const val PLUG_USB = "USB"
        const val PLUG_WIRELESS = "WIRELESS"
        const val PLUG_NONE = "NONE"

        fun mapChargingState(status: Int): String = when (status) {
            BatteryManager.BATTERY_STATUS_CHARGING -> STATE_CHARGING
            BatteryManager.BATTERY_STATUS_DISCHARGING -> STATE_DISCHARGING
            BatteryManager.BATTERY_STATUS_FULL -> STATE_FULL
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> STATE_NOT_CHARGING
            else -> STATE_UNKNOWN
        }

        fun mapPlugType(plugged: Int): String = when {
            (plugged and BatteryManager.BATTERY_PLUGGED_AC) != 0 -> PLUG_AC
            (plugged and BatteryManager.BATTERY_PLUGGED_USB) != 0 -> PLUG_USB
            (plugged and BatteryManager.BATTERY_PLUGGED_WIRELESS) != 0 -> PLUG_WIRELESS
            else -> PLUG_NONE
        }

        fun parseBatteryIntent(intent: Intent?): BatterySnapshot? {
            if (intent == null) return null
            val rawLevel = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val rawScale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (rawLevel < 0 || rawScale <= 0) return null

            val percentage = ((rawLevel * 100f) / rawScale.toFloat()).toInt().coerceIn(0, 100)
            val statusInt = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
            val pluggedInt = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
            val chargingState = mapChargingState(statusInt)
            val plugType = mapPlugType(pluggedInt)
            val isCharging = statusInt == BatteryManager.BATTERY_STATUS_CHARGING ||
                (statusInt == BatteryManager.BATTERY_STATUS_FULL && pluggedInt != 0) ||
                (statusInt == BatteryManager.BATTERY_STATUS_UNKNOWN && pluggedInt != 0)

            return BatterySnapshot(
                batteryLevel = percentage,
                isCharging = isCharging,
                chargingState = chargingState,
                plugType = plugType
            )
        }

        fun readCurrentSnapshot(context: Context): BatterySnapshot {
            val appCtx = context.applicationContext
            try {
                val sticky = appCtx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val parsed = parseBatteryIntent(sticky)
                if (parsed != null) return parsed
            } catch (e: Exception) {
                Log.w(TAG, "Sticky battery read fallback: ${e.javaClass.simpleName}")
            }

            // Fallback to BatteryManager properties if sticky intent unavailable
            return try {
                val bm = appCtx.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                val cap = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
                val level = if (cap in 0..100) cap else -1
                val charging = bm?.isCharging ?: false
                BatterySnapshot(
                    batteryLevel = level,
                    isCharging = charging,
                    chargingState = if (charging) STATE_CHARGING else STATE_UNKNOWN,
                    plugType = PLUG_NONE
                )
            } catch (_: Exception) {
                BatterySnapshot(
                    batteryLevel = -1,
                    isCharging = false,
                    chargingState = STATE_UNKNOWN,
                    plugType = PLUG_NONE
                )
            }
        }
    }

    private val appContext = context.applicationContext
    private val lock = Any()

    @Volatile
    private var isStarted = false

    @Volatile
    private var lastReportedSnapshot: BatterySnapshot? = null

    @Volatile
    private var listener: ((BatterySnapshot) -> Unit)? = null

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val snapshot = when (intent?.action) {
                Intent.ACTION_BATTERY_CHANGED -> parseBatteryIntent(intent)
                Intent.ACTION_POWER_CONNECTED,
                Intent.ACTION_POWER_DISCONNECTED -> readCurrentSnapshot(appContext)
                else -> null
            } ?: return

            emitIfChanged(snapshot)
        }
    }

    fun getCurrentSnapshot(): BatterySnapshot {
        return readCurrentSnapshot(appContext)
    }

    fun recordDispatchedSnapshot(snapshot: BatterySnapshot) {
        synchronized(lock) {
            lastReportedSnapshot = snapshot
        }
    }

    fun start(onBatteryChanged: (BatterySnapshot) -> Unit) {
        synchronized(lock) {
            listener = onBatteryChanged
            if (isStarted) return
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_BATTERY_CHANGED)
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
            }
            try {
                val sticky = appContext.registerReceiver(batteryReceiver, filter)
                parseBatteryIntent(sticky)?.let { initial ->
                    if (lastReportedSnapshot == null) {
                        lastReportedSnapshot = initial
                    }
                }
                isStarted = true
            } catch (e: Exception) {
                Log.w(TAG, "Failed registering battery receiver: ${e.javaClass.simpleName}")
            }
        }
    }

    fun stop() {
        synchronized(lock) {
            listener = null
            if (!isStarted) return
            try {
                appContext.unregisterReceiver(batteryReceiver)
            } catch (_: Exception) {
            }
            isStarted = false
            lastReportedSnapshot = null
        }
    }

    internal fun emitIfChanged(snapshot: BatterySnapshot): Boolean {
        val cb: ((BatterySnapshot) -> Unit)?
        synchronized(lock) {
            if (snapshot.hasSameReportedValues(lastReportedSnapshot)) {
                return false
            }
            lastReportedSnapshot = snapshot
            cb = listener
        }
        cb?.invoke(snapshot)
        return true
    }
}
