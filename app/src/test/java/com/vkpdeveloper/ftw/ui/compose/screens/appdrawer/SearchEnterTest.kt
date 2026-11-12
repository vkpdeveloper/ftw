package com.vkpdeveloper.ftw.ui.compose.screens.appdrawer

import com.vkpdeveloper.ftw.data.SearchType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchEnterTest {
    private fun enter(query: String, vararg off: SearchType) =
        enterAction(query, results = emptyList(), off = off.toSet(), now = 1_000L)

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
    fun `text enter would log holds back auto-open only while that log is on`() {
        assertFalse(mayAutoOpen("weight 72", emptySet(), 1_000L))
        assertTrue(mayAutoOpen("weight 72", setOf(SearchType.QUICK_LOGS), 1_000L))
        assertFalse(mayAutoOpen("spent 250 lunch", emptySet(), 1_000L))
        assertTrue(mayAutoOpen("spent 250 lunch", setOf(SearchType.SPEND_ON_ENTER), 1_000L))
        assertFalse(mayAutoOpen("gmail", setOf(SearchType.AUTO_OPEN), 1_000L))
    }
}
