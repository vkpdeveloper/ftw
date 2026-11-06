package com.vkpdeveloper.ftw.ai.providers

import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponseRequest
import com.vkpdeveloper.ftw.chatgpt.network.CodexStreamEvent
import org.json.JSONArray
import org.json.JSONObject

/*
 * Translation between FTW's one request shape (Responses API style, see
 * CodexResponseRequest) and the other APIs keys can reach. Pure JSON in, JSON
 * and stream events out, so it is unit-tested without a network.
 *
 * Every adapter streams back the same events chat already records: text
 * deltas, a finished `message` output item, and tool calls. Anything an API
 * needs to see again next turn but Responses has no item for (Anthropic's
 * thinking blocks) rides in the transcript as an item whose type starts with
 * [PRIVATE_ITEM_PREFIX]; other providers drop those.
 */

internal const val PRIVATE_ITEM_PREFIX = "ftw_"
private const val ANTHROPIC_BLOCK = "ftw_anthropic_block"

/** One transcript step, read from Responses-style items. */
internal sealed interface Turn {
    data class User(val text: String) : Turn
    data class Assistant(val text: String) : Turn
    data class Call(val id: String, val name: String, val arguments: String) : Turn
    data class Result(val id: String, val output: String) : Turn

    /** An Anthropic content block kept as sent (thinking, with its signature). */
    data class AnthropicBlock(val block: JSONObject) : Turn
}

internal fun turns(input: List<CodexInputItem>): List<Turn> = input.mapNotNull { item ->
    when (item) {
        is CodexInputItem.Message -> if (item.role == "assistant") Turn.Assistant(item.text) else Turn.User(item.text)
        is CodexInputItem.ToolResult -> Turn.Result(item.callId, item.output)
        is CodexInputItem.Raw -> {
            val json = runCatching { JSONObject(item.json) }.getOrNull() ?: return@mapNotNull null
            when (json.optString("type")) {
                "function_call" -> Turn.Call(json.optString("call_id"), json.optString("name"), json.optString("arguments", "{}"))
                "function_call_output" -> Turn.Result(json.optString("call_id"), json.optString("output"))
                "message" -> messageText(json).takeIf(String::isNotBlank)?.let {
                    if (json.optString("role") == "user") Turn.User(it) else Turn.Assistant(it)
                }
                ANTHROPIC_BLOCK -> json.optJSONObject("block")?.let(Turn::AnthropicBlock)
                else -> null
            }
        }
    }
}

private fun messageText(item: JSONObject): String {
    val content = item.optJSONArray("content") ?: return ""
    return (0 until content.length()).mapNotNull { content.optJSONObject(it)?.optString("text") }.joinToString("")
}

/** A `message` output item, so the transcript keeps the answer like it does for Responses. */
internal fun messageItem(text: String): String = JSONObject()
    .put("type", "message")
    .put("role", "assistant")
    .put("content", JSONArray().put(JSONObject().put("type", "output_text").put("text", text)))
    .toString()

/** Function tools only: hosted tools (web search) exist on Responses alone. */
internal data class FunctionTool(val name: String, val description: String, val parameters: JSONObject)

internal fun functionTools(definitions: JSONArray): List<FunctionTool> = (0 until definitions.length()).mapNotNull { i ->
    val tool = definitions.optJSONObject(i)?.takeIf { it.optString("type") == "function" } ?: return@mapNotNull null
    FunctionTool(
        name = tool.optString("name"),
        description = tool.optString("description"),
        parameters = tool.optJSONObject("parameters") ?: JSONObject().put("type", "object").put("properties", JSONObject()),
    )
}

/** Responses input for an OpenAI key: only items any account can read back (no Codex reasoning, no private items). */
internal fun portableResponsesInput(input: List<CodexInputItem>): List<CodexInputItem> = input.filter { item ->
    val type = when (item) {
        is CodexInputItem.Raw -> runCatching { JSONObject(item.json).optString("type") }.getOrDefault("")
        else -> return@filter true
    }
    type == "message" || type == "function_call" || type == "function_call_output"
}

/** Drops private items before a request reaches the ChatGPT backend. */
internal fun withoutPrivateItems(input: List<CodexInputItem>): List<CodexInputItem> = input.filterNot { item ->
    item is CodexInputItem.Raw && runCatching { JSONObject(item.json).optString("type") }.getOrDefault("").startsWith(PRIVATE_ITEM_PREFIX)
}

/**
 * Some OpenAI-compatible servers (Gemini's among them) take a subset of JSON
 * schema: `["string", "null"]` becomes `"string"` with `nullable`, and
 * `additionalProperties` goes.
 */
internal fun loosenSchema(schema: JSONObject): JSONObject {
    val out = JSONObject()
    schema.keys().forEach { key ->
        val value = schema.get(key)
        when {
            key == "additionalProperties" -> Unit
            key == "type" && value is JSONArray -> {
                val types = (0 until value.length()).map { value.optString(it) }
                out.put("type", types.firstOrNull { it != "null" } ?: "string")
                if ("null" in types) out.put("nullable", true)
            }
            value is JSONObject -> out.put(key, loosenSchema(value))
            value is JSONArray -> out.put(key, JSONArray().apply {
                for (i in 0 until value.length()) {
                    val element = value.get(i)
                    put(if (element is JSONObject) loosenSchema(element) else element)
                }
            })
            else -> out.put(key, value)
        }
    }
    return out
}

/** Anthropic Messages API. */
internal object AnthropicFormat {
    const val VERSION = "2026-10-21"
    private const val MAX_TOKENS = 32_000

    fun body(request: CodexResponseRequest): JSONObject {
        val messages = JSONArray()
        var role: String? = null
        var content = JSONArray()
        fun flush() {
            if (role != null && content.length() > 0) messages.put(JSONObject().put("role", role).put("content", content))
            content = JSONArray()
        }
        fun into(next: String) {
            if (role != next) {
                flush()
                role = next
            }
        }
        for (turn in turns(request.input)) {
            when (turn) {
                is Turn.User -> {
                    into("user")
                    content.put(JSONObject().put("type", "text").put("text", turn.text))
                }
                is Turn.Result -> {
                    into("user")
                    content.put(JSONObject().put("type", "tool_result").put("tool_use_id", turn.id).put("content", turn.output))
                }
                is Turn.Assistant -> {
                    into("assistant")
                    content.put(JSONObject().put("type", "text").put("text", turn.text))
                }
                is Turn.AnthropicBlock -> {
                    into("assistant")
                    content.put(turn.block)
                }
                is Turn.Call -> {
                    into("assistant")
                    content.put(
                        JSONObject().put("type", "tool_use").put("id", turn.id).put("name", turn.name)
                            .put("input", runCatching { JSONObject(turn.arguments) }.getOrDefault(JSONObject())),
                    )
                }
            }
        }
        flush()
        // The API wants a user turn first (chat can open with the bot's greeting).
        if (messages.length() == 0 || messages.getJSONObject(0).optString("role") != "user") {
            val first = JSONObject().put("role", "user").put("content", JSONArray().put(JSONObject().put("type", "text").put("text", "Hi")))
            val rest = messages
            return body(request, JSONArray().put(first).apply { for (i in 0 until rest.length()) put(rest.get(i)) })
        }
        return body(request, messages)
    }

    private fun body(request: CodexResponseRequest, messages: JSONArray): JSONObject = JSONObject()
        .put("model", request.model)
        .put("max_tokens", MAX_TOKENS)
        .put("system", request.instructions)
        .put("messages", messages)
        .put("stream", true)
        .apply {
            val tools = functionTools(request.toolDefinitions)
            if (tools.isNotEmpty()) {
                put("tools", JSONArray().apply {
                    tools.forEach { put(JSONObject().put("name", it.name).put("description", it.description).put("input_schema", it.parameters)) }
                })
            }
        }

    /** Turns one stream's SSE `data` payloads into FTW events. One parser per response. */
    class Parser {
        private val blocks = mutableMapOf<Int, JSONObject>()
        private val partial = mutableMapOf<Int, StringBuilder>()
        private var inputTokens: Long? = null
        private var cachedTokens = 0L
        private var outputTokens: Long? = null
        private var stopReason: String? = null

        fun parse(data: String): List<CodexStreamEvent> {
            val json = runCatching { JSONObject(data) }.getOrNull() ?: return emptyList()
            val index = json.optInt("index")
            return when (json.optString("type")) {
                "message_start" -> {
                    json.optJSONObject("message")?.optJSONObject("usage")?.let { usage ->
                        cachedTokens = usage.optLong("cache_read_input_tokens", 0)
                        inputTokens = usage.optLong("input_tokens", 0) + cachedTokens + usage.optLong("cache_creation_input_tokens", 0)
                    }
                    emptyList()
                }
                "content_block_start" -> {
                    blocks[index] = json.optJSONObject("content_block") ?: JSONObject()
                    emptyList()
                }
                "content_block_delta" -> delta(index, json.optJSONObject("delta") ?: return emptyList())
                "content_block_stop" -> stop(index)
                "message_delta" -> {
                    stopReason = json.optJSONObject("delta")?.optString("stop_reason")?.takeIf(String::isNotBlank)
                    json.optJSONObject("usage")?.optLong("output_tokens", -1)?.takeIf { it >= 0 }?.let { outputTokens = it }
                    emptyList()
                }
                "message_stop" -> listOf(
                    CodexStreamEvent.Completed(
                        responseId = null,
                        inputTokens = inputTokens,
                        outputTokens = outputTokens,
                        cachedInputTokens = cachedTokens,
                        incompleteReason = stopReason?.takeIf { it == "max_tokens" },
                    ),
                )
                "error" -> listOf(
                    json.optJSONObject("error").let {
                        CodexStreamEvent.Failed(it?.optString("type"), it?.optString("message")?.takeIf(String::isNotBlank) ?: "AI stopped with an error")
                    },
                )
                else -> emptyList()
            }
        }

        private fun delta(index: Int, delta: JSONObject): List<CodexStreamEvent> {
            val block = blocks.getOrPut(index) { JSONObject() }
            return when (delta.optString("type")) {
                "text_delta" -> {
                    val text = delta.optString("text")
                    block.put("text", block.optString("text") + text)
                    if (text.isEmpty()) emptyList() else listOf(CodexStreamEvent.TextDelta(text))
                }
                "thinking_delta" -> {
                    val text = delta.optString("thinking")
                    block.put("thinking", block.optString("thinking") + text)
                    if (text.isEmpty()) emptyList() else listOf(CodexStreamEvent.ReasoningDelta(text))
                }
                "signature_delta" -> {
                    block.put("signature", block.optString("signature") + delta.optString("signature"))
                    emptyList()
                }
                "input_json_delta" -> {
                    partial.getOrPut(index) { StringBuilder() }.append(delta.optString("partial_json"))
                    emptyList()
                }
                else -> emptyList()
            }
        }

        private fun stop(index: Int): List<CodexStreamEvent> {
            val block = blocks.remove(index) ?: return emptyList()
            return when (block.optString("type")) {
                "text" -> block.optString("text").takeIf(String::isNotEmpty)
                    ?.let { listOf(CodexStreamEvent.OutputItem(messageItem(it))) }.orEmpty()
                "tool_use" -> {
                    val arguments = partial.remove(index)?.toString()?.ifBlank { null } ?: block.optJSONObject("input")?.toString() ?: "{}"
                    listOf(CodexStreamEvent.ToolCall(block.optString("id"), block.optString("name"), arguments))
                }
                "thinking", "redacted_thinking" -> listOf(
                    CodexStreamEvent.OutputItem(JSONObject().put("type", ANTHROPIC_BLOCK).put("block", block).toString()),
                )
                else -> emptyList()
            }
        }
    }
}

/** OpenAI-compatible chat completions: OpenRouter, Gemini's compatible endpoint, home servers. */
internal object ChatCompletionsFormat {
    fun body(request: CodexResponseRequest, loose: Boolean): JSONObject {
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", request.instructions))
        var assistant: JSONObject? = null
        fun flushAssistant() {
            assistant?.let(messages::put)
            assistant = null
        }
        fun openAssistant(): JSONObject = assistant ?: JSONObject().put("role", "assistant").also { assistant = it }
        for (turn in turns(request.input)) {
            when (turn) {
                is Turn.User -> {
                    flushAssistant()
                    messages.put(JSONObject().put("role", "user").put("content", turn.text))
                }
                is Turn.Result -> {
                    flushAssistant()
                    messages.put(JSONObject().put("role", "tool").put("tool_call_id", turn.id).put("content", turn.output))
                }
                is Turn.Assistant -> {
                    val open = openAssistant()
                    open.put("content", open.optString("content") + turn.text)
                }
                is Turn.Call -> {
                    val open = openAssistant()
                    val calls = open.optJSONArray("tool_calls") ?: JSONArray().also { open.put("tool_calls", it) }
                    calls.put(
                        JSONObject().put("id", turn.id).put("type", "function")
                            .put("function", JSONObject().put("name", turn.name).put("arguments", turn.arguments)),
                    )
                }
                is Turn.AnthropicBlock -> Unit
            }
        }
        flushAssistant()
        return JSONObject()
            .put("model", request.model)
            .put("messages", messages)
            .put("stream", true)
            .put("stream_options", JSONObject().put("include_usage", true))
            .apply {
                val tools = functionTools(request.toolDefinitions)
                if (tools.isNotEmpty()) {
                    put("tools", JSONArray().apply {
                        tools.forEach {
                            val parameters = if (loose) loosenSchema(it.parameters) else it.parameters
                            put(
                                JSONObject().put("type", "function").put(
                                    "function",
                                    JSONObject().put("name", it.name).put("description", it.description).put("parameters", parameters),
                                ),
                            )
                        }
                    })
                }
            }
    }

    class Parser {
        private val text = StringBuilder()
        private val calls = sortedMapOf<Int, Triple<StringBuilder, StringBuilder, StringBuilder>>()
        private var inputTokens: Long? = null
        private var cachedTokens = 0L
        private var outputTokens: Long? = null
        private var finish: String? = null

        fun parse(data: String): List<CodexStreamEvent> {
            if (data == "[DONE]") return finish()
            val json = runCatching { JSONObject(data) }.getOrNull() ?: return emptyList()
            json.optJSONObject("error")?.let { error ->
                return listOf(CodexStreamEvent.Failed(error.optString("code"), error.optString("message").ifBlank { "AI stopped with an error" }))
            }
            json.optJSONObject("usage")?.let { usage ->
                inputTokens = usage.optLong("prompt_tokens", 0)
                outputTokens = usage.optLong("completion_tokens", 0)
                cachedTokens = usage.optJSONObject("prompt_tokens_details")?.optLong("cached_tokens", 0) ?: 0
            }
            val choice = json.optJSONArray("choices")?.optJSONObject(0) ?: return emptyList()
            choice.optString("finish_reason").takeIf { it.isNotBlank() && it != "null" }?.let { finish = it }
            val delta = choice.optJSONObject("delta") ?: return emptyList()
            val events = mutableListOf<CodexStreamEvent>()
            listOf("reasoning", "reasoning_content").firstNotNullOfOrNull { key ->
                delta.optString(key).takeIf { delta.has(key) && !delta.isNull(key) && it.isNotEmpty() }
            }?.let { events += CodexStreamEvent.ReasoningDelta(it) }
            if (delta.has("content") && !delta.isNull("content")) {
                delta.optString("content").takeIf(String::isNotEmpty)?.let {
                    text.append(it)
                    events += CodexStreamEvent.TextDelta(it)
                }
            }
            delta.optJSONArray("tool_calls")?.let { array ->
                for (i in 0 until array.length()) {
                    val call = array.optJSONObject(i) ?: continue
                    val (id, name, arguments) = calls.getOrPut(call.optInt("index", i)) { Triple(StringBuilder(), StringBuilder(), StringBuilder()) }
                    call.optString("id").takeIf(String::isNotBlank)?.let { if (id.isEmpty()) id.append(it) }
                    call.optJSONObject("function")?.let { function ->
                        function.optString("name").takeIf(String::isNotBlank)?.let { if (name.isEmpty()) name.append(it) }
                        if (function.has("arguments") && !function.isNull("arguments")) arguments.append(function.optString("arguments"))
                    }
                }
            }
            return events
        }

        /** Called on `[DONE]`, or when the stream simply ends (some servers skip `[DONE]`). */
        fun finish(): List<CodexStreamEvent> {
            val events = mutableListOf<CodexStreamEvent>()
            if (text.isNotEmpty()) events += CodexStreamEvent.OutputItem(messageItem(text.toString()))
            calls.forEach { (index, call) ->
                val (id, name, arguments) = call
                if (name.isNotEmpty()) {
                    events += CodexStreamEvent.ToolCall(id.toString().ifBlank { "call_$index" }, name.toString(), arguments.toString().ifBlank { "{}" })
                }
            }
            events += CodexStreamEvent.Completed(
                responseId = null,
                inputTokens = inputTokens,
                outputTokens = outputTokens,
                cachedInputTokens = cachedTokens,
                incompleteReason = finish?.takeIf { it == "length" },
            )
            text.clear()
            calls.clear()
            return events
        }
    }
}
