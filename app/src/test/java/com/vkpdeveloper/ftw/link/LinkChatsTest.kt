package com.vkpdeveloper.ftw.link

import android.app.Application
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.chatgpt.ChatGptMessageUi
import com.vkpdeveloper.ftw.chatgpt.attachments.ChatAttachment
import com.vkpdeveloper.ftw.chatgpt.attachments.ChatAttachmentStore
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LinkChatsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val photo = ChatAttachment("0b1e4c2a-photo.jpg", ChatAttachment.Kind.IMAGE, "IMG_1.jpg", 4, 800, 600)

    @Test
    fun `a chat sent from the computer carries attachment bytes, not references`() = runBlocking {
        val bytes = byteArrayOf(1, 2, 3, 4)
        ChatAttachmentStore(app).file(photo.id).apply { parentFile?.mkdirs() }.writeBytes(bytes)
        val message = CodexInputItem.Message("user", "what is this?", listOf(photo))
        // A chat reloaded from its file holds the same message as raw JSON.
        val transcript = listOf(message, CodexInputItem.Raw(message.toJson().toString()))

        // org.json writes "/" as "\/".
        val input = LinkChats.requestInput(app, transcript, 0).joinToString { it.toJson().toString() }.replace("\\/", "/")

        val dataUrl = "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
        assertEquals(2, input.split(dataUrl).size - 1)
        assertFalse(input.contains("ftw-attachment:"))
    }

    @Test
    fun `a saved chat reads on the computer as the phone shows it`() {
        val messages = listOf(
            ChatGptMessageUi("u", ChatGptMessageUi.Role.USER, "look", attachments = listOf(photo)),
            ChatGptMessageUi("t", ChatGptMessageUi.Role.THOUGHT, "**Looking closer** a bright photo"),
            ChatGptMessageUi("k", ChatGptMessageUi.Role.TOOL, "", toolName = "get_steps", toolStatus = ChatGptMessageUi.ToolStatus.FAILED),
            ChatGptMessageUi("m", ChatGptMessageUi.Role.TOOL, "", toolName = "suggest_memory", toolStatus = ChatGptMessageUi.ToolStatus.COMPLETE),
            ChatGptMessageUi("a", ChatGptMessageUi.Role.ASSISTANT, "nice one"),
            ChatGptMessageUi("a:1", ChatGptMessageUi.Role.ASSISTANT, "where was it?"),
        )

        val json = LinkChats.messagesJson(messages)

        assertEquals(listOf("user", "step", "step", "assistant", "assistant"), (0 until json.length()).map { json.getJSONObject(it).getString("role") })
        val attachment = json.getJSONObject(0).getJSONArray("attachments").getJSONObject(0)
        assertEquals(photo.id, attachment.getString("id"))
        assertEquals("image", attachment.getString("kind"))
        assertEquals("IMG_1.jpg", attachment.getString("name"))
        val thought = json.getJSONObject(1)
        assertEquals("Looking closer", thought.getString("label"))
        assertEquals("a bright photo", thought.getString("detail"))
        val tool = json.getJSONObject(2)
        assertEquals("failed", tool.getString("state"))
        assertEquals("Didn't work", tool.getString("detail"))
        assertEquals("where was it?", json.getJSONObject(4).getString("text"))
    }

    @Test
    fun `a chat photo thumbnail is decoded no bigger than it needs`() {
        assertEquals(8, LinkChats.thumbSample(4000, 3000, 400))
        assertEquals(16, LinkChats.thumbSample(9000, 12000, 400))
        assertEquals(1, LinkChats.thumbSample(600, 450, 400))
        assertEquals(2, LinkChats.thumbSample(800, 600, 400))
        assertEquals(1, LinkChats.thumbSample(100, 100, 400))
        assertEquals(4, LinkChats.thumbSample(-1, -1, 400))
    }
}
