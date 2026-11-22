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

    /**
     * The App lock settings a config.json or backup load would change to, or
     * null when it changes nothing. A load never applies these itself, in
     * either direction: they wait for the owner's fingerprint through
     * [AppLockChanges]. A file from before App lock ([incoming] null)
     * changes nothing.
     */
    fun changedBy(current: AppLockConfig, incoming: AppLockConfig?): AppLockConfig? =
        incoming?.takeIf { it.enabled != current.enabled || it.packages.toSet() != current.packages.toSet() }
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
