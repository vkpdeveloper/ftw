package com.vkpdeveloper.ftw.ui.compose.screens.home

import com.vkpdeveloper.ftw.ui.compose.screens.home.DeepModeClock.Part
import org.junit.Assert.assertEquals
import org.junit.Test

class DeepModeClockTest {
    private val minute = 60_000L

    @Test
    fun `whole minutes, then hours with the minutes left over`() {
        assertEquals(listOf(Part(0, "min")), DeepModeClock.parts(59_999L))
        assertEquals(listOf(Part(25, "min")), DeepModeClock.parts(25 * minute + 30_000L))
        assertEquals(listOf(Part(1, "h")), DeepModeClock.parts(60 * minute))
        assertEquals(listOf(Part(1, "h"), Part(5, "min")), DeepModeClock.parts(65 * minute))
    }

    @Test
    fun `wakes exactly when the shown minute changes`() {
        assertEquals(minute, DeepModeClock.millisToNextChange(0L))
        assertEquals(1L, DeepModeClock.millisToNextChange(minute - 1))
        assertEquals(minute, DeepModeClock.millisToNextChange(3 * minute))
        val elapsed = 7 * minute + 12_345L
        assertEquals(
            DeepModeClock.parts(elapsed + DeepModeClock.millisToNextChange(elapsed)),
            listOf(Part(8, "min")),
        )
    }

    @Test
    fun `a start time ahead of the clock shows zero instead of a negative time`() {
        assertEquals(listOf(Part(0, "min")), DeepModeClock.parts(-5 * minute))
        assertEquals(minute, DeepModeClock.millisToNextChange(-5 * minute))
    }
}
