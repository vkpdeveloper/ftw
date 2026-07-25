package com.vkpdeveloper.ftw.tasks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Model output is not a contract — it's asked for a JSON array and usually
 * obliges, but wrapping prose, code fences, markdown lists and truncation all
 * happen. Anything the parser can't read becomes a lost task, so the tolerated
 * shapes are worth pinning down.
 */
class TaskPlanParserTest {

    @Test
    fun `reads a plain json array`() {
        val parsed = TaskPlanParser.parse("""["Finish the deck", "Call the dentist"]""", limit = 8)
        assertEquals(listOf("Finish the deck", "Call the dentist"), parsed)
    }

    @Test
    fun `reads an array wrapped in a code fence`() {
        val raw = """
            Here you go:
            ```json
            ["Finish the deck", "Call the dentist"]
            ```
        """.trimIndent()
        assertEquals(listOf("Finish the deck", "Call the dentist"), TaskPlanParser.parse(raw, limit = 8))
    }

    @Test
    fun `handles escapes inside strings`() {
        val parsed = TaskPlanParser.parse("""["Reply to \"the boss\"", "Line\nbreak"]""", limit = 8)
        assertEquals(listOf("""Reply to "the boss"""", "Line\nbreak"), parsed)
    }

    @Test
    fun `brackets inside a string do not end the array`() {
        val parsed = TaskPlanParser.parse("""["Fix the [urgent] bug", "Ship it"]""", limit = 8)
        assertEquals(listOf("Fix the [urgent] bug", "Ship it"), parsed)
    }

    @Test
    fun `keeps what was read when the array is truncated`() {
        val parsed = TaskPlanParser.parse("""["Finish the deck", "Call the den""", limit = 8)
        assertEquals(listOf("Finish the deck"), parsed)
    }

    @Test
    fun `falls back to markdown list lines`() {
        val raw = """
            - Finish the deck
            - Call the dentist
            * Pick up the kids
        """.trimIndent()
        assertEquals(
            listOf("Finish the deck", "Call the dentist", "Pick up the kids"),
            TaskPlanParser.parse(raw, limit = 8),
        )
    }

    @Test
    fun `falls back to a numbered list`() {
        val raw = "1. Finish the deck\n2) Call the dentist"
        assertEquals(listOf("Finish the deck", "Call the dentist"), TaskPlanParser.parse(raw, limit = 8))
    }

    @Test
    fun `drops duplicates case insensitively`() {
        val parsed = TaskPlanParser.parse("""["Call mom", "call MOM", "Buy milk"]""", limit = 8)
        assertEquals(listOf("Call mom", "Buy milk"), parsed)
    }

    @Test
    fun `strips a trailing period`() {
        assertEquals(listOf("Call the dentist"), TaskPlanParser.parse("""["Call the dentist."]""", limit = 8))
    }

    @Test
    fun `honours the limit`() {
        val raw = """["a", "b", "c", "d", "e"]"""
        assertEquals(listOf("a", "b", "c"), TaskPlanParser.parse(raw, limit = 3))
    }

    @Test
    fun `caps each entry at the task text limit`() {
        val long = "x".repeat(TaskItem.MAX_TEXT_LENGTH + 50)
        val parsed = TaskPlanParser.parse("""["$long"]""", limit = 8)
        assertEquals(1, parsed.size)
        assertEquals(TaskItem.MAX_TEXT_LENGTH, parsed.first().length)
    }

    @Test
    fun `blank or unusable output yields nothing`() {
        assertTrue(TaskPlanParser.parse("", limit = 8).isEmpty())
        assertTrue(TaskPlanParser.parse("   ", limit = 8).isEmpty())
        assertTrue(TaskPlanParser.parse("""["", "   "]""", limit = 8).isEmpty())
    }

    @Test
    fun `a single element array is kept`() {
        // One task in, one task out — the composer routes short lines locally,
        // but a long single-clause description still reaches the model.
        assertEquals(listOf("Finish the deck"), TaskPlanParser.parse("""["Finish the deck"]""", limit = 8))
    }

    @Test
    fun `an empty array yields nothing so the caller can fall back`() {
        assertTrue(TaskPlanParser.parse("[]", limit = 8).isEmpty())
    }

    @Test
    fun `a zero limit yields nothing`() {
        assertTrue(TaskPlanParser.parse("""["Finish the deck"]""", limit = 0).isEmpty())
    }
}
