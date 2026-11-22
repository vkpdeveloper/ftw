package com.vkpdeveloper.ftw.chatgpt.attachments

import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatAttachmentsTest {
    private val photo = ChatAttachment("0b1e4c2a-photo.jpg", ChatAttachment.Kind.IMAGE, "IMG_1.jpg", 1000, 800, 600)
    private val pdf = ChatAttachment("7f3d9e10-report.pdf", ChatAttachment.Kind.FILE, "report.pdf", 2000)

    @Test
    fun `a message without attachments serializes exactly as before`() {
        // The cached prefix of every existing chat depends on this shape.
        val json = CodexInputItem.Message("user", "hi").toJson()
        assertEquals(setOf("type", "role", "content"), json.keys().asSequence().toSet())
        val content = json.getJSONArray("content")
        assertEquals(1, content.length())
        assertEquals(setOf("type", "text"), content.getJSONObject(0).keys().asSequence().toSet())
        assertEquals("input_text", content.getJSONObject(0).getString("type"))
        assertEquals("hi", content.getJSONObject(0).getString("text"))
    }

    @Test
    fun `attachments go first as references, the words last`() {
        val content = CodexInputItem.Message("user", "what is this?", listOf(photo, pdf)).toJson().getJSONArray("content")

        assertEquals("input_image", content.getJSONObject(0).getString("type"))
        assertEquals("ftw-attachment:${photo.id}", content.getJSONObject(0).getString("image_url"))
        assertEquals("input_file", content.getJSONObject(1).getString("type"))
        assertEquals("report.pdf", content.getJSONObject(1).getString("filename"))
        assertEquals("ftw-attachment:${pdf.id}", content.getJSONObject(1).getString("file_data"))
        assertEquals("what is this?", content.getJSONObject(2).getString("text"))
        assertEquals(3, content.length())
    }

    @Test
    fun `a photo with no words sends no empty text part`() {
        val content = CodexInputItem.Message("user", "", listOf(photo)).toJson().getJSONArray("content")
        assertEquals(1, content.length())
    }

    @Test
    fun `inlining swaps references for data and notes the missing ones`() {
        val item = CodexInputItem.Message("user", "compare", listOf(photo, pdf)).toJson()
        val inlined = ChatAttachments.inline(item) { id -> if (id == photo.id) "data:image/jpeg;base64,AAAA" else null }
        val content = inlined.getJSONArray("content")

        assertEquals("data:image/jpeg;base64,AAAA", content.getJSONObject(0).getString("image_url"))
        assertEquals("input_text", content.getJSONObject(1).getString("type"))
        assertTrue(content.getJSONObject(1).getString("text").contains("report.pdf"))
        assertEquals("compare", content.getJSONObject(2).getString("text"))
        // The transcript's own item keeps only the reference.
        assertTrue(item.toString().contains("ftw-attachment:"))
        assertFalse(item.toString().contains("base64"))
    }

    @Test
    fun `inlining is stable, so a resent prefix stays cacheable`() {
        val item = JSONObject(CodexInputItem.Message("user", "x", listOf(photo)).toJson().toString())
        val load = { _: String -> "data:image/jpeg;base64,QUJD" }
        assertEquals(ChatAttachments.inline(item, load).toString(), ChatAttachments.inline(item, load).toString())
    }

    @Test
    fun `only types the backend reads are accepted`() {
        assertEquals("pdf", ChatAttachments.fileExtension("application/pdf", "a.pdf"))
        assertEquals("md", ChatAttachments.fileExtension("application/octet-stream", "notes.md"))
        assertEquals("txt", ChatAttachments.fileExtension("text/x-python", "main.py"))
        assertEquals("csv", ChatAttachments.fileExtension("text/csv", "t.csv"))
        assertEquals("json", ChatAttachments.fileExtension(null, "data.json"))
        assertNull(ChatAttachments.fileExtension("application/zip", "a.zip"))
        assertNull(ChatAttachments.fileExtension("application/vnd.openxmlformats-officedocument.wordprocessingml.document", "a.docx"))
    }

    @Test
    fun `backend file errors read as plain words`() {
        assertEquals("Couldn't read an attached photo or file", ChatAttachments.readableError("Invalid file data: unsupported MIME type"))
        assertNull(ChatAttachments.readableError("Rate limit reached"))
    }

    @Test
    fun `stored ids cannot point outside the attachment folder`() {
        assertTrue(ChatAttachments.isValidId(pdf.id))
        assertFalse(ChatAttachments.isValidId("../ai/chat.json"))
        assertNull(ChatAttachment.fromJson(JSONObject().put("id", "../../x.jpg").put("kind", "IMAGE")))
    }
}
