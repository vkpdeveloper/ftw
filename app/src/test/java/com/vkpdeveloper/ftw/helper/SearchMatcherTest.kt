package com.vkpdeveloper.ftw.helper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchMatcherTest {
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
}
