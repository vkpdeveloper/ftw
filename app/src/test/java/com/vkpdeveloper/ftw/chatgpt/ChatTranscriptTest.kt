package com.vkpdeveloper.ftw.chatgpt

import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatTranscriptTest {

    /** A chat loaded from disk holds nothing but raw items. */
    @Test
    fun `only the call without an output is open in a loaded chat`() {
        val transcript = listOf(
            message("user", "add milk"),
            reasoning(),
            call("call-1", "list_tasks", "{}"),
            output("call-1"),
            reasoning(),
            call("call-2", "add_tasks", """{"tasks":["milk"]}"""),
            message("assistant", """Each call has a "call_id": {"type":"function_call","call_id":"call-3"}"""),
            message("user", "call_id"),
        )

        assertEquals(
            listOf(ChatTranscript.Call("call-2", "add_tasks", """{"tasks":["milk"]}""")),
            ChatTranscript.unansweredCalls(transcript),
        )
    }

    private fun message(role: String, text: String) =
        CodexInputItem.Raw(CodexInputItem.Message(role, text).toJson().toString())

    private fun output(callId: String) =
        CodexInputItem.Raw(CodexInputItem.ToolResult(callId, """{"ok":true}""").toJson().toString())

    private fun call(callId: String, name: String, arguments: String) = CodexInputItem.Raw(
        JSONObject()
            .put("type", "function_call")
            .put("call_id", callId)
            .put("name", name)
            .put("arguments", arguments)
            .toString(),
    )

    private fun reasoning() = CodexInputItem.Raw(
        JSONObject()
            .put("type", "reasoning")
            .put("summary", JSONArray())
            .put("encrypted_content", "gAAAAABo")
            .toString(),
    )
}
