package com.vkpdeveloper.ftw.assistant

import android.os.SystemClock
import androidx.annotation.DrawableRes
import kotlinx.coroutines.flow.MutableStateFlow

/** What the home dock shows, so the assistant bar can start as the same two shapes. */
data class DockFace(val label: String, @DrawableRes val pillIcon: Int, @DrawableRes val viewIcon: Int)

/**
 * Over home the assistant bar takes the dock's place: it opens drawn as the
 * dock, the dock hides under it, and the bar turns into the assistant. On the
 * way out it turns back into the dock before the dock shows again.
 */
object DockHandoff {
    /** Home's own page is MainActivity's page (not search or chat). */
    @Volatile var homePage = false

    /**
     * A Home press home's page hasn't handled yet. It came in while search
     * or chat was on top, so home resets to Essentials when it comes back.
     */
    @Volatile var homePressPending = false

    /** Whether home's page is started, and when it last stopped. */
    @Volatile var homeStarted = false
    @Volatile var homeStoppedAt = 0L

    /**
     * For when the screen didn't say which app was in front. The corner swipe
     * itself stops home for a moment before the assistant opens, so a stop
     * just now still counts as home in front.
     */
    fun homeWasInFront(): Boolean =
        homePage && (homeStarted || SystemClock.elapsedRealtime() - homeStoppedAt < 2_500)

    /** The dock as it looks right now; null while it is hidden, open or typing. */
    @Volatile var face: DockFace? = null

    /** True while the bar stands where the dock is; the dock hides meanwhile. */
    val barOverDock = MutableStateFlow(false)
}
