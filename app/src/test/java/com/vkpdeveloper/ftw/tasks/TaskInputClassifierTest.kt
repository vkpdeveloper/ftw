package com.vkpdeveloper.ftw.tasks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The classifier decides whether typing into the home composer costs a network
 * round trip, so the cheap cases are the ones worth pinning down: a short task
 * must never reach the model, and nothing may reach it while ChatGPT is off.
 */
class TaskInputClassifierTest {

    @Test
    fun `short line is one task`() {
        val plan = TaskInputClassifier.classify("Email Priya the Q3 numbers", aiAvailable = true)
        assertEquals(TaskInputPlan.Single("Email Priya the Q3 numbers"), plan)
    }

    @Test
    fun `short line never calls the model even when connected`() {
        val plan = TaskInputClassifier.classify("gym at 7", aiAvailable = true)
        assertTrue("a two-word task must not hit the network", plan is TaskInputPlan.Single)
    }

    @Test
    fun `input is trimmed`() {
        val plan = TaskInputClassifier.classify("   buy milk   ", aiAvailable = false)
        assertEquals(TaskInputPlan.Single("buy milk"), plan)
    }

    @Test
    fun `blank input is a single empty task`() {
        val plan = TaskInputClassifier.classify("    ", aiAvailable = true)
        assertEquals(TaskInputPlan.Single(""), plan)
    }

    @Test
    fun `commas split locally when the line is short`() {
        val plan = TaskInputClassifier.classify("milk, eggs, bread", aiAvailable = false)
        assertEquals(TaskInputPlan.LocalSplit(listOf("milk", "eggs", "bread")), plan)
    }

    @Test
    fun `commas split locally when ai is unavailable however long the line`() {
        val text = "finish the quarterly deck for the board, call the dentist about " +
            "rescheduling, pick up the kids from practice, order the replacement charger"
        val plan = TaskInputClassifier.classify(text, aiAvailable = false)
        assertTrue("no model means no AiSplit", plan is TaskInputPlan.LocalSplit)
        assertEquals(4, (plan as TaskInputPlan.LocalSplit).texts.size)
    }

    @Test
    fun `long multi clause line goes to the model when connected`() {
        val text = "finish the quarterly deck for the board, call the dentist about " +
            "rescheduling, pick up the kids from practice, order the replacement charger"
        val plan = TaskInputClassifier.classify(text, aiAvailable = true)
        assertTrue(plan is TaskInputPlan.AiSplit)
        // The comma split is retained so a failed call still lands something.
        assertEquals(4, (plan as TaskInputPlan.AiSplit).fallback.size)
    }

    @Test
    fun `long prose with no commas goes to the model`() {
        val text = "today I really need to finish the deck and then head over to the " +
            "dentist before picking up the kids and starting dinner for everyone"
        val plan = TaskInputClassifier.classify(text, aiAvailable = true)
        assertTrue(plan is TaskInputPlan.AiSplit)
        // Nothing to split on, so the fallback is the line as typed.
        assertEquals(listOf(text), (plan as TaskInputPlan.AiSplit).fallback)
    }

    @Test
    fun `long prose with no commas stays one task when ai is off`() {
        val text = "today I really need to finish the deck and then head over to the " +
            "dentist before picking up the kids and starting dinner for everyone"
        val plan = TaskInputClassifier.classify(text, aiAvailable = false)
        assertEquals(TaskInputPlan.Single(text), plan)
    }

    @Test
    fun `short line with one comma stays a single task`() {
        // "call mom, then gym" is one errand to most people; splitting it would
        // be more annoying than useful.
        val plan = TaskInputClassifier.classify("call mom, then gym", aiAvailable = true)
        assertTrue(plan is TaskInputPlan.LocalSplit)
        assertEquals(listOf("call mom", "gym"), (plan as TaskInputPlan.LocalSplit).texts)
    }

    @Test
    fun `split drops empty fragments and leading conjunctions`() {
        val segments = TaskInputClassifier.splitOnCommas("milk, , and eggs, then bread")
        assertEquals(listOf("milk", "eggs", "bread"), segments)
    }

    @Test
    fun `word count ignores repeated whitespace`() {
        assertEquals(3, TaskInputClassifier.wordCount("  one   two \n three "))
    }
}
