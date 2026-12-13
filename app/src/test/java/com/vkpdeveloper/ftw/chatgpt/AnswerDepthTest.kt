package com.vkpdeveloper.ftw.chatgpt

import com.vkpdeveloper.ftw.ai.AiScope
import org.junit.Assert.assertEquals
import org.junit.Test

class AnswerDepthTest {
    @Test
    fun `each answer writes its own level when the model has it`() {
        val levels = listOf("low", "medium", "high")
        assertEquals("low", AnswerDepth.QUICK.effortFor(levels))
        assertEquals("medium", AnswerDepth.BALANCED.effortFor(levels))
        assertEquals("high", AnswerDepth.THOROUGH.effortFor(levels))
    }

    @Test
    fun `a model without a level gets its nearest one`() {
        assertEquals("minimal", AnswerDepth.QUICK.effortFor(listOf("minimal", "medium", "xhigh")))
        assertEquals("xhigh", AnswerDepth.THOROUGH.effortFor(listOf("minimal", "medium", "xhigh")))
        assertEquals("medium", AnswerDepth.QUICK.effortFor(listOf("medium", "custom")))
        assertEquals("high", AnswerDepth.THOROUGH.effortFor(emptyList()))
    }

    @Test
    fun `saved levels read as the answer they are closest to`() {
        listOf("none", "minimal", "low").forEach { assertEquals(AnswerDepth.QUICK, AnswerDepth.of(it)) }
        assertEquals(AnswerDepth.BALANCED, AnswerDepth.of("medium"))
        listOf("high", "xhigh", "max", "ultra").forEach { assertEquals(AnswerDepth.THOROUGH, AnswerDepth.of(it)) }
        assertEquals(AnswerDepth.BALANCED, AnswerDepth.of("something new"))
        assertEquals(AnswerDepth.THOROUGH, AnswerDepth.of("HIGH"))
    }

    @Test
    fun `the empty chat says what Ponshi can read`() {
        assertEquals("Ponshi can read your money, tasks, habits and screen time.", canReadLine("Ponshi", emptySet()))
        assertEquals("Ponshi can read your tasks, habits and screen time.", canReadLine("Ponshi", setOf(AiScope.MONEY)))
        assertEquals("Juno can read your money.", canReadLine("Juno", setOf(AiScope.TASKS, AiScope.USAGE)))
        assertEquals(
            "Ponshi can't read your money, tasks, habits or screen time.",
            canReadLine("Ponshi", setOf(AiScope.MONEY, AiScope.TASKS, AiScope.USAGE)),
        )
    }
}
