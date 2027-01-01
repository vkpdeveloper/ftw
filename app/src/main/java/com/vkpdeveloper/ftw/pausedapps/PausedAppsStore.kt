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
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("paused_apps", Context.MODE_PRIVATE)

    var packages: Set<String>
        get() = prefs.getStringSet(KEY_PACKAGES, emptySet()).orEmpty().toSet()
        set(value) = prefs.edit { putStringSet(KEY_PACKAGES, value.toSet()) }

    /**
     * Settings that loosen the pause (shorter wait, longer open time) take
     * effect only after the current wait has passed, and only while a timer
     * is running. Otherwise the pause is one tap away from being undone in the
     * moment it is meant to hold. Tightening applies immediately, and so does
     * loosening when nothing is in flight. Unpausing always waits.
     */
    var waitMinutes: Int
        get() = prefs.getInt(KEY_WAIT_MINUTES, PausedAppGate.DEFAULT_WAIT_MINUTES)
        set(value) = prefs.edit { putInt(KEY_WAIT_MINUTES, value.coerceIn(PausedAppGate.MIN_WAIT_MINUTES, PausedAppGate.MAX_WAIT_MINUTES)) }

    var openMinutes: Int
        get() = prefs.getInt(KEY_OPEN_MINUTES, PausedAppGate.DEFAULT_OPEN_MINUTES)
        set(value) = prefs.edit { putInt(KEY_OPEN_MINUTES, value.coerceIn(PausedAppGate.MIN_OPEN_MINUTES, PausedAppGate.MAX_OPEN_MINUTES)) }

    val waitMillis: Long get() = PausedAppGate.waitMillis(waitMinutes)
    val openMillis: Long get() = PausedAppGate.openMillis(openMinutes)

    /** Profiles other than Personal pause their own list instead. */
    fun isPaused(packageName: String): Boolean =
        com.vkpdeveloper.ftw.profiles.ProfileStore.pausedApps(appContext)?.contains(packageName) ?: (packageName in packages)

    fun pause(packageName: String) {
        applyDueChanges()
        packages = packages + packageName
        prefs.edit { remove(unpauseKey(packageName)) }
    }

    /** Asks for the app to leave the list once the wait has passed. */
    fun requestUnpause(packageName: String, now: Long = System.currentTimeMillis()) {
        applyDueChanges(now)
        if (packageName !in packages) return
        prefs.edit { putLong(unpauseKey(packageName), now) }
    }

    fun cancelUnpause(packageName: String) {
        prefs.edit { remove(unpauseKey(packageName)) }
    }

    /** Millis until the app leaves the list, or null when no unpause is pending. */
    fun unpauseRemaining(packageName: String, now: Long = System.currentTimeMillis()): Long? {
        val at = prefs.getLong(unpauseKey(packageName), 0L).takeIf { it > 0L } ?: return null
        return PausedAppGate.unpauseRemaining(at, waitMillis, now)
    }

    /** True while any paused app has an open request or an unpause in flight. */
    fun hasTimerRunning(now: Long = System.currentTimeMillis()): Boolean =
        packages.any { pkg ->
            state(pkg, now) !is PausedAppGate.State.Locked || prefs.getLong(unpauseKey(pkg), 0L) > 0L
        }

    /** True while time alone will change something here. A pending setting can outlast the timer that held it back. */
    fun hasChangeAhead(now: Long = System.currentTimeMillis()): Boolean =
        pendingWaitMinutes() != null || pendingOpenMinutes() != null || hasTimerRunning(now)

    /** Sets the wait. Shortening it while a timer runs is itself a change that waits. */
    fun requestWaitMinutes(minutes: Int, now: Long = System.currentTimeMillis()) {
        applyDueChanges(now)
        if (PausedAppGate.waitChangeIsImmediate(current = waitMinutes, requested = minutes, timerRunning = hasTimerRunning(now))) {
            waitMinutes = minutes
            prefs.edit { remove(KEY_PENDING_WAIT).remove(KEY_PENDING_WAIT_AT) }
        } else {
            prefs.edit { putInt(KEY_PENDING_WAIT, minutes).putLong(KEY_PENDING_WAIT_AT, now) }
        }
    }

    /** Sets the open time. Lengthening it while a timer runs is itself a change that waits. */
    fun requestOpenMinutes(minutes: Int, now: Long = System.currentTimeMillis()) {
        applyDueChanges(now)
        if (PausedAppGate.openChangeIsImmediate(current = openMinutes, requested = minutes, timerRunning = hasTimerRunning(now))) {
            openMinutes = minutes
            prefs.edit { remove(KEY_PENDING_OPEN).remove(KEY_PENDING_OPEN_AT) }
        } else {
            prefs.edit { putInt(KEY_PENDING_OPEN, minutes).putLong(KEY_PENDING_OPEN_AT, now) }
        }
    }

    fun pendingWaitMinutes(): Int? = prefs.getInt(KEY_PENDING_WAIT, 0).takeIf { it > 0 }
    fun pendingOpenMinutes(): Int? = prefs.getInt(KEY_PENDING_OPEN, 0).takeIf { it > 0 }

    /** Applies every loosening change whose wait has passed. Cheap; call before reads. */
    fun applyDueChanges(now: Long = System.currentTimeMillis()) {
        val wait = waitMillis
        // Runs on every app launch: skip opening an editor when nothing is due.
        if (!hasDueChange(now, wait)) return
        prefs.edit {
            val pendingWaitAt = prefs.getLong(KEY_PENDING_WAIT_AT, 0L)
            if (pendingWaitAt > 0L && now >= pendingWaitAt + wait) {
                putInt(KEY_WAIT_MINUTES, prefs.getInt(KEY_PENDING_WAIT, PausedAppGate.DEFAULT_WAIT_MINUTES))
                remove(KEY_PENDING_WAIT).remove(KEY_PENDING_WAIT_AT)
            }
            val pendingOpenAt = prefs.getLong(KEY_PENDING_OPEN_AT, 0L)
            if (pendingOpenAt > 0L && now >= pendingOpenAt + wait) {
                putInt(KEY_OPEN_MINUTES, prefs.getInt(KEY_PENDING_OPEN, PausedAppGate.DEFAULT_OPEN_MINUTES))
                remove(KEY_PENDING_OPEN).remove(KEY_PENDING_OPEN_AT)
            }
            val remaining = packages.toMutableSet()
            for (pkg in packages) {
                val at = prefs.getLong(unpauseKey(pkg), 0L)
                if (at > 0L && now >= at + wait) {
                    remaining -= pkg
                    remove(unpauseKey(pkg)).remove(requestKey(pkg))
                }
            }
            if (remaining.size != packages.size) putStringSet(KEY_PACKAGES, remaining)
        }
    }

    private fun hasDueChange(now: Long, wait: Long): Boolean {
        fun due(at: Long) = at > 0L && now >= at + wait
        return due(prefs.getLong(KEY_PENDING_WAIT_AT, 0L)) ||
            due(prefs.getLong(KEY_PENDING_OPEN_AT, 0L)) ||
            packages.any { due(prefs.getLong(unpauseKey(it), 0L)) }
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
    fun isAllowed(packageName: String, now: Long = System.currentTimeMillis()): Boolean {
        applyDueChanges(now)
        return !isPaused(packageName) || state(packageName, now) is PausedAppGate.State.Unlocked
    }

    fun registerListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.registerOnSharedPreferenceChangeListener(listener)

    fun unregisterListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.unregisterOnSharedPreferenceChangeListener(listener)

    private fun requestKey(packageName: String) = "$KEY_REQUEST_PREFIX$packageName"
    private fun unpauseKey(packageName: String) = "$KEY_UNPAUSE_PREFIX$packageName"

    private companion object {
        const val KEY_PACKAGES = "packages"
        const val KEY_WAIT_MINUTES = "wait_minutes"
        const val KEY_OPEN_MINUTES = "open_minutes"
        const val KEY_REQUEST_PREFIX = "requested_at:"
        const val KEY_UNPAUSE_PREFIX = "unpause_at:"
        const val KEY_PENDING_WAIT = "pending_wait_minutes"
        const val KEY_PENDING_WAIT_AT = "pending_wait_at"
        const val KEY_PENDING_OPEN = "pending_open_minutes"
        const val KEY_PENDING_OPEN_AT = "pending_open_at"
    }
}
