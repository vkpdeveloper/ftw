package com.vkpdeveloper.ftw.ai

import com.vkpdeveloper.ftw.ai.screen.ReadAloud
import com.vkpdeveloper.ftw.ai.voice.VoiceSpeaker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadAloudTest {
    @Test
    fun `reads the prose and skips buttons and menus`() {
        val screen = """
            Home
            Share
            Monsoon arrives early in Kerala this year, says the weather office.
            Subscribe
            Farmers in the south are planting a week sooner than usual.
        """.trimIndent()
        assertEquals(
            "Monsoon arrives early in Kerala this year, says the weather office.\nFarmers in the south are planting a week sooner than usual.",
            ReadAloud.article(screen),
        )
        // A screen with no long lines is still read, rather than nothing.
        assertEquals("Pay\n₹240", ReadAloud.article("Pay\n\n₹240"))
    }

    @Test
    fun `reading aloud drops markdown marks but keeps link words`() {
        assertEquals(
            "You spent ₹240 on chai, see Money.",
            VoiceSpeaker.plain("You spent **₹240** on chai, see [Money](ftw://money)."),
        )
        assertEquals("", VoiceSpeaker.plain("**"))
    }

    @Test
    fun `parts keep whole sentences and stay short`() {
        val sentence = "This sentence has exactly forty eight letters ok."
        val parts = ReadAloud.parts(List(30) { sentence }.joinToString(" "))
        assertTrue(parts.size > 1)
        parts.forEach { part ->
            assertTrue(part.length <= 600)
            assertTrue(part.endsWith("ok."))
        }
        assertEquals(30, parts.sumOf { it.split("ok.").size - 1 })
    }
}
