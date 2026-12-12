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
}
