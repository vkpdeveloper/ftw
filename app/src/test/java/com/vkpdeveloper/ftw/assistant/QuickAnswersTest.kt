package com.vkpdeveloper.ftw.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickAnswersTest {
    private fun ask(text: String) = QuickAnswers.compute(QuickAnswers.question(text))

    @Test
    fun `spoken sums are worked out on the phone`() {
        assertEquals("15 × 23 = 345", ask("What's 15 times 23?"))
        assertEquals("1200 ÷ 4 = 300", ask("what is 1,200 divided by 4"))
        assertEquals("7 + 8 = 15", ask("7 plus 8"))
    }

    @Test
    fun `time zones use the drawer parser`() {
        val answer = ask("what time is 5:30 pst in ist")
        assertTrue(answer, answer!!.contains("PST is") && answer.endsWith("IST."))
    }

    @Test
    fun `requests that are not sums go on to the model`() {
        assertNull(ask("call mom"))
        assertNull(ask("what's the weather like"))
        assertNull(ask("call 9876543210"))
    }
}
