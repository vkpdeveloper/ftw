package com.vkpdeveloper.ftw.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar

class NotificationBatchesTest {
    private fun at(day: Int, hour: Int, minute: Int) =
        Calendar.getInstance().apply { set(2026, Calendar.NOVEMBER, day, hour, minute, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis

    @Test
    fun heldUntilTheNextTimeThenTomorrowsFirst() {
        val times = listOf("12:30", "18:00")
        assertEquals(at(7, 12, 30), NotificationBatches.nextWindow(at(7, 10, 4), times))
        assertEquals(at(7, 18, 0), NotificationBatches.nextWindow(at(7, 12, 30), times))
        assertEquals(at(8, 12, 30), NotificationBatches.nextWindow(at(7, 21, 0), times))
        assertNull(NotificationBatches.nextWindow(at(7, 9, 0), emptyList()))
    }
}
