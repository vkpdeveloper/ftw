package com.vkpdeveloper.ftw.pausedapps

/**
 * Pure timing rules for paused apps. A paused app can only be used once the
 * user has asked for it and then waited out the pause. After that it stays
 * unlocked for a short window so a normal session is not cut off mid-way.
 */
object PausedAppGate {
    const val DEFAULT_WAIT_MINUTES = 10
    const val MIN_WAIT_MINUTES = 1
    const val MAX_WAIT_MINUTES = 60

    /** How long an app stays open after the pause has been waited out. */
    const val UNLOCK_WINDOW_MILLIS = 15L * 60_000L

    /** State of one paused app relative to a moment in time. */
    sealed class State {
        /** No request in flight: opening it starts a pause. */
        object Locked : State()

        /** A request was made; [remainingMillis] until it can be opened. */
        data class Waiting(val remainingMillis: Long) : State()

        /** The wait is over; the app may be used until [untilMillis]. */
        data class Unlocked(val untilMillis: Long) : State()
    }

    fun state(requestedAt: Long?, waitMillis: Long, now: Long): State {
        if (requestedAt == null) return State.Locked
        val opensAt = requestedAt + waitMillis
        if (now < opensAt) return State.Waiting(opensAt - now)
        val until = opensAt + UNLOCK_WINDOW_MILLIS
        return if (now < until) State.Unlocked(until) else State.Locked
    }

    fun isUnlocked(requestedAt: Long?, waitMillis: Long, now: Long): Boolean =
        state(requestedAt, waitMillis, now) is State.Unlocked

    fun waitMillis(minutes: Int): Long =
        minutes.coerceIn(MIN_WAIT_MINUTES, MAX_WAIT_MINUTES) * 60_000L
}
