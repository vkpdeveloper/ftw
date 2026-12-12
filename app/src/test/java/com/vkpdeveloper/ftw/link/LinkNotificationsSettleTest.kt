package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertEquals
import org.junit.Test

class LinkNotificationsSettleTest {
    @Test
    fun `a lone post settles after the usual wait`() {
        assertEquals(1_400L, settleAt(first = 1_000, now = 1_000, settle = 400, max = 1_000))
    }

    @Test
    fun `re-posts push the send back to after the latest`() {
        assertEquals(1_600L, settleAt(first = 1_000, now = 1_200, settle = 400, max = 1_000))
    }

    @Test
    fun `one that keeps updating still goes out in time`() {
        assertEquals(2_000L, settleAt(first = 1_000, now = 1_900, settle = 400, max = 1_000))
        assertEquals(2_000L, settleAt(first = 1_000, now = 2_500, settle = 400, max = 1_000))
    }
}
