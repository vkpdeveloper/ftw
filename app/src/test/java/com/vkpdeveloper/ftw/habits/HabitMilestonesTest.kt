package com.vkpdeveloper.ftw.habits

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HabitMilestonesTest {

    private fun state(doneDays: Int, doneToday: Boolean = true) =
        HabitDisplayState(doneDays = doneDays, elapsedDays = doneDays + 2, isDoneToday = doneToday, canTapToday = !doneToday)

    @Test
    fun `the seventh, thirtieth and hundredth day are marked`() {
        assertEquals(7, HabitMilestones.reached(wasDoneToday = false, after = state(7)))
        assertEquals(30, HabitMilestones.reached(wasDoneToday = false, after = state(30)))
        assertEquals(100, HabitMilestones.reached(wasDoneToday = false, after = state(100)))
    }

    @Test
    fun `other days and repeat taps are not`() {
        assertNull(HabitMilestones.reached(wasDoneToday = false, after = state(8)))
        assertNull(HabitMilestones.reached(wasDoneToday = false, after = state(31)))
        // Already done before this tap.
        assertNull(HabitMilestones.reached(wasDoneToday = true, after = state(30)))
        // The tap didn't count.
        assertNull(HabitMilestones.reached(wasDoneToday = false, after = state(30, doneToday = false)))
        assertNull(HabitMilestones.reached(wasDoneToday = false, after = null))
    }
}
