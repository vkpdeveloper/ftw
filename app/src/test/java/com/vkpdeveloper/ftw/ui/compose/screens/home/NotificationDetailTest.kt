package com.vkpdeveloper.ftw.ui.compose.screens.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NotificationDetailTest {
    @Test
    fun `count and age of the newest`() {
        assertEquals("3 · 12 min", NotificationDetail.label(3, NOW - 12 * MINUTE, NOW))
        assertEquals("1 · now", NotificationDetail.label(1, NOW - 5_000L, NOW))
    }

    @Test
    fun `missing parts drop out`() {
        assertEquals("2 h", NotificationDetail.label(null, NOW - 2 * 60 * MINUTE, NOW))
        assertEquals("4", NotificationDetail.label(4, null, NOW))
        assertNull(NotificationDetail.label(0, 0L, NOW))
        assertNull(NotificationDetail.label(null, null, NOW))
    }

    @Test
    fun `ages round down to the unit`() {
        assertEquals("now", NotificationDetail.age(59_999L))
        assertEquals("1 min", NotificationDetail.age(MINUTE))
        assertEquals("59 min", NotificationDetail.age(60 * MINUTE - 1))
        assertEquals("23 h", NotificationDetail.age(24 * 60 * MINUTE - 1))
        assertEquals("2 d", NotificationDetail.age(2 * 24 * 60 * MINUTE))
    }

    private companion object {
        const val MINUTE = 60_000L
        const val NOW = 1_700_000_000_000L
    }
}
