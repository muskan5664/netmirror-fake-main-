package com.example.sync

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat

/**
 * Stores explicit Child user opt-in preferences for Background SMS & Call Log P2P Sync
 * and locally cached authorized paired Parent IDs.
 *
 * Background sync is OFF by default until the Child user explicitly enables it and grants permissions.
 */
object BackgroundSyncPreferences {

    private const val PREFS_NAME = "parental_safety_bg_sync_prefs"
    private const val KEY_BG_SYNC_ENABLED = "bg_sms_call_sync_enabled"
    private const val KEY_AUTHORIZED_PARENT_IDS = "authorized_parent_ids"
    private const val KEY_LAST_SMS_SCAN_AT = "last_sms_scan_at"
    private const val KEY_LAST_CALL_SCAN_AT = "last_call_scan_at"

    fun isBackgroundSyncEnabled(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_BG_SYNC_ENABLED, false)
    }

    fun setBackgroundSyncEnabled(context: Context, enabled: Boolean) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_BG_SYNC_ENABLED, enabled).apply()
    }

    fun hasSmsPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context.applicationContext,
            Manifest.permission.READ_SMS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun hasReceiveSmsPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context.applicationContext,
            Manifest.permission.RECEIVE_SMS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun hasCallLogPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context.applicationContext,
            Manifest.permission.READ_CALL_LOG
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun saveAuthorizedParentIds(context: Context, parentIds: Collection<String>) {
        val cleaned = parentIds.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putStringSet(KEY_AUTHORIZED_PARENT_IDS, cleaned).apply()
    }

    fun getAuthorizedParentIds(context: Context): Set<String> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getStringSet(KEY_AUTHORIZED_PARENT_IDS, emptySet())
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            ?: emptySet()
    }

    fun recordSmsScanTime(context: Context, timestampMs: Long = System.currentTimeMillis()) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putLong(KEY_LAST_SMS_SCAN_AT, timestampMs).apply()
    }

    fun recordCallScanTime(context: Context, timestampMs: Long = System.currentTimeMillis()) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putLong(KEY_LAST_CALL_SCAN_AT, timestampMs).apply()
    }

    fun getLastScanAt(context: Context): Long {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return maxOf(
            prefs.getLong(KEY_LAST_SMS_SCAN_AT, 0L),
            prefs.getLong(KEY_LAST_CALL_SCAN_AT, 0L)
        )
    }
}
