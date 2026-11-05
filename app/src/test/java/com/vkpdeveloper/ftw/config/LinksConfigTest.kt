package com.vkpdeveloper.ftw.config

import com.vkpdeveloper.ftw.links.SavedLink
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinksConfigTest {
    @Test
    fun `links survive config serialization in order`() {
        val links = listOf(
            SavedLink("a", "ftw", "https://github.com/vkpdeveloper/ftw"),
            SavedLink("b", "News", "https://news.ycombinator.com"),
        )
        val restored = AppConfig.fromJson(JSONObject(AppConfig(links = links).toJson().toString()))
        assertEquals(links, restored.links)
    }

    @Test
    fun `a file from before links leaves saved links alone, an empty list clears them`() {
        assertNull(AppConfig.fromJson(JSONObject("{}")).links)
        assertEquals(emptyList<SavedLink>(), AppConfig.fromJson(JSONObject("{\"links\":[]}")).links)
    }
}
