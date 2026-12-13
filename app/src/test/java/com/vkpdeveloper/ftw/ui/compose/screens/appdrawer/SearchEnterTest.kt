package com.vkpdeveloper.ftw.ui.compose.screens.appdrawer

import com.vkpdeveloper.ftw.data.EnterKey
import com.vkpdeveloper.ftw.data.SearchResult
import com.vkpdeveloper.ftw.data.SearchType
import com.vkpdeveloper.ftw.links.SavedLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchEnterTest {
    private fun enter(query: String, vararg off: SearchType) =
        enterAction(query, results = emptyList(), off = off.toSet(), now = 1_000L)

    private fun link(name: String) = SearchResult.Link(SavedLink(name.lowercase(), name, "https://${name.lowercase()}.example.com"))

    private fun label(action: EnterAction, results: List<SearchResult> = emptyList()) =
        enterLabel(action, results) { "₹${it.toLong()}" }

    @Test
    fun `enter logs a spend and a quick log while they are on`() {
        assertTrue(enter("spent 250 lunch") is EnterAction.LogSpend)
        assertTrue(enter("weight 72") is EnterAction.LogQuick)
    }

    @Test
    fun `with spend and quick logs off, enter falls through to the web`() {
        assertEquals(EnterAction.WebSearch, enter("spent 250 lunch", SearchType.SPEND_ON_ENTER))
        assertEquals(EnterAction.WebSearch, enter("weight 72", SearchType.QUICK_LOGS))
    }

    @Test
    fun `with web search off, enter on an unmatched query does nothing`() {
        assertEquals(EnterAction.None, enter("weather tomorrow", SearchType.WEB_ON_ENTER))
    }

    @Test
    fun `a smart answer on screen means enter never logs a spend`() {
        val currency = SearchResult.Currency(fromAmount = 12.0, fromCurrency = "USD", toCurrency = "INR", result = "1,000")
        val action = enterAction("12 usd in inr", listOf(currency), emptySet(), 1_000L)
        assertEquals(EnterAction.WebSearch, action)
    }

    @Test
    fun `enter asks Ponshi only when nothing else matched`() {
        val ask = SearchResult.AskAi("how far is the moon")
        assertEquals(EnterAction.AskAi("how far is the moon"), enterAction("how far is the moon", listOf(ask), emptySet(), 1_000L))
        // Two matches and the ask row: the web, as before.
        val many = listOf(link("Moon"), link("Moonlight"), SearchResult.AskAi("moon"))
        assertEquals(EnterAction.WebSearch, enterAction("moon", many, emptySet(), 1_000L))
        // One match and the ask row: open the match.
        assertEquals(EnterAction.OpenSingle, enterAction("moon", listOf(link("Moon"), SearchResult.AskAi("moon")), emptySet(), 1_000L))
    }

    @Test
    fun `a leading space or an empty field does nothing in every mode`() {
        EnterKey.entries.forEach { key ->
            assertEquals(EnterAction.None, enterAction(" spent 250 lunch", listOf(link("Maps")), emptySet(), 1_000L, key))
            assertEquals(EnterAction.None, enterAction("", listOf(link("Maps")), emptySet(), 1_000L, key))
        }
    }

    @Test
    fun `open first result opens the row nearest the field, and nothing does nothing`() {
        val maps = link("Maps")
        val results = listOf(maps, link("Mail"))
        assertEquals(EnterAction.OpenFirst(maps), enterAction("spent 250 lunch", results, emptySet(), 1_000L, EnterKey.FIRST))
        assertEquals(EnterAction.None, enterAction("m", listOf(SearchResult.ClipboardBack), emptySet(), 1_000L, EnterKey.FIRST))
        assertEquals(EnterAction.None, enterAction("spent 250 lunch", results, emptySet(), 1_000L, EnterKey.NOTHING))
    }

    @Test
    fun `the label says what enter will do`() {
        val spend = enter("spent 220 coffee")
        assertEquals("↵ Log ₹220", label(spend))
        assertEquals("↵ Search the web", label(EnterAction.WebSearch))
        assertEquals("↵ Ask Ponshi", label(EnterAction.AskAi("hi there")))
        assertEquals("↵ Open Maps", label(EnterAction.OpenSingle, listOf(link("Maps"), SearchResult.AskAi("ma"))))
        assertEquals("↵ Open Maps", label(EnterAction.OpenFirst(link("Maps"))))
        assertNull(label(EnterAction.None))
    }

    @Test
    fun `text enter would log holds back auto-open only while that log is on`() {
        assertFalse(mayAutoOpen("weight 72", emptySet(), 1_000L))
        assertTrue(mayAutoOpen("weight 72", setOf(SearchType.QUICK_LOGS), 1_000L))
        assertFalse(mayAutoOpen("spent 250 lunch", emptySet(), 1_000L))
        assertTrue(mayAutoOpen("spent 250 lunch", setOf(SearchType.SPEND_ON_ENTER), 1_000L))
        assertFalse(mayAutoOpen("gmail", setOf(SearchType.AUTO_OPEN), 1_000L))
    }

    @Test
    fun `when enter doesn't log spends, spend text may auto-open`() {
        assertTrue(mayAutoOpen("spent 250 lunch", emptySet(), 1_000L, EnterKey.FIRST))
        assertTrue(mayAutoOpen("spent 250 lunch", emptySet(), 1_000L, EnterKey.NOTHING))
    }
}
