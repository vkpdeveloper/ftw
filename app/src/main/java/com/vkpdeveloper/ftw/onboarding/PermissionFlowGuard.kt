package com.vkpdeveloper.ftw.onboarding

import android.os.SystemClock

/**
 * Marks a permission-grant round trip as in flight so MainActivity's
 * home-stack pop (onUserLeaveHint / onNewIntent HOME redelivery) doesn't
 * kick the user out of SetupFragment while they're granting things.
 *
 * FLAG_ACTIVITY_NO_USER_ACTION on the launched intents suppresses
 * onUserLeaveHint on stock Android; this guard covers OEMs that ignore
 * the flag and the HOME intent the system redelivers right after the
 * user makes FTW the default launcher. Time-boxed so a stale flag can
 * never wedge the home button.
 */
object PermissionFlowGuard {

    private const val WINDOW_MS = 60_000L

    private var startedAt = 0L

    fun begin() {
        startedAt = SystemClock.elapsedRealtime()
    }

    val isActive: Boolean
        get() = startedAt != 0L && SystemClock.elapsedRealtime() - startedAt < WINDOW_MS

    fun end() {
        startedAt = 0L
    }
}
