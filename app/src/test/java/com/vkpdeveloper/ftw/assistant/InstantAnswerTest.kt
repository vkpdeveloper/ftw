package com.vkpdeveloper.ftw.assistant

import java.util.Calendar
import com.vkpdeveloper.ftw.helper.Calculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InstantAnswerTest {
    private val now = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 24, 16, 32, 0) }.time

    private fun find(text: String) = InstantAnswer.find(text, "Ponshi", now)

    @Test
    fun `the time and the date`() {
        listOf("what time is it", "What's the time?", "okay Ponshi, what's the time", "time", "what is the time now please", "can you tell me the time", "tell me what time it is")
            .forEach { assertEquals(it, "It's 4:32 PM.", find(it)) }
        listOf("what's the date", "what day is it", "what's today's date", "What is the date today?", "which day is it today", "what is today")
            .forEach { assertEquals(it, "It's Thursday, 24 December.", find(it)) }
    }

    @Test
    fun `simple sums`() {
        mapOf(
            "2+2" to "That's 4.",
            "what's 12 times 8" to "That's 96.",
            "What is 15% of 200?" to "That's 30.",
            "twenty percent of fifty" to "That's 10.",
            "how much is 1,250 plus 750" to "That's 2000.",
            "hey what is 5 into 6" to "That's 30.",
            "10 divided by 3" to "That's about 3.3333.",
            "what is 7.5 minus 2" to "That's 5.5.",
            "12 x 12" to "That's 144.",
            "what is -2^2" to "That's -4.",
            "2^3^2" to "That's 512.",
            "2^-1" to "That's 0.5.",
        ).forEach { (asked, answer) -> assertEquals(asked, answer, find(asked)) }
    }

    @Test
    fun `a sum nested too deep is no sum, and doesn't crash search`() {
        listOf("1^".repeat(20_000) + "1", "(".repeat(20_000) + "1+1" + ")".repeat(20_000)).forEach { assertNull(Calculator.evaluate(it)) }
        assertEquals("20000", Calculator.evaluate("1+".repeat(19_999) + "1")?.result)
    }

    @Test
    fun `everything else is not the phone's to answer`() {
        listOf(
            "what time", "what time does the metro close", "what time is it in Tokyo", "what's the date of Diwali", "what day is my birthday",
            "how much time is left", "time flies", "2026-12-24", "24/7", "080-1234", "7", "what is 7", "10 divided by 0", "10 % 3", "now add another 15",
            "what is love", "set a timer for 5 minutes", "call mom", "",
        ).forEach { assertNull(it, find(it)) }
    }
}
