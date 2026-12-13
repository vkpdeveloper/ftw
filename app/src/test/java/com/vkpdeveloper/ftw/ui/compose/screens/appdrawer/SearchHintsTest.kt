package com.vkpdeveloper.ftw.ui.compose.screens.appdrawer

import com.vkpdeveloper.ftw.data.EnterKey
import com.vkpdeveloper.ftw.data.SearchType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class SearchHintsTest {
    private val day = 24L * 60 * 60 * 1000
    private val installed = 1_000_000L

    @Test
    fun `each open shows the next example, for the first two weeks only`() {
        val all = SearchHints.examples(emptySet(), EnterKey.SMART)
        assertEquals(4, all.size)
        assertEquals(all[0], SearchHints.pick(0, installed, installed + day, emptySet(), EnterKey.SMART))
        assertEquals(all[1], SearchHints.pick(1, installed, installed + day, emptySet(), EnterKey.SMART))
        assertEquals(all[0], SearchHints.pick(4, installed, installed + day, emptySet(), EnterKey.SMART))
        assertNull(SearchHints.pick(0, installed, installed + SearchHints.DAYS * day, emptySet(), EnterKey.SMART))
    }

    @Test
    fun `an unknown first open counts as new`() {
        assertEquals(SearchHints.examples(emptySet(), EnterKey.SMART)[0], SearchHints.pick(0, 0L, 5L, emptySet(), EnterKey.SMART))
    }

    @Test
    fun `examples for types turned off, or a spend enter won't log, are left out`() {
        val examples = SearchHints.examples(setOf(SearchType.CURRENCY, SearchType.TIME_ZONES), EnterKey.FIRST)
        assertEquals(listOf("Try: dnd on"), examples)
        assertFalse(SearchHints.examples(setOf(SearchType.SPEND_ON_ENTER), EnterKey.SMART).any { it.contains("coffee") })
        val nothing = setOf(SearchType.CURRENCY, SearchType.TIME_ZONES, SearchType.CONTROLS)
        assertNull(SearchHints.pick(0, installed, installed, nothing, EnterKey.NOTHING))
    }
}
