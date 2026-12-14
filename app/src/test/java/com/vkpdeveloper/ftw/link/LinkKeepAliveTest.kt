package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkKeepAliveTest {
    @Test
    fun `a computer stays connected for as long as any computer pings`() {
        // Older computers ping every 20 s and newer ones every 10 s; the phone answers and sends none itself.
        assertEquals(60_000L, Link.SILENT_LIMIT_MS)
        assertFalse(Link.isSilent(lastReceivedAt = 0, now = 20_000))
        assertFalse(Link.isSilent(lastReceivedAt = 0, now = 59_000))
        assertFalse(Link.isSilent(lastReceivedAt = 0, now = 60_000))
    }

    @Test
    fun `a computer that went quiet for over a minute is dropped`() {
        assertTrue(Link.isSilent(lastReceivedAt = 0, now = 60_001))
        assertTrue(Link.isSilent(lastReceivedAt = 1_000, now = 90_000))
    }

    @Test
    fun `a computer that pings an idle link rarely keeps it for minutes`() {
        val slow = setOf(LinkKeepAlive.FEATURE)
        // It pings every 60 s, or 120 s while the screen is off, and gives up on a phone 20 s after.
        assertFalse(Link.isSilent(lastReceivedAt = 0, now = 140_000, remoteFeatures = slow))
        assertFalse(Link.isSilent(lastReceivedAt = 0, now = LinkKeepAlive.SLOW_LIMIT_MS, remoteFeatures = slow))
        assertTrue(Link.isSilent(lastReceivedAt = 0, now = LinkKeepAlive.SLOW_LIMIT_MS + 1, remoteFeatures = slow))
        // Any other computer keeps the minute.
        assertTrue(Link.isSilent(lastReceivedAt = 0, now = 60_001, remoteFeatures = setOf(AckWindow.FEATURE)))
    }

    @Test
    fun `the pong says whether the screen is off, only to a computer that pings rarely`() {
        val slow = LinkKeepAlive.pong(setOf(LinkKeepAlive.FEATURE)) { true }
        assertEquals("pong", slow.getString("t"))
        assertTrue(slow.getBoolean(LinkKeepAlive.SCREEN_OFF))
        assertFalse(LinkKeepAlive.pong(setOf(LinkKeepAlive.FEATURE)) { false }.getBoolean(LinkKeepAlive.SCREEN_OFF))
        val old = LinkKeepAlive.pong(emptySet()) { error("not asked") }
        assertEquals(1, old.length())
        assertEquals("pong", old.getString("t"))
    }
}
