package com.vkpdeveloper.ftw.config

import com.vkpdeveloper.ftw.data.EnterKey
import com.vkpdeveloper.ftw.data.SearchType
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchConfigTest {
    @Test
    fun `a file from before search types reads with everything on`() {
        val old = """{"search":{"shortcutsEnabled":false,"shortcutScope":"all"}}"""
        val search = AppConfig.fromJson(JSONObject(old)).search
        assertEquals(emptySet<SearchType>(), search.typesOff)
        assertEquals(false, search.shortcutsEnabled)
    }

    @Test
    fun `types turned off survive config serialization, unknown ones are dropped`() {
        val search = SearchConfig(typesOff = setOf(SearchType.CALCULATOR, SearchType.WEB_ON_ENTER))
        val restored = AppConfig.fromJson(JSONObject(AppConfig(search = search).toJson().toString()))
        assertEquals(search, restored.search)

        val withUnknown = """{"search":{"typesOff":["calculator","teleport"]}}"""
        assertEquals(setOf(SearchType.CALCULATOR), AppConfig.fromJson(JSONObject(withUnknown)).search.typesOff)
    }

    @Test
    fun `the enter key survives config serialization, and old or unknown values read as smart`() {
        val search = SearchConfig(enterKey = EnterKey.FIRST)
        val restored = AppConfig.fromJson(JSONObject(AppConfig(search = search).toJson().toString()))
        assertEquals(EnterKey.FIRST, restored.search.enterKey)

        assertEquals(EnterKey.SMART, AppConfig.fromJson(JSONObject("""{"search":{}}""")).search.enterKey)
        assertEquals(EnterKey.SMART, AppConfig.fromJson(JSONObject("""{"search":{"enterKey":"teleport"}}""")).search.enterKey)
    }
}
