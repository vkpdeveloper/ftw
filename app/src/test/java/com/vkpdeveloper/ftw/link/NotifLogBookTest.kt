package com.vkpdeveloper.ftw.link

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotifLogBookTest {
    private val book = NotifLogBook("log")

    private fun plain(key: String, text: String, time: Long = 1, pkg: String = "app") =
        JSONObject().put("key", key).put("pkg", pkg).put("title", "Priya").put("text", text).put("time", time)

    private fun chat(key: String, vararg messages: Pair<Long, String>, pkg: String = "chat") =
        JSONObject().put("key", key).put("pkg", pkg).put("title", "Priya").put("text", messages.last().second).put(
            "messages",
            JSONArray().apply { messages.forEach { (time, text) -> put(JSONObject().put("sender", "Priya").put("text", text).put("time", time)) } },
        )

    private fun said(book: NotifLogBook = this.book, after: Long = 0) = book.after(after).map { row ->
        row.value.optJSONArray("messages")?.let { m -> (0 until m.length()).joinToString("|") { m.getJSONObject(it).getString("text") } } ?: row.value.getString("text")
    }

    @Test
    fun `a re-post that reads the same adds nothing, new words are a new row`() {
        assertNotNull(book.add(plain("a", "One"), 1))
        assertNull(book.add(plain("a", "One", time = 99), 2))
        assertNotNull(book.add(plain("a", "Two"), 3))
        assertEquals(listOf("One", "Two"), said())
    }

    @Test
    fun `a chat that grows waits as one row`() {
        book.add(chat("w", 1L to "hi"), 1)
        book.add(chat("w", 1L to "hi", 2L to "there"), 2)
        book.add(chat("w", 1L to "hi", 2L to "there", 3L to "you"), 3)
        assertEquals(listOf("hi|there|you"), said())
        assertEquals(3, book.after(0).single().n)
    }

    @Test
    fun `the row before a delete for everyone stays`() {
        book.add(chat("w", 1L to "hi", 2L to "the secret"), 1)
        book.add(chat("w", 1L to "hi", 2L to "This message was deleted"), 2)
        book.add(chat("w", 1L to "hi", 2L to "This message was deleted", 3L to "ok"), 3)
        assertEquals(listOf("hi|the secret", "hi|This message was deleted|ok"), said())
    }

    @Test
    fun `chats and other notifications do not take each other's place`() {
        book.add(chat("w1", 1L to "hi"), 1)
        book.add(chat("w2", 1L to "hi", 2L to "there"), 2)
        assertEquals(listOf("hi", "hi|there"), said())
    }

    @Test
    fun `the same words twice are two messages`() {
        val lines = { list: List<String> -> plain("i", "count").put("lines", JSONArray(list)) }
        book.add(lines(listOf("ok", "ok")), 1)
        assertNotNull(book.add(lines(listOf("ok")), 2))
        assertEquals(2, book.size)
    }

    @Test
    fun `only the newest step of a progress bar waits`() {
        for (i in 1..20) book.add(plain("d", "$i%").put(NotifLogBook.PROGRESS, true), i.toLong())
        book.add(plain("d", "Downloaded"), 21)
        assertEquals(listOf("20%", "Downloaded"), said())
    }

    @Test
    fun `one that never stops changing has a bounded number of rows`() {
        for (i in 1..500) book.add(plain("t", "tick $i"), i.toLong())
        assertEquals(60, book.size)
        assertEquals("tick 500", said().last())
    }

    @Test
    fun `rows go once every computer has them, and come after a number`() {
        for (i in 1..4) book.add(plain("k$i", "Text $i"), i.toLong())
        assertEquals(listOf("Text 3", "Text 4"), said(after = 2))
        assertTrue(book.drop(3))
        assertFalse(book.drop(3))
        assertEquals(listOf("Text 4"), said())
        // Posted again after its row went: still nothing new.
        assertNull(book.add(plain("k1", "Text 1"), 9))
    }

    @Test
    fun `a page stops at its size but always holds one`() {
        for (i in 1..4) book.add(plain("k$i", "x".repeat(1_000)), i.toLong())
        assertEquals(1, book.after(0, maxChars = 10).size)
        assertEquals(2, book.after(0, maxChars = 2_300).size)
        assertEquals(4, book.after(0).size)
    }

    @Test
    fun `what is held back is handed out once it is let go`() {
        book.add(plain("a", "Free"), 1)
        book.add(plain("b", "Held", pkg = "social"), 2, held = true)
        assertEquals(listOf("Free"), said())
        // Everything so far is taken; the held one still waits.
        book.drop(book.last)
        assertTrue(book.release { true }.isEmpty())
        assertEquals(1, book.release { false }.size)
        assertEquals(listOf("Held"), said(after = 1))
    }

    @Test
    fun `old rows and too many go, oldest first`() {
        val small = NotifLogBook("log", maxChars = 500, keepMs = 1_000)
        for (i in 1..20) small.add(plain("k$i", "Text $i"), i.toLong())
        assertTrue(small.liveChars <= 500)
        assertEquals("Text 20", said(small).last())
        assertTrue(small.trim(5_000))
        assertEquals(0, small.size)
    }

    @Test
    fun `it reads back from its lines, a torn last one aside`() {
        book.add(chat("w", 1L to "hi"), 1)
        book.add(plain("b", "Held", pkg = "social"), 2, held = true)
        val lines = ArrayList(book.toLines())
        lines += book.add(chat("w", 1L to "hi", 2L to "there"), 3)!!.toLine()
        lines += book.release { false }.single().toLine()
        lines += """{"n":9,"at":4,"v":{"key":"z","te"""
        assertEquals("log", NotifLogBook.nameIn(lines.first()))
        val again = NotifLogBook("log").apply { lines.forEach(::restore) }
        assertEquals(said(), said(again))
        assertEquals(book.last, again.last)
        assertNull(again.add(chat("w", 1L to "hi", 2L to "there"), 5))
    }

    @Test
    fun `numbers go on after everything was taken`() {
        book.add(plain("a", "One"), 1)
        book.drop(1)
        val again = NotifLogBook("log").apply { book.toLines().forEach(::restore) }
        assertEquals(2, again.add(plain("a", "Two"), 2)!!.n)
    }

    @Test
    fun `a file that is not one has no name`() {
        assertNull(NotifLogBook.nameIn("nonsense"))
        assertNull(NotifLogBook.nameIn("""{"n":1}"""))
    }
}
