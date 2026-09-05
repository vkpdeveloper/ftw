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
}
