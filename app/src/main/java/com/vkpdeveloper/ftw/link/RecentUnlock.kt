package com.vkpdeveloper.ftw.link

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean

/**
 * When the owner last unlocked this phone (ACTION_USER_PRESENT), so the
 * phone answers `unlock.ask` only while it is unlocked now and was unlocked
 * by hand lately. Kept in memory only: after a restart of the app the phone
 * waits for the next unlock, which is the safe side.
 */
internal object RecentUnlock {
    const val WINDOW_MS = 5 * 60_000L

    private val watching = AtomicBoolean(false)
    @Volatile private var lastPresentAt = 0L

    /** Starts listening, once per process. */
    fun watch(context: Context) {
        if (!watching.compareAndSet(false, true)) return
        val app = context.applicationContext
        ContextCompat.registerReceiver(
            app,
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action == Intent.ACTION_USER_PRESENT) lastPresentAt = SystemClock.elapsedRealtime()
                }
            },
            IntentFilter(Intent.ACTION_USER_PRESENT),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    /** Whether the phone has a screen lock at all; without one, nothing here unlocks a computer. */
    fun secure(context: Context): Boolean =
        context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    /** Unlocked now, secured by a screen lock, and unlocked by hand within [windowMs]. */
    fun recent(context: Context, windowMs: Long = WINDOW_MS): Boolean {
        val keyguard = context.getSystemService(KeyguardManager::class.java) ?: return false
        return keyguard.isDeviceSecure && !keyguard.isDeviceLocked && within(lastPresentAt, SystemClock.elapsedRealtime(), windowMs)
    }

    internal fun within(presentAt: Long, now: Long, windowMs: Long): Boolean = presentAt > 0 && now >= presentAt && now - presentAt <= windowMs

    internal fun setForTest(at: Long) {
        lastPresentAt = at
    }
}
