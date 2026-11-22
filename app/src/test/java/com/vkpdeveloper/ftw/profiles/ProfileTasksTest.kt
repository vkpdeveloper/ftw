package com.vkpdeveloper.ftw.profiles

import com.vkpdeveloper.ftw.tasks.TaskItem
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProfileTasksTest {

    private fun task(id: String, profile: String?, done: Boolean = false, rolledTo: String? = null) =
        TaskItem(id = id, text = id, profile = profile, done = done, rolledTo = rolledTo)

    @Test
    fun `each profile sees only its own tasks`() {
        val tasks = listOf(task("a", null), task("b", "work"), task("c", "work", rolledTo = "2026-11-07"), task("d", "sleep"))
        assertEquals(listOf("a"), ProfileTasks.owned(tasks, null).map { it.id })
        assertEquals(listOf("b"), ProfileTasks.owned(tasks, "work").map { it.id })
    }

    @Test
    fun `deleting a profile moves its tasks to Personal and leaves the rest`() {
        val tasks = listOf(task("a", null), task("b", "work"), task("c", "sleep"))
        val moved = ProfileTasks.reassign(tasks, from = "work", to = null)
        assertEquals(listOf(null, null, "sleep"), moved.map { it.profile })
    }

    @Test
    fun `rollover fills each profile's day up to its own cap`() {
        val day = List(2) { task("w$it", "work") } + task("p0", null)
        val pending = listOf(task("w9", "work"), task("p8", null), task("p9", null))
        assertEquals(listOf("p8"), ProfileTasks.fitting(pending, day, cap = 2).map { it.id })
    }

    @Test
    fun `a task keeps its profile through json, and old tasks are Personal`() {
        val stored = task("a", "work")
        assertEquals("work", TaskItem.fromJson(JSONObject(stored.toJson().toString()))!!.profile)
        assertNull(TaskItem.fromJson(JSONObject().put("id", "b").put("text", "old"))!!.profile)
    }
}
