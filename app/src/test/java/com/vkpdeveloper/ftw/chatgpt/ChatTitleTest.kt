package com.vkpdeveloper.ftw.chatgpt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatTitleTest {
    @Test
    fun `title generation uses luna at low reasoning`() {
        assertEquals("gpt-5.6-luna", CHAT_TITLE_MODEL)
        assertEquals("low", CHAT_TITLE_REASONING_EFFORT)
    }

    @Test
    fun `generated title removes model formatting`() {
        assertEquals(
            "Plan the August Product Launch",
            normalizeGeneratedChatTitle("  Title: **Plan the August Product Launch**  \nExtra text"),
        )
    }

    @Test
    fun `generated title is capped at fifteen words`() {
        val title = normalizeGeneratedChatTitle(
            "one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen",
        )

        assertEquals(CHAT_TITLE_MAX_WORDS, title?.split(' ')?.size)
        assertEquals(
            "one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen",
            title,
        )
    }

    @Test
    fun `blank generated title is rejected`() {
        assertNull(normalizeGeneratedChatTitle("  \n  "))
    }
}
