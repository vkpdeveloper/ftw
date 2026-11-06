package com.vkpdeveloper.ftw.nowplaying

/**
 * One media session as the home line needs it. Times are
 * `SystemClock.elapsedRealtime()` millis, the clock media sessions stamp
 * their playback state with.
 */
data class NowPlaying(
    val title: String,
    val artist: String,
    val playing: Boolean,
    /** When playback last stopped playing; null while it plays. */
    val pausedAt: Long?,
    val canPrevious: Boolean,
    val canNext: Boolean,
)

object NowPlayingRule {
    /** A paused or stopped session leaves home this long after it stopped, and comes back when it plays again. */
    const val HIDE_AFTER_PAUSE_MS = 8_000L

    /** Whether [track] belongs on home at [now]. Null means the session is gone. */
    fun isShown(track: NowPlaying?, now: Long): Boolean {
        if (track == null || track.title.isBlank()) return false
        if (track.playing) return true
        val pausedAt = track.pausedAt ?: return true
        return now - pausedAt < HIDE_AFTER_PAUSE_MS
    }

    /** When [track] should leave home, or null when nothing will hide it. */
    fun hidesAt(track: NowPlaying): Long? =
        if (track.playing) null else track.pausedAt?.plus(HIDE_AFTER_PAUSE_MS)

    /**
     * The session to show, from [sessions] in the system's order (most
     * recently active first): the first one playing, else the first paused
     * one still inside its timeout.
     */
    fun <T> pick(sessions: List<T>, now: Long, trackOf: (T) -> NowPlaying?): T? {
        val playing = sessions.firstOrNull { session ->
            val track = trackOf(session)
            track != null && track.playing && isShown(track, now)
        }
        return playing ?: sessions.firstOrNull { isShown(trackOf(it), now) }
    }
}
