package com.vkpdeveloper.ftw.helper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchMatcherTest {
    private fun score(query: String, name: String) =
        SearchMatcher.nameScore(SearchMatcher.Prepared(query), SearchMatcher.Prepared(name))

    @Test
    fun `labels in other scripts keep their letters and match`() {
        assertEquals("व्हाट्सऐप", SearchMatcher.normalize("व्हाट्सऐप"))
        assertEquals("हिन्दी समाचार", SearchMatcher.normalize("हिन्दी-समाचार"))
        assertEquals(95, SearchMatcher.matchScore("व्हा", "व्हाट्सऐप"))
        assertEquals(90, SearchMatcher.matchScore("समा", "हिन्दी समाचार"))
        assertTrue(SearchMatcher.matchScore("தமிழ்", "தமிழ் செய்திகள்") > 0)
        assertTrue(SearchMatcher.matchScore("খবর", "আজকের খবর") > 0)
        assertEquals(95, SearchMatcher.matchScore("微", "微信"))
    }

    @Test
    fun `latin text normalizes as before`() {
        assertEquals("cafe au lait", SearchMatcher.normalize("Café-au_lait!"))
        assertEquals("google maps", SearchMatcher.normalize("  Google   Maps "))
        assertEquals(97, SearchMatcher.matchScore("maps", "Google Maps"))
    }

    @Test
    fun `one slip in four or more letters still finds the app, below every real match`() {
        assertEquals(SearchMatcher.TYPO, score("whtas", "WhatsApp"))
        assertEquals(SearchMatcher.TYPO, score("wats", "WhatsApp"))
        assertEquals(SearchMatcher.TYPO, score("spotfy", "Spotify"))
        assertEquals(SearchMatcher.TYPO, score("mpas", "Google Maps"))
        assertEquals(0, score("wht", "WhatsApp"))
        assertEquals(0, score("wxyz", "WhatsApp"))
        assertTrue(score("cont", "Contacts") > SearchMatcher.TYPO)
    }

    @Test
    fun `parts of a multi word name typed with a space find it`() {
        assertEquals(SearchMatcher.WORDS_IN_ORDER, score("goo ma", "Google Maps"))
        assertEquals(SearchMatcher.WORDS_IN_ORDER, score("whats bus", "WhatsApp Business"))
        assertEquals(SearchMatcher.WORDS_ANY_ORDER, score("maps google", "Google Maps"))
        assertEquals(SearchMatcher.WORDS_ANY_ORDER, score("ma goo", "Google Maps"))
        // Every typed word has to start a word of the name.
        assertEquals(0, score("goo xyz", "Google Maps"))
        assertEquals(0, score("goo goo", "Google Maps"))
    }

    @Test
    fun `initials and joined word starts find the name`() {
        assertEquals(88, score("yt", "YouTube"))
        assertEquals(88, score("ytm", "YouTube Music"))
        assertEquals(88, score("pp", "PhonePe"))
        assertEquals(SearchMatcher.ACROSS_PARTS, score("gpay", "Google Pay"))
        assertEquals(SearchMatcher.ACROSS_PARTS, score("ytmusic", "YouTube Music"))
        assertEquals(SearchMatcher.ACROSS_PARTS, score("gmaps", "Google Maps"))
        assertEquals(84, score("ytm", "YouTube Music Premium"))
        // All capitals stay one word: "ic" is not I(RCTC) + C.
        assertEquals(0, score("ic", "IRCTC Rail"))
        // A real start still beats the joined form.
        assertTrue(score("gp", "GPay Business") > score("gp", "Google Pay"))
    }

    @Test
    fun `letters without accents to strip still fold`() {
        assertEquals("strasse", SearchMatcher.normalize("Straße"))
        assertEquals(100, SearchMatcher.matchScore("oresund", "Øresund"))
        assertEquals(100, SearchMatcher.matchScore("lodz", "Łódź"))
    }

    @Test
    fun `a query of only emoji or symbols matches them in the name`() {
        assertEquals(SearchMatcher.CONTAINS, SearchMatcher.matchScore("🎵", "🎵 Music"))
        assertEquals(SearchMatcher.CONTAINS, SearchMatcher.matchScore("★", "★"))
        assertEquals(0, SearchMatcher.matchScore("🎵", "Music"))
        assertEquals(0, SearchMatcher.matchScore("   ", "Music"))
    }
}
