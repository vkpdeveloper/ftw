package com.vkpdeveloper.ftw.chatgpt.history

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.chatgpt.ChatGptMessageUi
import com.vkpdeveloper.ftw.chatgpt.attachments.ChatAttachment
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Sent photos and files come back with a reopened chat; chats from before attachments still open. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ChatHistoryAttachmentTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val photo = ChatAttachment("0b1e4c2a-1111.jpg", ChatAttachment.Kind.IMAGE, "IMG_1.jpg", 1000, 800, 600)

    private fun aiDir(): File = app.filesDir.walkTopDown().first { it.isDirectory && it.name == "ai" }

    @Test
    fun `attachments survive a save and reload as references`() = runBlocking {
        val history = ChatHistoryRepository(app)
        val record = ChatHistoryRecord(
            id = "with-photo",
            title = "Photo",
            createdAt = 1L,
            updatedAt = 2L,
            model = "m",
            reasoningEffort = "low",
            transcript = listOf(CodexInputItem.Message("user", "", listOf(photo))),
            messages = listOf(ChatGptMessageUi("m1", ChatGptMessageUi.Role.USER, "", attachments = listOf(photo))),
        )
        assertTrue(history.save(record))

        val saved = File(aiDir(), "with-photo.json").readText()
        assertTrue(saved.contains("ftw-attachment:${photo.id}"))
        assertFalse(saved.contains("base64"))

        val loaded = ChatHistoryRepository(app).load("with-photo")!!
        assertEquals(listOf(photo), loaded.messages.single().attachments)
        assertTrue((loaded.transcript.single() as CodexInputItem.Raw).json.contains("ftw-attachment:${photo.id}"))
    }

    @Test
    fun `a chat saved before attachments still loads`() = runBlocking {
        val history = ChatHistoryRepository(app)
        // Creates the folder the way a normal save does.
        history.save(
            ChatHistoryRecord("seed", "s", 1L, 1L, "m", "low", transcript = emptyList(), messages = emptyList()),
        )
        File(aiDir(), "old.json").writeText(
            """{"id":"old","title":"Old chat","createdAt":1,"updatedAt":2,"model":"m","reasoningEffort":"low",""" +
                """"transcript":[{"type":"message","role":"user","content":[{"type":"input_text","text":"hey"}]}],""" +
                """"messages":[{"role":"USER","text":"hey","createdAt":1},{"role":"ASSISTANT","text":"hi","createdAt":2}]}""",
        )

        val loaded = ChatHistoryRepository(app).load("old")!!
        assertEquals(listOf("hey", "hi"), loaded.messages.map { it.text })
        assertTrue(loaded.messages.all { it.attachments.isEmpty() })
    }
}
