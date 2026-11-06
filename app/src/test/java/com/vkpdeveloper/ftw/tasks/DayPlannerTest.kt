package com.vkpdeveloper.ftw.tasks

import com.vkpdeveloper.ftw.homeline.CalEvent
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Test

class DayPlannerTest {
    private fun task(id: String, time: String? = null) = TaskItem(id = id, text = id, createdAt = 0, order = 0, time = time)

    private fun at(minute: Int) = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, minute / 60)
        set(Calendar.MINUTE, minute % 60)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    @Test
    fun `untimed tasks skip blocks that clash with events and timed tasks`() {
        val standup = CalEvent(1, "Standup", at(10 * 60), at(10 * 60 + 30), null, null)
        val plan = DayPlanner.build(
            open = listOf(task("call", "11:30"), task("a"), task("b"), task("c")),
            events = listOf(standup),
            nowMinute = 8 * 60 + 50,
            focusMinute = 9 * 60 + 30,
        )
        val rows = plan.slots.map { it.minute to it.text }
        assertEquals(
            listOf(600 to "Standup", 630 to "a", 690 to "call", 735 to "b", 780 to "c"),
            rows,
        )
        assertEquals(listOf("a", "call", "b", "c"), plan.order)
        assertEquals(0, plan.wontFit)
    }

    @Test
    fun `late in the day the rest is counted, not squeezed`() {
        val plan = DayPlanner.build(listOf(task("a"), task("b"), task("c")), emptyList(), 19 * 60 + 40, null)
        assertEquals(listOf(1185 to "a"), plan.slots.map { it.minute to it.text })
        assertEquals(2, plan.wontFit)
    }

    @Test
    fun `model order is used only when it names every task once`() {
        val tasks = listOf(task("a"), task("b"), task("c"))
        assertEquals(listOf("c", "a", "b"), DayPlanner.reorder(tasks, "3, 1, 2").map { it.id })
        assertEquals(tasks, DayPlanner.reorder(tasks, "3, 1"))
        assertEquals(tasks, DayPlanner.reorder(tasks, "3, 3, 1"))
        assertEquals(tasks, DayPlanner.reorder(tasks, null))
    }

    @Test
    fun `usual focus hour needs three sessions`() {
        assertEquals(null, DayPlanner.usualFocusMinute(listOf(540, 545)))
        assertEquals(540, DayPlanner.usualFocusMinute(listOf(540, 555, 1200)))
    }
}

class DayPlannerNightTest {
    @Test
    fun `planned in the small hours, the day starts in the morning`() {
        val plan = DayPlanner.build(listOf(TaskItem(id = "a", text = "a")), emptyList(), 2 * 60, null)
        assertEquals(listOf(8 * 60), plan.slots.map { it.minute })
    }
}
