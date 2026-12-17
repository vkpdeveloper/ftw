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
        // Too short for a typo; it is WhatsApp shortened, a guess.
        assertEquals(SearchMatcher.ABBREVIATION, score("wht", "WhatsApp"))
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

    @Test
    fun `hindi typed in english finds a name in devanagari, in any spelling`() {
        assertEquals(SearchMatcher.ACROSS_SCRIPTS, score("samachar", "हिन्दी समाचार"))
        assertEquals(SearchMatcher.ACROSS_SCRIPTS, score("smachar", "हिन्दी समाचार"))
        assertEquals(SearchMatcher.ACROSS_SCRIPTS, score("samaachaar", "हिन्दी समाचार"))
        assertEquals(SearchMatcher.ACROSS_SCRIPTS, score("sama", "हिन्दी समाचार"))
        assertEquals(SearchMatcher.ACROSS_SCRIPTS, score("hindi samachar", "हिन्दी समाचार"))
        // A word written the same in both scripts only has to start its word.
        assertEquals(SearchMatcher.ACROSS_SCRIPTS, score("samachar 24", "समाचार 24"))
        assertEquals(SearchMatcher.ACROSS_SCRIPTS, score("aaj tak", "आज तक"))
        assertEquals(0, score("samachar 25", "समाचार 24"))
        assertEquals(SearchMatcher.ACROSS_SCRIPTS, score("watsap", "व्हाट्सऐप"))
        assertEquals(SearchMatcher.ACROSS_SCRIPTS, score("kamera", "कैमरा"))
        // ड़ is typed as d or r.
        assertEquals(SearchMatcher.ACROSS_SCRIPTS, score("ghadi", "घड़ी"))
        assertEquals(SearchMatcher.ACROSS_SCRIPTS, score("ghari", "घड़ी"))
        // And the other way: Devanagari typed for a name in English.
        assertEquals(SearchMatcher.ACROSS_SCRIPTS, score("व्हाट्सऐप", "WhatsApp"))
        // Above a stray typo, so the Devanagari name wins: "sama" is one slip from "ama(zon)".
        assertTrue(score("sama", "हिन्दी समाचार") > score("sama", "Amazon Shopping"))
        assertEquals(0, score("mausam", "हिन्दी समाचार"))
    }

    @Test
    fun `hinglish spellings of a name in english letters sound alike`() {
        assertEquals(SearchMatcher.SOUNDS_LIKE, score("misho", "Meesho"))
        assertEquals(SearchMatcher.SOUNDS_LIKE, score("pratilipee", "Pratilipi"))
        // Two consonants are too few to match a start: "misho" is not Music or Messages.
        assertEquals(0, score("misho", "Music"))
        assertEquals(0, score("misho", "Messages"))
        assertTrue(SearchMatcher.isLoose(SearchMatcher.SOUNDS_LIKE))
    }

    @Test
    fun `a hindi word finds the app for what it means`() {
        assertEquals(SearchMatcher.HINDI_WORD, score("ghadi", "Clock"))
        assertEquals(SearchMatcher.HINDI_WORD, score("mausam", "Weather"))
        assertEquals(SearchMatcher.HINDI_WORD, score("naksha", "Google Maps"))
        assertEquals(SearchMatcher.HINDI_WORD, score("sandesh", "Messages"))
        assertEquals(SearchMatcher.HINDI_WORD, score("मौसम", "Weather"))
        assertEquals(0, score("ghadi", "Weather"))
    }

    @Test
    fun `two typos in one long word still find the app, as a guess`() {
        assertEquals(SearchMatcher.TWO_TYPOS, score("calcylatpr", "Calculator"))
        assertEquals(SearchMatcher.TWO_TYPOS, score("settnigz", "Settings"))
        assertTrue(score("instgarm", "Instagram") > 0)
        // Five letters allow only one, and the first letter has to be right.
        assertEquals(0, score("cxlxu", "Calculator"))
        assertEquals(0, score("xalcylatpr", "Calculator"))
        // Several typed words, each a typo from its word.
        assertEquals(SearchMatcher.TYPO, score("gogle mpas", "Google Maps"))
        assertTrue(SearchMatcher.isLoose(SearchMatcher.TWO_TYPOS))
    }

    @Test
    fun `short forms and nicknames find the app`() {
        assertEquals(SearchMatcher.NICKNAME, score("ms teams", "Microsoft Teams"))
        assertEquals(SearchMatcher.NICKNAME, score("msteams", "Microsoft Teams"))
        assertEquals(SearchMatcher.NICKNAME, score("ms", "Microsoft Word"))
        assertEquals(SearchMatcher.NICKNAME, score("fb", "Facebook"))
        assertEquals(SearchMatcher.NICKNAME, score("twitter", "X"))
        assertEquals(0, score("twitter", "Xender"))
        assertEquals(0, score("ms teams", "Messages"))
        // Words shortened in the name's order, one of them a start.
        assertEquals(SearchMatcher.SHORT_FORMS, score("mic tms", "Microsoft Teams"))
        assertEquals(SearchMatcher.SHORT_FORMS, score("goo phts", "Google Photos"))
        // One word with letters left out is a guess.
        assertEquals(SearchMatcher.ABBREVIATION, score("msg", "Messages"))
        assertEquals(SearchMatcher.ABBREVIATION, score("stngs", "Settings"))
        assertEquals(SearchMatcher.ABBREVIATION, score("flpkrt", "Flipkart"))
        assertEquals(0, score("sgm", "Messages"))
    }

    @Test
    fun `guesses drop out when anything really matched`() {
        val scores = listOf("Times of India" to 60, "हिन्दी समाचार" to SearchMatcher.ACROSS_SCRIPTS, "Messages" to SearchMatcher.ABBREVIATION)
        assertEquals(listOf("Times of India", "हिन्दी समाचार"), SearchMatcher.dropLooseIfAnyStrong(scores) { it.second }.map { it.first })
        val onlyGuesses = listOf("Meesho" to SearchMatcher.SOUNDS_LIKE, "Music" to SearchMatcher.TWO_TYPOS)
        assertEquals(onlyGuesses, SearchMatcher.dropLooseIfAnyStrong(onlyGuesses) { it.second })
    }
}
