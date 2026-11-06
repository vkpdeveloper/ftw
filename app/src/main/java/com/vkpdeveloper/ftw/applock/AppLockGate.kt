package com.vkpdeveloper.ftw.applock

import com.vkpdeveloper.ftw.config.AppLockConfig

/**
 * Pure rules for app lock. A locked app asks for a fingerprint or the device
 * PIN before it opens. Once unlocked it stays open while it is in front, and
 * for [GRACE_MILLIS] after the user leaves it. Screen off forgets every unlock.
 */
object AppLockGate {
    const val GRACE_MILLIS = 5 * 60_000L

    /**
     * Never locked, even if config.json lists them: locking these could shut
     * the user out of their phone or a call. FTW itself, the default dialer
     * and the Settings app found on the device are added at runtime.
     */
    val ALWAYS_OPEN = setOf(
        "android",
        "com.android.systemui",
        "com.android.settings",
        "com.android.phone",
        "com.android.server.telecom",
        "com.android.dialer",
        "com.google.android.dialer",
        "com.samsung.android.dialer",
        "com.samsung.android.incallui",
        "com.android.incallui",
    )

    fun needsUnlock(
        packageName: String,
        enabled: Boolean,
        locked: Set<String>,
        alwaysOpen: Set<String>,
        isOpen: Boolean,
    ): Boolean = enabled && packageName in locked && packageName !in alwaysOpen && !isOpen

    /** True when going from [current] to [incoming] unlocks something: App lock off, or an app taken off the list. */
    fun unlocks(current: AppLockConfig, incoming: AppLockConfig): Boolean =
        current.enabled && (!incoming.enabled || !incoming.packages.containsAll(current.packages))

    /**
     * The App lock settings a config.json or backup load leaves behind. A
     * file can't unlock anything on its own: a load that would keeps
     * [current], and the owner has to confirm the change. Loads that only
     * lock more apply. With no screen lock nothing is locked anyway.
     */
    fun afterLoad(current: AppLockConfig, incoming: AppLockConfig, hasScreenLock: Boolean): AppLockConfig =
        if (hasScreenLock && unlocks(current, incoming)) current else incoming
}

/**
 * Which locked apps are unlocked right now, and when each was left. Memory
 * only on purpose: if the process dies, every app locks again. Times come
 * from one monotonic clock (elapsedRealtime on device).
 */
class AppLockSessions {
    // Package to the moment it was left; null while it is still in front.
    private val leftAt = HashMap<String, Long?>()

    @Synchronized
    fun unlocked(packageName: String) {
        leftAt[packageName] = null
    }

    @Synchronized
    fun isOpen(packageName: String, now: Long, graceMillis: Long): Boolean {
        if (packageName !in leftAt) return false
        val left = leftAt[packageName] ?: return true
        return now - left < graceMillis
    }

    /**
     * [packageName] is in front. Every other unlocked app has been left, so
     * its grace starts now. Coming back within the grace puts the app in front
     * again; after it the unlock is gone.
     */
    @Synchronized
    fun foreground(packageName: String, now: Long, graceMillis: Long) {
        for (entry in leftAt.entries) {
            if (entry.key != packageName && entry.value == null) entry.setValue(now)
        }
        if (packageName !in leftAt) return
        if (isOpen(packageName, now, graceMillis)) leftAt[packageName] = null else leftAt.remove(packageName)
    }

    @Synchronized
    fun screenOff() {
        leftAt.clear()
    }
}
