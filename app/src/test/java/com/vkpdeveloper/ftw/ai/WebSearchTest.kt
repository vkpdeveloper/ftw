package com.vkpdeveloper.ftw.ai

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebSearchTest {
    @Test
    fun `cited urls come from url_citation annotations, deduped in order`() {
        val annotations = JSONArray()
            .put(JSONObject().put("type", "url_citation").put("url", "https://bmrc.co.in/a"))
            .put(JSONObject().put("type", "file_citation").put("url", "https://ignored.example"))
            .put(JSONObject().put("type", "url_citation").put("url", "https://www.thehindu.com/b"))
            .put(JSONObject().put("type", "url_citation").put("url", "https://bmrc.co.in/a"))
        val item = JSONObject().put("type", "message").put(
            "content",
            JSONArray().put(JSONObject().put("type", "output_text").put("annotations", annotations)),
        )
        assertEquals(listOf("https://bmrc.co.in/a", "https://www.thehindu.com/b"), WebSearch.citedUrls(item))
        assertEquals(emptyList<String>(), WebSearch.citedUrls(JSONObject().put("type", "reasoning")))
    }

    @Test
    fun `sources show as bare domains`() {
        assertEquals("thehindu.com", WebSearch.domain("https://www.thehindu.com/news?x=1"))
        assertEquals("bmrc.co.in", WebSearch.domain("http://bmrc.co.in"))
    }

    @Test
    fun `only tool support errors drop web search`() {
        assertTrue(WebSearch.rejects("Unsupported tool type: web_search"))
        assertTrue(WebSearch.rejects("Tool 'web_search_preview' is not supported with this model"))
        assertFalse(WebSearch.rejects("Your usage limit was reached"))
    }
}
