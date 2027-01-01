package com.vkpdeveloper.ftw.ui.compose.screens.appdrawer

import com.vkpdeveloper.ftw.helper.SearchMatcher
import com.vkpdeveloper.ftw.links.SavedLink
import org.junit.Assert.assertEquals
import org.junit.Test

class LinkMatchScoreTest {
    private val repos = IndexedLink(SavedLink("1", "My repos", "https://github.com/me"))

    private fun score(query: String) = linkMatchScore(repos, SearchMatcher.Prepared(query))

    @Test
    fun `a domain match sits below an app name match`() {
        // Gmail scores 95 for "g"; the github.com link must not beat it.
        assertEquals(84, score("g"))
        assertEquals(84, score("github"))
    }

    @Test
    fun `the whole domain and the link's own name keep their tiers`() {
        assertEquals(100, score("github.com"))
        assertEquals(95, score("my r"))
        assertEquals(72, score("hubcom"))
    }
}
