package com.vkpdeveloper.ftw.chatgpt.history

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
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
    fun `deleting a chat takes it out of the index`() = runBlocking {
        val history = ChatHistoryRepository(app)
        history.save(record("a", "Rent", 10))
        history.save(record("b", "Gym plan", 20))
        history.delete("a")
        assertEquals(listOf("b"), ChatHistoryRepository(app).cached().map { it.id })
    }
}
