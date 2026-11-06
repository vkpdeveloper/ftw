package com.vkpdeveloper.ftw.assistant

import org.junit.Assert.*
import org.junit.Test

class VoiceMatcherTest {
    @Test
    fun `spoken app misspellings and contact accents are strong matches`() {
        listOf(
                "what's app" to "WhatsApp",
                "insta gram" to "Instagram",
                "snap chat" to "Snapchat",
                "instagran" to "Instagram",
                "Shubho Bannergi" to "Shubha Banerjee",
                "Shubho" to "Shubha",
            )
            .forEach { (query, label) ->
                assertTrue("$query vs $label", VoiceMatcher.score(query, label) > 50)
            }
    }

    @Test
    fun `exact names and Unicode names are preserved`() {
        assertEquals(100, VoiceMatcher.score("WhatsApp", "whatsapp"))
        assertEquals(100, VoiceMatcher.score("José", "Jose"))
        assertEquals(100, VoiceMatcher.score("শুভ", "শুভ"))
        assertTrue(VoiceMatcher.normalize("শুভ").isNotBlank())
        assertEquals(95, VoiceMatcher.score("Shubha", "Shubha Banerjee"))
    }

    @Test
    fun `weak names never cross the automatic threshold`() {
        assertTrue(VoiceMatcher.score("random", "Snapchat") <= 50)
        assertEquals(50, VoiceMatcher.score("ab", "ac"))
        assertEquals(0, VoiceMatcher.score("", "Instagram"))
        assertEquals(0, VoiceMatcher.score("Call", ""))
    }

    @Test
    fun `only a clear winner is confident`() {
        val one = VoiceMatcher.shortlist(listOf("Mom" to 100, "Tom" to 60))
        assertEquals("Mom", VoiceMatcher.confident(one))
        // Two contacts called Mom: ask which, never guess.
        val twins = VoiceMatcher.shortlist(listOf("Mom (home)" to 100, "Mom (mobile)" to 100))
        assertNull(VoiceMatcher.confident(twins))
        assertEquals(2, twins.size)
        // A near name only is offered, not dialled.
        assertNull(VoiceMatcher.confident(VoiceMatcher.shortlist(listOf("Shubham" to 48))))
    }

    @Test
    fun `shortlist drops weak and far behind names`() {
        val list = VoiceMatcher.shortlist(listOf("a" to 90, "b" to 75, "c" to 60, "d" to 30, "e" to 88), limit = 3)
        assertEquals(listOf("a", "e", "b"), list.map { it.first })
        assertTrue(VoiceMatcher.shortlist(listOf("x" to 34)).isEmpty())
    }
}
