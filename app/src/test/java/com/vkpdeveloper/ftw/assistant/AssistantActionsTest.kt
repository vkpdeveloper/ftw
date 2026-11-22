package com.vkpdeveloper.ftw.assistant

import com.vkpdeveloper.ftw.chatgpt.network.CodexStreamEvent
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The bar's side of N44, N61 and C04: "Which app?" answered by voice, and resuming after a grant. */
class AssistantActionsTest {
    private val completed = CodexStreamEvent.Completed("test", 1, 1)
    private val message = CodexStreamEvent.ToolCall(
        "call-1",
        "message_contact",
        """{"contact":"Ana","text":"Running late","app":null}""",
    )

    @Test
    fun `a blocked action offers the access and reruns the same call without asking AI again`() = runBlocking {
        val calls = mutableListOf<Pair<String, String>>()
        var granted = false
        fun session() = AssistantSession({ flowOf(message, completed) }) { name, args ->
            calls += name to args.toString()
            if (granted) choices("Open Messages") else blocked("contacts_permission")
        }
        val reply = session().respond("text ana running late", "model", "low", "now")
        assertTrue(reply.failed)
        assertEquals(Capability.CONTACTS, reply.blocked?.capability)
        assertEquals("message_contact", reply.retry?.name)

        granted = true
        val resumed = session().resume("text ana running late", requireNotNull(reply.retry)) { error("No AI for an action") }
        assertEquals(listOf("Open Messages"), resumed.choices.map { it.label })
        assertEquals(calls[0], calls[1])
    }

    @Test
    fun `a blocked lookup is asked again for a fresh answer`() = runBlocking {
        val lookup = AssistantCommand("get_screen_time", JSONObject())
        var asked = 0
        val reply = AssistantSession({ error("unused") }) { _, _ -> error("not rerun directly") }
            .resume("screen time today", lookup) {
                asked++
                AssistantReply("About an hour.")
            }
        assertEquals("About an hour.", reply.text)
        assertEquals(1, asked)
    }

    @Test
    fun `other failures carry no access to turn on`() = runBlocking {
        val reply = AssistantSession({ flowOf(message, completed) }) { _, _ -> blocked("contact_not_found") }
            .respond("text ana running late", "model", "low", "now")
        assertNull(reply.blocked)
    }

    @Test
    fun `which app is answered by saying the app`() = runBlocking {
        for ((said, expected) in listOf("Telegram" to "t", "use telegram" to "t", "gpay" to "g", "WhatsApp" to "w")) {
            var confirmed: String? = null
            val session = AssistantSession(
                { flowOf(message, completed) },
                confirmAction = { id ->
                    confirmed = id
                    JSONObject().put("ok", true).put("tool", "message_contact").put("data", JSONObject().put("message", "Opened."))
                },
            ) { _, _ -> choices("WhatsApp" to "w", "Telegram" to "t", "Google Pay" to "g") }
            assertEquals(3, session.respond("message ana running late", "model", "low", "now").choices.size)
            session.respond(said, "model", "low", "now")
            assertEquals(said, expected, confirmed)
        }
    }

    @Test
    fun `a one-app confirmation is answered by its app name, and an unclear answer picks nothing`() = runBlocking {
        var confirmed = 0
        val session = AssistantSession(
            { flowOf(message, completed) },
            confirmAction = {
                confirmed++
                JSONObject().put("ok", true).put("data", JSONObject().put("message", "Opened."))
            },
        ) { _, _ -> choices("Open WhatsApp") }
        session.respond("message ana running late", "model", "low", "now")
        assertFalse(session.respond("maybe later", "model", "low", "now").choices.isEmpty())
        assertEquals(0, confirmed)
        session.respond("whatsapp", "model", "low", "now")
        assertEquals(1, confirmed)
    }

    private fun blocked(code: String) = JSONObject()
        .put("ok", false)
        .put("error", JSONObject().put("code", code).put("message", "Allow Contacts access so I can find Ana."))

    private fun choices(vararg labels: String) = choices(*labels.map { it to it }.toTypedArray())

    private fun choices(vararg options: Pair<String, String>) = JSONObject()
        .put("ok", true)
        .put("data", JSONObject()
            .put("confirmation", true)
            .put("message", "Which app?")
            .put("choices", JSONArray(options.map { (label, id) -> JSONObject().put("id", id).put("label", label).put("detail", "") })))
}
