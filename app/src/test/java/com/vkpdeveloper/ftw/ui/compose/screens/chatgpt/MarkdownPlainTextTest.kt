package com.vkpdeveloper.ftw.ui.compose.screens.chatgpt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class MarkdownPlainTextTest {
    @Test
    fun `copy drops markdown marks`() {
        assertEquals(
            "You've spent ₹1,30,488 this month, mostly on food.",
            markdownPlainText("You've spent **₹1,30,488** this month, mostly on *food*."),
        )
    }

    @Test
    fun `lists and tables stay readable`() {
        val plain = markdownPlainText(
            """
            |Top spends:
            |
            |- **Rent** ₹40,000
            |- Food ₹9,200
            |
            || Month | Spent |
            ||---|---|
            || Oct | ₹1.2L |
            """.trimMargin(),
        )
        assertFalse(plain.contains("**"))
        assertFalse(plain.contains("|---"))
        listOf("Rent ₹40,000", "Food ₹9,200", "Oct", "₹1.2L").forEach { assert(it in plain) { "missing $it in $plain" } }
    }
}
