package com.vkpdeveloper.ftw.chatgpt.history

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.chatgpt.ChatGptMessageUi
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** History rows show the last answer, and search shows why a chat matched (C32). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ChatHistoryPreviewTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun message(role: ChatGptMessageUi.Role, text: String) =
        ChatGptMessageUi(id = text, role = role, text = text, createdAt = 0)

    private val record = ChatHistoryRecord(
        id = "budget",
        title = "Budget check",
        createdAt = 1L,
        updatedAt = 2L,
        model = "m",
        reasoningEffort = "low",
        transcript = emptyList(),
        messages = listOf(
            message(ChatGptMessageUi.Role.USER, "how much on food this month?"),
            message(ChatGptMessageUi.Role.ASSISTANT, "You spent **₹9,200** at Swiggy.\n\nThat is most of your food money."),
        ),
    )

    @Test
    fun `a row previews the last answer as one plain line`() = runBlocking {
        ChatHistoryRepository(app).save(record)

        // A fresh repository reads it back from the file.
        val row = ChatHistoryRepository(app).loadPage(0, 10).items.single()
        assertEquals("You spent ₹9,200 at Swiggy. That is most of your food money.", row.preview)
        assertNull(row.match)
    }

    @Test
    fun `a search hit in the messages shows the words around it`() = runBlocking {
        ChatHistoryRepository(app).save(record)

        val hit = ChatHistoryRepository(app).search("swiggy").single()
        assertEquals("swiggy", hit.preview.substring(hit.match!!).lowercase())
        assertEquals(true, hit.preview.startsWith("..."))

        // A title match keeps the normal preview.
        assertNull(ChatHistoryRepository(app).search("budget").single().match)
    }

    @Test
    fun `the excerpt is cut around the first hit`() {
        val body = "a".repeat(100) + " rent due " + "b".repeat(100)
        val (text, match) = searchExcerpt(body, "RENT")!!
        assertEquals("rent", text.substring(match))
        assertEquals(true, text.startsWith("...") && text.endsWith("..."))
        assertNull(searchExcerpt(body, "gym"))
    }
}
