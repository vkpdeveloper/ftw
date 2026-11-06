package com.vkpdeveloper.ftw.ai.providers

import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponseRequest
import com.vkpdeveloper.ftw.chatgpt.network.CodexStreamEvent
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderFormatsTest {
    private val tools = JSONArray()
        .put(
            JSONObject().put("type", "function").put("name", "add_tasks").put("description", "Add tasks")
                .put(
                    "parameters",
                    JSONObject().put("type", "object").put("additionalProperties", false)
                        .put("properties", JSONObject().put("when", JSONObject().put("type", JSONArray().put("string").put("null")))),
                ),
        )
        .put(JSONObject().put("type", "web_search"))

    private fun call(id: String) = CodexInputItem.Raw(
        JSONObject().put("type", "function_call").put("call_id", id).put("name", "add_tasks").put("arguments", """{"when":null}""").toString(),
    )

    private fun request(input: List<CodexInputItem>) = CodexResponseRequest("m", "Be brief.", input, tools)

    /** Feeds an Anthropic stream through the parser, then records events the way chat does. */
    private fun recorded(events: List<CodexStreamEvent>): List<CodexInputItem> = events.mapNotNull { event ->
        when (event) {
            is CodexStreamEvent.OutputItem -> CodexInputItem.Raw(event.rawJson)
            is CodexStreamEvent.ToolCall -> CodexInputItem.Raw(
                JSONObject().put("type", "function_call").put("call_id", event.callId).put("name", event.name).put("arguments", event.arguments).toString(),
            )
            else -> null
        }
    }

    @Test
    fun `an Anthropic tool turn streams, records and goes back with its thinking block`() {
        val parser = AnthropicFormat.Parser()
        val events = listOf(
            """{"type":"message_start","message":{"usage":{"input_tokens":10,"cache_read_input_tokens":90}}}""",
            """{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"Plan."}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"sig"}}""",
            """{"type":"content_block_stop","index":0}""",
            """{"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}""",
            """{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"Adding."}}""",
            """{"type":"content_block_stop","index":1}""",
            """{"type":"content_block_start","index":2,"content_block":{"type":"tool_use","id":"toolu_1","name":"add_tasks","input":{}}}""",
            """{"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"{\"when\":"}}""",
            """{"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"\"today\"}"}}""",
            """{"type":"content_block_stop","index":2}""",
            """{"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":42}}""",
            """{"type":"message_stop"}""",
        ).flatMap(parser::parse)

        assertEquals(CodexStreamEvent.ToolCall("toolu_1", "add_tasks", """{"when":"today"}"""), events.filterIsInstance<CodexStreamEvent.ToolCall>().single())
        assertEquals("Adding.", events.filterIsInstance<CodexStreamEvent.TextDelta>().joinToString("") { it.text })
        val done = events.last() as CodexStreamEvent.Completed
        assertEquals(100L, done.inputTokens)
        assertEquals(90L, done.cachedInputTokens)
        assertEquals(42L, done.outputTokens)

        val next = recorded(events) + CodexInputItem.ToolResult("toolu_1", "added")
        val body = AnthropicFormat.body(request(listOf(CodexInputItem.Message("user", "Plan my day")) + next))
        val messages = body.getJSONArray("messages")
        assertEquals(3, messages.length())
        val assistant = messages.getJSONObject(1).getJSONArray("content")
        assertEquals(listOf("thinking", "text", "tool_use"), (0 until assistant.length()).map { assistant.getJSONObject(it).getString("type") })
        assertEquals("sig", assistant.getJSONObject(0).getString("signature"))
        assertEquals("today", assistant.getJSONObject(2).getJSONObject("input").getString("when"))
        assertEquals("tool_result", messages.getJSONObject(2).getJSONArray("content").getJSONObject(0).getString("type"))
        // Hosted web search has no Anthropic equivalent here; the function tool keeps its schema.
        assertEquals(1, body.getJSONArray("tools").length())
        assertTrue(body.getJSONArray("tools").getJSONObject(0).has("input_schema"))
    }

    @Test
    fun `an Anthropic request opening on the bot's greeting starts with a user turn`() {
        val body = AnthropicFormat.body(request(listOf(CodexInputItem.Message("assistant", "Hi, I'm Ponshi"), CodexInputItem.Message("user", "Hey"))))
        val roles = body.getJSONArray("messages").let { m -> (0 until m.length()).map { m.getJSONObject(it).getString("role") } }
        assertEquals(listOf("user", "assistant", "user"), roles)
    }

    @Test
    fun `chat completions merge a turn's text and calls, and loosen schemas for Gemini`() {
        val body = ChatCompletionsFormat.body(
            request(
                listOf(
                    CodexInputItem.Message("user", "Add milk"),
                    CodexInputItem.Raw(messageItem("Sure.")),
                    call("c1"),
                    CodexInputItem.ToolResult("c1", "ok"),
                ),
            ),
            loose = true,
        )
        val messages = body.getJSONArray("messages")
        assertEquals(listOf("system", "user", "assistant", "tool"), (0 until messages.length()).map { messages.getJSONObject(it).getString("role") })
        val assistant = messages.getJSONObject(2)
        assertEquals("Sure.", assistant.getString("content"))
        assertEquals("c1", assistant.getJSONArray("tool_calls").getJSONObject(0).getString("id"))
        val parameters = body.getJSONArray("tools").getJSONObject(0).getJSONObject("function").getJSONObject("parameters")
        assertFalse(parameters.has("additionalProperties"))
        val whenField = parameters.getJSONObject("properties").getJSONObject("when")
        assertEquals("string", whenField.getString("type"))
        assertTrue(whenField.getBoolean("nullable"))
    }

    @Test
    fun `chat completions stream text and stitched tool calls, with or without DONE`() {
        val chunks = listOf(
            """{"choices":[{"delta":{"content":"On it"}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c9","function":{"name":"add_tasks","arguments":"{\"when\""}}]}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":":null}"}}]},"finish_reason":"tool_calls"}]}""",
            """{"choices":[],"usage":{"prompt_tokens":20,"completion_tokens":5}}""",
        )
        val withDone = ChatCompletionsFormat.Parser().let { p -> chunks.flatMap(p::parse) + p.parse("[DONE]") }
        val withoutDone = ChatCompletionsFormat.Parser().let { p -> chunks.flatMap(p::parse) + p.finish() }
        for (events in listOf(withDone, withoutDone)) {
            assertEquals(CodexStreamEvent.ToolCall("c9", "add_tasks", """{"when":null}"""), events.filterIsInstance<CodexStreamEvent.ToolCall>().single())
            assertEquals(1, events.filterIsInstance<CodexStreamEvent.OutputItem>().size)
            assertEquals(20L, (events.last() as CodexStreamEvent.Completed).inputTokens)
        }
    }

    @Test
    fun `key failures read as one plain line`() {
        val gemini = keyFailure(400, """[{"error":{"code":400,"message":"API key not valid. Please pass a valid API key."}}]""")
        assertEquals("API key not valid. Please pass a valid API key.", gemini.message)
        assertEquals("The key didn't work: invalid x-api-key", keyFailure(401, """{"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key"}}""").message)
        assertTrue(keyFailure(529, "").retryable)
    }

    @Test
    fun `private items never reach the ChatGPT backend and Codex reasoning never reaches a key`() {
        val thinking = CodexInputItem.Raw("""{"type":"ftw_anthropic_block","block":{"type":"thinking"}}""")
        val reasoning = CodexInputItem.Raw("""{"type":"reasoning","encrypted_content":"x"}""")
        val user = CodexInputItem.Message("user", "Hi")
        assertEquals(listOf(user, reasoning), withoutPrivateItems(listOf(user, thinking, reasoning)))
        assertEquals(listOf(user), portableResponsesInput(listOf(user, thinking, reasoning)))
    }
}
