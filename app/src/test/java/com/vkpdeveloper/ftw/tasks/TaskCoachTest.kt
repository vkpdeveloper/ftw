package com.vkpdeveloper.ftw.tasks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskCoachTest {
    @Test
    fun `a task carried forward three days is stuck, a done or fresh one isn't`() {
        val moved = TaskItem(id = "a", text = "Fix bike", rolledFrom = "2026-11-04")
        assertEquals(3, TaskCoach.timesMoved(moved, "2026-11-07"))
        assertTrue(TaskCoach.isStuck(moved, "2026-11-07"))
        assertFalse(TaskCoach.isStuck(moved, "2026-11-06"))
        assertFalse(TaskCoach.isStuck(moved.copy(done = true), "2026-11-07"))
        assertFalse(TaskCoach.isStuck(TaskItem(id = "b", text = "New"), "2026-11-07"))
    }

    @Test
    fun `steps fill today's room, then tomorrow's, then later`() {
        assertEquals(
            listOf(StepDay.TODAY, StepDay.TOMORROW, StepDay.TOMORROW, StepDay.LATER),
            TaskCoach.defaultDays(4, roomToday = 1, roomTomorrow = 2),
        )
        assertEquals(listOf(StepDay.LATER, StepDay.LATER), TaskCoach.defaultDays(2, roomToday = 0, roomTomorrow = 0))
    }

    @Test
    fun `steps parse from a JSON array, a fenced block or plain lines`() {
        val expected = listOf("Pick dates with Ana", "Book flights", "Book stay")
        assertEquals(expected, TaskCoach.parseSteps("""["Pick dates with Ana", "Book flights", "Book stay"]"""))
        assertEquals(expected, TaskCoach.parseSteps("```json\n[\"Pick dates with Ana\",\"Book flights\",\"Book stay\"]\n```"))
        assertEquals(expected, TaskCoach.parseSteps("1. Pick dates with Ana\n- Book flights\n\n• Book stay."))
    }
}
