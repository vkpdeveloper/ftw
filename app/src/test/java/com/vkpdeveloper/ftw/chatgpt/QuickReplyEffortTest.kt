package com.vkpdeveloper.ftw.chatgpt

import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import org.junit.Assert.assertEquals
import org.junit.Test

/** Short messages after a plain answer think less (C44). */
class QuickReplyEffortTest {
    private val efforts = listOf("low", "medium", "high")
    private fun user(text: String) = CodexInputItem.Message("user", text)
    private val answer = CodexInputItem.Raw("""{"type":"message","role":"assistant","content":[]}""")
    private val call = CodexInputItem.Raw("""{"type":"function_call","call_id":"c1","name":"get_spend_summary","arguments":"{}"}""")

    @Test
    fun `thanks after a plain answer is low`() {
        val transcript = listOf(user("how do I boil an egg properly?"), answer, user("thanks!"))
        assertEquals("low", quickReplyEffort(transcript, "medium", efforts))
    }

    @Test
    fun `a long question keeps the chat's effort`() {
        val transcript = listOf(user("compare my spending this month with last month by category"))
        assertEquals("high", quickReplyEffort(transcript, "high", efforts))
    }

    @Test
    fun `a short follow-up to a turn with tools keeps the chat's effort`() {
        val transcript = listOf(
            user("what did I spend?"), call, CodexInputItem.ToolResult("c1", "{}"), answer, user("and food?"),
        )
        assertEquals("medium", quickReplyEffort(transcript, "medium", efforts))
    }

    @Test
    fun `a model without low keeps its effort`() {
        assertEquals("medium", quickReplyEffort(listOf(user("ok")), "medium", listOf("medium", "high")))
    }
}
