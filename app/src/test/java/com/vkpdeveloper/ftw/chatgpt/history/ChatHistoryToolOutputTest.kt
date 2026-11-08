package com.vkpdeveloper.ftw.chatgpt.history

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Saved chats never hold raw spend data; a quick resume still gets it back (C20). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ChatHistoryToolOutputTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val spend = """{"ok":true,"data":{"spend_total":130488,"by_merchant":[{"merchant":"Swiggy","total":9200}]}}"""

    private fun record(id: String) = ChatHistoryRecord(
        id = id,
        title = "Budget check",
        createdAt = 1L,
        updatedAt = 2L,
        model = "m",
        reasoningEffort = "low",
        transcript = listOf(CodexInputItem.Message("user", "what did I spend?"), CodexInputItem.ToolResult("call-1", spend)),
        messages = emptyList(),
    )

    private fun savedText(id: String): String =
        app.filesDir.walkTopDown().single { it.name == "$id.json" && it.parentFile?.name == "ai" }.readText()

    private fun outputOf(record: ChatHistoryRecord?): String =
        JSONObject((record!!.transcript.last() as CodexInputItem.Raw).json).getString("output")

    @Test
    fun `the chat file has no raw output but a resume within the hour does`() = runBlocking {
        val history = ChatHistoryRepository(app)
        assertTrue(history.save(record("a")))

        assertFalse(savedText("a").contains("Swiggy"))
        assertEquals(spend, outputOf(ChatHistoryRepository(app).load("a")))
    }

    @Test
    fun `after an hour idle the model gets a stub and calls again`() = runBlocking {
        val history = ChatHistoryRepository(app)
        history.save(record("b"))
        File(app.noBackupFilesDir, "chat_tool_outputs/b.json").setLastModified(System.currentTimeMillis() - 2 * 60 * 60_000L)

        assertEquals(ToolOutputStash.STUB, outputOf(ChatHistoryRepository(app).load("b")))
    }

    @Test
    fun `chats saved before keep their order when stripped`() = runBlocking {
        val history = ChatHistoryRepository(app)
        history.save(record("old"))
        history.save(record("new"))
        // Files written before this change: raw output on disk.
        val dir = app.filesDir.walkTopDown().single { it.name == "ai" && it.isDirectory }
        listOf("old" to 1_000_000L, "new" to 2_000_000L).forEach { (id, time) ->
            val file = File(dir, "$id.json")
            file.writeText(JSONObject(file.readText()).apply {
                getJSONArray("transcript").getJSONObject(1).put("output", spend)
            }.toString())
            file.setLastModified(time)
        }

        ChatHistoryRepository(app).stripSavedToolOutputs()

        assertFalse(savedText("old").contains("Swiggy"))
        assertFalse(savedText("new").contains("Swiggy"))
        // Recency comes from the file time, so the rewrite puts each one back.
        assertEquals(1_000_000L, File(dir, "old.json").lastModified())
        assertEquals(2_000_000L, File(dir, "new.json").lastModified())
    }
}
