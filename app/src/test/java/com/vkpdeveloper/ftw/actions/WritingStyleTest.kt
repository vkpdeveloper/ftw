package com.vkpdeveloper.ftw.actions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WritingStyleTest {
    @Test
    fun nothingSetAddsNothingToPrompts() {
        // An empty style must not change the prompt, or every cached prompt misses.
        assertEquals("", WritingStyle().promptBlock())
    }

    @Test
    fun onlyTheFieldsTheUserFilledReachThePromptAndSurviveConfig() {
        val style = WritingStyle(work = "brief and polite", neverSay = listOf("Certainly", "Kindly"))
        val block = WritingStyle.fromJson(style.toJson()).promptBlock()
        assertTrue("- At work: brief and polite" in block)
        assertTrue("- Never use: Certainly, Kindly" in block)
        assertTrue("friends" !in block)
    }
}
