package com.vkpdeveloper.ftw.nowplaying

import com.vkpdeveloper.ftw.nowplaying.NowPlayingRule.HIDE_AFTER_PAUSE_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingRuleTest {
    private val now = 50 * 60_000L

    private fun track(playing: Boolean, pausedAt: Long? = null, title: String = "Song") =
        NowPlaying(title, "Artist", playing, if (playing) null else pausedAt, canPrevious = true, canNext = true)

    @Test
    fun `playing shows however long ago anything paused`() {
        assertTrue(NowPlayingRule.isShown(track(playing = true), now))
    }

    @Test
    fun `paused shows for ten minutes then hides`() {
        assertTrue(NowPlayingRule.isShown(track(playing = false, pausedAt = now - HIDE_AFTER_PAUSE_MS + 1), now))
        assertFalse(NowPlayingRule.isShown(track(playing = false, pausedAt = now - HIDE_AFTER_PAUSE_MS), now))
    }

    @Test
    fun `gone or untitled sessions never show`() {
        assertFalse(NowPlayingRule.isShown(null, now))
        assertFalse(NowPlayingRule.isShown(track(playing = true, title = " "), now))
    }

    @Test
    fun `hides at ten minutes after the pause and never while playing`() {
        assertEquals(now + HIDE_AFTER_PAUSE_MS, NowPlayingRule.hidesAt(track(playing = false, pausedAt = now)))
        assertNull(NowPlayingRule.hidesAt(track(playing = true)))
    }

    @Test
    fun `a playing session wins over a more recent paused one`() {
        val sessions = listOf(
            "podcast" to track(playing = false, pausedAt = now - 60_000L),
            "music" to track(playing = true),
        )
        assertEquals("music", NowPlayingRule.pick(sessions, now) { it.second }?.first)
    }

    @Test
    fun `with nothing playing the first paused session still in time shows`() {
        val sessions = listOf(
            "gone" to null,
            "stale" to track(playing = false, pausedAt = now - HIDE_AFTER_PAUSE_MS - 1),
            "recent" to track(playing = false, pausedAt = now - 60_000L),
        )
        assertEquals("recent", NowPlayingRule.pick(sessions, now) { it.second }?.first)
        assertNull(NowPlayingRule.pick(sessions.take(2), now) { it.second })
    }
}
