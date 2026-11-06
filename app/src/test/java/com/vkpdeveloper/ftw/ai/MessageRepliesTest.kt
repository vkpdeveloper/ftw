package com.vkpdeveloper.ftw.ai

import com.vkpdeveloper.ftw.ai.voice.MessageReplies
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageRepliesTest {
    @Test
    fun `a spoken name finds the chat or the person who wrote last`() {
        assertTrue(MessageReplies.matches("priya", "Priya Sharma", "Priya Sharma"))
        assertTrue(MessageReplies.matches("Priya", "Family", "Priya"))
        assertFalse(MessageReplies.matches("priya", "Rahul", "Rahul"))
        // One letter matches nearly every chat; never guess who gets a message.
        assertFalse(MessageReplies.matches("p", "Priya", "Priya"))
    }
}
