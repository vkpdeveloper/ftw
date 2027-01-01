package com.vkpdeveloper.ftw.chatgpt.history

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.chatgpt.ChatGptMessageUi
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.data.Prefs
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** History shows from a small index at once and only reads chat files that changed. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ChatHistoryIndexTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun record(id: String, title: String, updatedAt: Long) = ChatHistoryRecord(
        id = id,
        title = title,
        createdAt = 1L,
        updatedAt = updatedAt,
        model = "m",
        reasoningEffort = "low",
        transcript = listOf(CodexInputItem.Message("user", "hi")),
        messages = emptyList(),
    )

    private fun file(id: String): File =
        app.filesDir.walkTopDown().single { it.name == "$id.json" && it.parentFile?.name == "ai" }

    @Test
    fun `a new process lists every chat without opening a chat file`() = runBlocking {
        val history = ChatHistoryRepository(app)
        history.save(record("a", "Rent", 10))
        history.save(record("b", "Gym plan", 20))
        // Unreadable files prove the rows come from the index alone.
        file("a").writeText("not json")
        file("b").writeText("not json")

        val rows = ChatHistoryRepository(app).cached()
        assertEquals(listOf("Gym plan", "Rent"), rows.map { it.title })
    }

    @Test
    fun `a refresh reads changed and new chats and drops deleted ones`() = runBlocking {
        val history = ChatHistoryRepository(app)
        history.save(record("a", "Rent", 10))
        history.save(record("b", "Gym plan", 20))
        history.save(record("c", "Trip", 30))

        // Another device synced a rename of b, c was deleted, d arrived.
        val b = file("b")
        b.writeText(JSONObject(b.readText()).put("title", "Leg day").toString())
        b.setLastModified(b.lastModified() + 10_000)
        file("c").delete()
        val d = File(file("a").parentFile, "d.json")
        d.writeText(JSONObject().put("id", "d").put("title", "Pasta").put("updatedAt", 40).toString())

        val fresh = ChatHistoryRepository(app)
        var early = emptyList<ChatHistoryMeta>()
        val rows = fresh.refresh { early = it }
        assertEquals(listOf("Pasta", "Leg day", "Rent"), rows.map { it.title })
        assertEquals(emptyList<ChatHistoryMeta>(), early)
        // The index now holds the refreshed list for the next open.
        assertEquals(rows, ChatHistoryRepository(app).cached())
    }

    @Test
    fun `rows carry the first line of the last answer, and search shows the line that matched`() = runBlocking {
        val history = ChatHistoryRepository(app)
        history.save(
            record("a", "Weekend in Pune", 10).copy(
                messages = listOf(
                    ChatGptMessageUi("1", ChatGptMessageUi.Role.USER, "Where to eat?"),
                    ChatGptMessageUi("2", ChatGptMessageUi.Role.ASSISTANT, "**Try** the misal at Bedekar.\nThen walk to the fort."),
                ),
            ),
        )
        assertEquals("Try the misal at Bedekar.", ChatHistoryRepository(app).cached().single().preview)

        val hit = ChatHistoryRepository(app).search("MISAL").single()
        assertEquals("misal", hit.preview.substring(hit.highlight!!.first, hit.highlight!!.last + 1))
    }

    @Test
    fun `search finds a message saved after the first search`() = runBlocking {
        val history = ChatHistoryRepository(app)
        val question = ChatGptMessageUi("1", ChatGptMessageUi.Role.USER, "When is it due?")
        val answer = ChatGptMessageUi("2", ChatGptMessageUi.Role.ASSISTANT, "On the 5th, by **bank transfer**.")
        history.save(record("a", "Rent", 10).copy(messages = listOf(question)))
        assertEquals(listOf("a"), history.search("due").map { it.id })
        assertEquals(emptyList<ChatHistoryMeta>(), history.search("bank transfer"))

        history.save(record("a", "Rent", 20).copy(messages = listOf(question, answer)))
        assertEquals(listOf("a"), history.search("bank transfer").map { it.id })
    }

    @Test
    fun `an index from before previews is read again once`() = runBlocking {
        ChatHistoryRepository(app).save(
            record("a", "Rent", 10).copy(
                messages = listOf(ChatGptMessageUi("1", ChatGptMessageUi.Role.ASSISTANT, "Paid on the 5th.")),
            ),
        )
        val index = File(app.filesDir, "chat_history_index.json")
        index.writeText("""[{"id":"a","title":"Rent","updatedAt":10,"modified":${file("a").lastModified()}}]""")

        assertEquals("Paid on the 5th.", ChatHistoryRepository(app).refresh().single().preview)
    }

    @Test
    fun `a snippet keeps the match and marks where it was cut`() {
        val text = "first line\n" + "a".repeat(50) + " misal " + "b".repeat(80) + "\nlast line"
        val (line, at) = ChatHistoryRepository.snippet(text, text.indexOf("misal"), 5)
        assertEquals("misal", line.substring(at.first, at.last + 1))
        assertTrue(line.startsWith("...") && line.endsWith("..."))
        assertFalse(line.contains("line"))
    }

    @Test
    fun `deleting a chat takes it out of the index`() = runBlocking {
        val history = ChatHistoryRepository(app)
        history.save(record("a", "Rent", 10))
        history.save(record("b", "Gym plan", 20))
        history.delete("a")
        assertEquals(listOf("b"), ChatHistoryRepository(app).cached().map { it.id })
    }

    @Test
    fun `a chat file deleted or replaced from outside still loads and saves`() = runBlocking {
        val history = ChatHistoryRepository(app)
        history.save(record("a", "Rent", 10))
        val file = file("a")
        val synced = JSONObject(file.readText()).put("title", "Rent for May").toString()

        file.delete()
        assertNull(history.load("a"))
        file.writeText(synced)
        assertEquals("Rent for May", history.load("a")?.title)

        file.delete()
        assertTrue(history.save(record("a", "Rent for June", 20)))
        assertEquals("Rent for June", JSONObject(file.readText()).getString("title"))
        assertEquals("Rent for June", history.load("a")?.title)
    }

    @Test
    fun `picking another folder forgets where the chats were`() = runBlocking {
        val history = ChatHistoryRepository(app)
        history.save(record("a", "Rent", 10))
        // No app answers for this folder, so nothing can be saved or read there.
        Prefs(app).moneyLogDirectoryUri = "content://nobody/tree/root"

        assertFalse(history.save(record("a", "Rent for June", 20)))
        assertNull(history.load("a"))
        assertEquals("Rent", JSONObject(file("a").readText()).getString("title"))
    }
}
