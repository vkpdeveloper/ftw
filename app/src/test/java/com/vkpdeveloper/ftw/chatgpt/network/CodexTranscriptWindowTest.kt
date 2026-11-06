package com.vkpdeveloper.ftw.chatgpt.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The send window cuts on size as well as item count (C41). */
class CodexTranscriptWindowTest {
    private fun user(text: String = "question") = CodexInputItem.Message("user", text)
    private fun output(chars: Int) = CodexInputItem.ToolResult("call", "x".repeat(chars))

    @Test
    fun `big tool outputs cut the window long before 100 items, at a user turn`() {
        // Six turns of a question and a 40k-char (10k-token) tool page each.
        val transcript = (1..6).flatMap { listOf(user("turn $it"), output(40_000)) }
        val budget = 40_000L

        val start = CodexTranscriptWindow.nextStart(transcript, 0, budget)

        assertTrue(transcript[start].isUserMessage())
        val kept = transcript.drop(start).sumOf(CodexTranscriptWindow::estimatedTokens)
        assertTrue("kept $kept", kept <= (budget * CodexTranscriptWindow.KEEP_SHARE).toLong())
        assertEquals(8, start)

        // Unknown context size: only the item rule applies.
        assertEquals(0, CodexTranscriptWindow.nextStart(transcript, 0, null))
    }

    @Test
    fun `the start stays put until the window fills again`() {
        val transcript = (1..6).flatMap { listOf(user(), output(40_000)) }.toMutableList()
        val start = CodexTranscriptWindow.nextStart(transcript, 0, 40_000)

        transcript += user()
        transcript += output(4_000)
        assertEquals(start, CodexTranscriptWindow.nextStart(transcript, start, 40_000))
    }

    @Test
    fun `a photo counts as a flat cost, not its data url length`() {
        val photo = CodexInputItem.Raw(
            """{"type":"message","role":"user","content":[{"type":"input_text","text":"what is this"},""" +
                """{"type":"input_image","image_url":"data:image/jpeg;base64,${"A".repeat(400_000)}"}]}""",
        )
        val tokens = CodexTranscriptWindow.estimatedTokens(photo)
        assertTrue("$tokens", tokens in CodexTranscriptWindow.IMAGE_TOKENS..CodexTranscriptWindow.IMAGE_TOKENS + 100L)
    }

    @Test
    fun `the budget is 60 percent of the model context`() {
        assertEquals(240_000L, CodexTranscriptWindow.budget(400_000))
        assertEquals(null, CodexTranscriptWindow.budget(null))
    }
}
