package com.vkpdeveloper.ftw.pausedapps

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * Paused app list plus the per-app request timestamps. Lives in its own prefs
 * file so the accessibility service can read it cheaply on every window
 * change without touching the main [com.vkpdeveloper.ftw.data.Prefs].
 */
class PausedAppsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("paused_apps", Context.MODE_PRIVATE)

    var packages: Set<String>
        get() = prefs.getStringSet(KEY_PACKAGES, emptySet()).orEmpty().toSet()
        set(value) = prefs.edit { putStringSet(KEY_PACKAGES, value.toSet()) }

    var waitMinutes: Int
        get() = prefs.getInt(KEY_WAIT_MINUTES, PausedAppGate.DEFAULT_WAIT_MINUTES)
        set(value) = prefs.edit { putInt(KEY_WAIT_MINUTES, value.coerceIn(PausedAppGate.MIN_WAIT_MINUTES, PausedAppGate.MAX_WAIT_MINUTES)) }

    var openMinutes: Int
        get() = prefs.getInt(KEY_OPEN_MINUTES, PausedAppGate.DEFAULT_OPEN_MINUTES)
        set(value) = prefs.edit { putInt(KEY_OPEN_MINUTES, value.coerceIn(PausedAppGate.MIN_OPEN_MINUTES, PausedAppGate.MAX_OPEN_MINUTES)) }

    val waitMillis: Long get() = PausedAppGate.waitMillis(waitMinutes)
    val openMillis: Long get() = PausedAppGate.openMillis(openMinutes)

    fun isPaused(packageName: String): Boolean = packageName in packages

    fun setPaused(packageName: String, paused: Boolean) {
        packages = if (paused) packages + packageName else packages - packageName
        if (!paused) clearRequest(packageName)
    }

    fun requestedAt(packageName: String): Long? =
        prefs.getLong(requestKey(packageName), 0L).takeIf { it > 0L }

    fun state(packageName: String, now: Long = System.currentTimeMillis()): PausedAppGate.State =
        PausedAppGate.state(requestedAt(packageName), waitMillis, openMillis, now)

    /** Starts the pause. A no-op while a request is already waiting or unlocked. */
    fun request(packageName: String, now: Long = System.currentTimeMillis()) {
        if (state(packageName, now) !is PausedAppGate.State.Locked) return
        prefs.edit { putLong(requestKey(packageName), now) }
    }

    fun clearRequest(packageName: String) {
        prefs.edit { remove(requestKey(packageName)) }
    }

    /** True when a paused app may be in the foreground right now. */
    fun isAllowed(packageName: String, now: Long = System.currentTimeMillis()): Boolean =
        !isPaused(packageName) || state(packageName, now) is PausedAppGate.State.Unlocked

    fun registerListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.registerOnSharedPreferenceChangeListener(listener)

    fun unregisterListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.unregisterOnSharedPreferenceChangeListener(listener)

    private fun requestKey(packageName: String) = "$KEY_REQUEST_PREFIX$packageName"

    private companion object {
        const val KEY_PACKAGES = "packages"
        const val KEY_WAIT_MINUTES = "wait_minutes"
        const val KEY_OPEN_MINUTES = "open_minutes"
        const val KEY_REQUEST_PREFIX = "requested_at:"
    }
}
