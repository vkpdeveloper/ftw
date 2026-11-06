package com.vkpdeveloper.ftw.index

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IndexTextTest {
    @Test
    fun `questions become search words without filler`() {
        assertEquals(listOf("write", "pune"), IndexText.terms("What did I write about Pune?"))
        assertEquals("trip* pune*", IndexText.match(listOf("trip", "pune"), all = true))
        assertEquals("trip* OR pune*", IndexText.match(listOf("trip", "pune"), all = false))
        assertNull(IndexText.match(emptyList(), all = true))
    }

    @Test
    fun `log lines are one piece each, titled by kind and day`() {
        val text = """
            {"at":"2026-10-12T21:04:00+0530","kind":"journal","note":"Booked the Pune trip for December"}
            {"at":"2026-10-13T08:00:00+0530","kind":"journal"}
            not json
        """.trimIndent()
        val docs = IndexText.docs("logs/journal/2026-W41.jsonl", text, modified = 0)
        assertEquals(1, docs.size)
        assertEquals("journal, 12 Oct", docs[0].title)
        assertEquals("Booked the Pune trip for December", docs[0].body)
        assertEquals("file", docs[0].source)
    }

    @Test
    fun `reports split by paragraph into bounded pieces`() {
        val para = "word ".repeat(80).trim()
        val docs = IndexText.docs("reports/october-spend.md", "$para\n\n$para\n\n$para", modified = 5)
        assertEquals(3, docs.size)
        assertEquals("october spend", docs[0].title)
        assertTrue(docs.all { it.at == 5L })
    }

    @Test
    fun `only the user's own words are read`() {
        assertTrue(IndexText.wanted("memory.md"))
        assertTrue(IndexText.wanted("logs/journal/2026-W41.jsonl"))
        assertTrue(IndexText.wanted("reports/october.md"))
        assertFalse(IndexText.wanted("config.json"))
        assertFalse(IndexText.wanted("ai/123.json"))
        assertFalse(IndexText.wanted("finance/budget.json"))
    }

    @Test
    fun `snippet centres on the first word found`() {
        val body = "a ".repeat(200) + "the Pune trip is booked " + "b ".repeat(200)
        val snippet = IndexText.snippet(body, listOf("pune"), width = 40)
        assertTrue(snippet, "Pune" in snippet)
        assertTrue(snippet.startsWith("...") && snippet.endsWith("..."))
        assertEquals("short text", IndexText.snippet("short   text", listOf("x")))
    }
}
