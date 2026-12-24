package com.vkpdeveloper.ftw.assistant

import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponseRequest
import com.vkpdeveloper.ftw.chatgpt.network.CodexStreamEvent
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** One open bar is one conversation, however many times the view model starts a new [AssistantSession]. */
class AssistantContextTest {
    private val completed = CodexStreamEvent.Completed("test", 1, 1)

    private fun success(message: String) =
        JSONObject().put("ok", true).put("data", JSONObject().put("status", "handed_off").put("message", message))

    private fun CodexResponseRequest.texts() =
        input.filterIsInstance<CodexInputItem.Message>().map { it.role to it.text.substringBefore("\n\nNow:") }

    @Test
    fun `a new session after an action in the same open bar keeps talking, not reopened`() = runBlocking {
        val conversation = AssistantConversation()
        val requests = mutableListOf<CodexResponseRequest>()
        fun session() =
            AssistantSession(
                { request ->
                    requests += request
                    flowOf(CodexStreamEvent.TextDelta(if (requests.size == 1) "Want one for 6:45 too?" else "Done."), completed)
                },
                conversation = conversation,
            ) { _, _ -> success("Flashlight on.") }
        // The view model starts a new session after every completed action.
        session().respond("turn on the flashlight", "model", "low", "now")
        val second = session()
        second.respond("will I wake up at 7", "model", "low", "now")
        // The question the assistant just asked is still open: "yes" answers it.
        assertNotEquals("Yes to what?", second.respond("yes", "model", "low", "now").text)
        assertEquals(2, requests.size)
        // Nothing tells the model the bar was closed: it never was.
        assertTrue(requests.all { request -> request.texts().none { it.first == "developer" } })
        assertEquals(
            listOf("turn on the flashlight", "Flashlight on.", "will I wake up at 7", "Want one for 6:45 too?", "yes"),
            requests.last().texts().map { it.second },
        )
    }

    @Test
    fun `a long day does not make a reopened bar forget the question it just asked`() = runBlocking {
        var saved = ""
        val earlier = AssistantConversation({ saved }, { saved = it })
        val day = earlier.snapshot().day
        repeat(120) { earlier.append(day, "question $it ".repeat(20), "answer $it ".repeat(20)) }
        val requests = mutableListOf<CodexResponseRequest>()
        val session =
            AssistantSession(
                { request ->
                    requests += request
                    flowOf(CodexStreamEvent.TextDelta(if (requests.size == 1) "Should I add it as a task?" else "Added."), completed)
                },
                conversation = AssistantConversation({ saved }, { saved = it }),
            ) { name, _ ->
                // Said like a command, so the phone looks for that contact first.
                assertEquals("call_contact", name)
                JSONObject().put("ok", false).put("error", JSONObject().put("code", "contact_not_found").put("message", "I can't find The Bank in your contacts."))
            }
        session.respond("I need to call the bank", "model", "low", "now")
        assertNotEquals("Yes to what?", session.respond("yes", "model", "low", "now").text)
        assertEquals(2, requests.size)
        val texts = requests.last().texts()
        // The reopened marker sits before this opening's own turns, never after them.
        val marker = texts.indexOfFirst { it.first == "developer" }
        assertEquals(texts.indexOfFirst { it.second == "I need to call the bank" }, marker + 1)
    }
}
