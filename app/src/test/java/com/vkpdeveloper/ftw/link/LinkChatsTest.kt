package com.vkpdeveloper.ftw.link

import android.app.Application
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.chatgpt.ChatGptMessageUi
import com.vkpdeveloper.ftw.chatgpt.ChatGptPersona
import com.vkpdeveloper.ftw.chatgpt.attachments.ChatAttachment
import com.vkpdeveloper.ftw.chatgpt.attachments.ChatAttachmentStore
import com.vkpdeveloper.ftw.chatgpt.attachments.ChatAttachments
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponseRequest
import com.vkpdeveloper.ftw.chatgpt.network.toBody
import kotlinx.coroutines.runBlocking
import okhttp3.RequestBody
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random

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
        val input = written(request(LinkChats.requestInput(app, transcript, 0))).decodeToString().replace("\\/", "/")

        val dataUrl = "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
        assertEquals(2, input.split(dataUrl).size - 1)
        assertFalse(input.contains("ftw-attachment:"))
    }

    @Test
    fun `streamed attachments send the same bytes as inlined ones, on every write`() = runBlocking {
        val store = ChatAttachmentStore(app)
        val pdf = ChatAttachment("7f3d9e10-report.pdf", ChatAttachment.Kind.FILE, "report.pdf", 5)
        val gone = ChatAttachment("5c2a8b77-gone.txt", ChatAttachment.Kind.FILE, "gone.txt", 5)
        // Longer than two chunks, and not a multiple of 3, so it ends in padding.
        store.file(photo.id).apply { parentFile?.mkdirs() }.writeBytes(Random(1).nextBytes(100_001))
        store.file(pdf.id).writeBytes(byteArrayOf(-1, -1, -1, 4, 5))
        val typed = """what is "image_url":"ftw-attachment:${photo.id}"? नमस्ते 👋"""
        val messages = listOf(
            CodexInputItem.Message("user", typed, listOf(photo, pdf, gone)),
            CodexInputItem.Message("user", typed),
        )
        val inlined = messages.map { message ->
            val json = ChatAttachments.inline(message.toJson()) { id ->
                store.file(id).takeIf { it.isFile }
                    ?.let { "data:${ChatAttachments.mimeForId(id)};base64," + Base64.encodeToString(it.readBytes(), Base64.NO_WRAP) }
            }
            CodexInputItem.Raw(json.toString())
        }
        val expected = written(request(inlined))

        val body = request(store.inline(messages))

        assertArrayEquals(expected, written(body))
        assertArrayEquals(expected, written(body))
        assertEquals(expected.size.toLong(), body.contentLength())
    }

    private fun request(input: List<CodexInputItem>) =
        CodexResponseRequest(model = "chat-model", instructions = "Be brief", input = input).toBody()

    private fun written(body: RequestBody) = Buffer().also { body.writeTo(it) }.readByteArray()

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

    @Test
    fun `a bar question is kept as a chat that Chats can go on with`() {
        val persona = ChatGptPersona(botName = "Ponshi")
        val first = LinkChats.barTurnRecord(null, "c1", "What is on my calendar tomorrow?", "Two meetings.", listOf("https://example.org/a"), 1_000, "chat-model", "low", persona)

        assertEquals("c1", first.id)
        assertEquals("What is on my calendar tomorrow?", first.title)
        assertEquals(1_000L, first.createdAt)
        assertEquals("chat-model", first.model)
        assertEquals("low", first.reasoningEffort)
        assertEquals(listOf("user", "assistant"), first.transcript.map { (it as CodexInputItem.Message).role })
        assertEquals(listOf(ChatGptMessageUi.Role.USER, ChatGptMessageUi.Role.ASSISTANT), first.messages.map { it.role })
        assertEquals(listOf("https://example.org/a"), first.messages[1].sources)

        // A later turn keeps the chat's title, start and model, and adds to its end.
        val second = LinkChats.barTurnRecord(first.copy(model = "picked"), "c1", "And the day after?", "Nothing yet.", emptyList(), 5_000, "chat-model", "low", persona)

        assertEquals("What is on my calendar tomorrow?", second.title)
        assertEquals(1_000L, second.createdAt)
        assertEquals(5_000L, second.updatedAt)
        assertEquals("picked", second.model)
        assertEquals(4, second.transcript.size)
        assertEquals("Nothing yet.", second.messages.last().text)
        assertEquals("And the day after?", (second.transcript[2] as CodexInputItem.Message).text)
    }
}
