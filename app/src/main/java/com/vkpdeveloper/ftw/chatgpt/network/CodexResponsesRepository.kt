package com.vkpdeveloper.ftw.chatgpt.network

import com.vkpdeveloper.ftw.chatgpt.attachments.ChatAttachment
import com.vkpdeveloper.ftw.chatgpt.attachments.ChatAttachmentStore
import com.vkpdeveloper.ftw.chatgpt.attachments.ChatAttachments
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import okio.BufferedSink
import okio.ForwardingSink
import okio.blackholeSink
import okio.buffer
import okio.source
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

sealed interface CodexInputItem {
    fun toJson(): JSONObject

    /**
     * [attachments] go out as references; [ChatAttachmentStore.inline] finds
     * their files right before a request. A message without them serializes
     * exactly as before, which keeps cached prefixes of existing chats valid.
     */
    data class Message(
        val role: String,
        val text: String,
        val attachments: List<ChatAttachment> = emptyList(),
    ) : CodexInputItem {
        override fun toJson(): JSONObject = JSONObject()
            .put("type", "message")
            .put("role", role)
            .put(
                "content",
                if (attachments.isNotEmpty()) {
                    ChatAttachments.contentParts(text, attachments)
                } else {
                    JSONArray().put(
                        JSONObject()
                            .put("type", if (role == "assistant") "output_text" else "input_text")
                            .put("text", text),
                    )
                },
            )
    }

    data class ToolResult(val callId: String, val output: String) : CodexInputItem {
        override fun toJson(): JSONObject = JSONObject()
            .put("type", "function_call_output")
            .put("call_id", callId)
            .put("output", output)
    }

    /** [files] are the attachments [json] refers to, by id. Only a request about to be sent has them. */
    data class Raw(val json: String, val files: Map<String, File> = emptyMap()) : CodexInputItem {
        override fun toJson(): JSONObject = JSONObject(json)
    }
}

data class CodexResponseRequest(
    val model: String,
    val instructions: String,
    val input: List<CodexInputItem>,
    val toolDefinitions: JSONArray = JSONArray(),
    val reasoningEffort: String = "medium",
    val reasoningSummary: String = "auto",
    val parallelToolCalls: Boolean = false,
    /**
     * Pins the request to one prompt-cache shard so a stable prefix
     * (instructions + tool schemas + the unchanged head of the transcript) is
     * read from cache instead of re-billed as fresh input on every turn. Use the
     * chat id, so all turns of one conversation share a shard and separate chats
     * never collide. `store = false` below disables response *storage*, not
     * caching — the two are independent.
     */
    val promptCacheKey: String? = null,
)

sealed interface CodexStreamEvent {
    data class TextDelta(val text: String) : CodexStreamEvent
    data class ReasoningDelta(val text: String) : CodexStreamEvent
    data class OutputItem(val rawJson: String) : CodexStreamEvent
    data class ToolCall(val callId: String, val name: String, val arguments: String) : CodexStreamEvent
    data class Completed(
        val responseId: String?,
        val inputTokens: Long?,
        val outputTokens: Long?,
        /** Portion of [inputTokens] served from the prompt cache (0 on a cold shard). */
        val cachedInputTokens: Long = 0,
        /**
         * Set when the response stopped early ("max_output_tokens"): what
         * arrived is kept, and the chat offers to continue (C30).
         */
        val incompleteReason: String? = null,
    ) : CodexStreamEvent
    data class Failed(val code: String?, val message: String) : CodexStreamEvent
}

open class CodexResponseException(
    message: String,
    val retryable: Boolean,
) : IOException(message)

/**
 * The plan's usage is used up. Retrying only burns time, so it is never
 * retryable; [resetsAtEpochMs] says when asking again will work, when known.
 */
class CodexUsageLimitException(
    message: String,
    val resetsAtEpochMs: Long?,
) : CodexResponseException(message, retryable = false)

/**
 * Turns a failed HTTP response into the exception the chat acts on. A 429
 * is either a short rate limit (retry) or a used-up plan (`usage_limit_reached`,
 * with `resets_at` epoch seconds or `resets_in_seconds`), which must not be
 * retried. The body format is not documented, so anything unreadable falls
 * back to the old retry rule.
 */
internal fun responseFailure(code: Int, body: String?, nowEpochMs: Long = System.currentTimeMillis()): CodexResponseException {
    val error = runCatching { JSONObject(body.orEmpty()).optJSONObject("error") }.getOrNull()
    val message = error?.optString("message").orEmpty().ifBlank { "AI request failed ($code)" }
    val type = listOfNotNull(error?.optString("type"), error?.optString("code")).joinToString(" ").lowercase()
    if (code == 429 && ("usage_limit" in type || "usage_not_included" in type)) {
        val resetsAt = error?.optLong("resets_at", 0L)?.takeIf { it > 0 }?.times(1_000)
            ?: error?.optLong("resets_in_seconds", 0L)?.takeIf { it > 0 }?.let { nowEpochMs + it * 1_000 }
        return CodexUsageLimitException(message, resetsAt)
    }
    return CodexResponseException(message, retryable = code == 408 || code == 429 || code >= 500)
}

internal fun isRetryableResponseFailure(code: String?, message: String): Boolean {
    val normalizedCode = code.orEmpty().lowercase()
    val normalizedMessage = message.lowercase()
    return normalizedCode.contains("overload") ||
        normalizedCode.contains("rate_limit") ||
        normalizedCode.contains("timeout") ||
        normalizedCode.contains("server_error") ||
        normalizedMessage.contains("overload") ||
        normalizedMessage.contains("try again") ||
        normalizedMessage.contains("temporarily unavailable") ||
        normalizedMessage.contains("timed out")
}

class CodexResponsesRepository(private val authenticatedClient: CodexAuthenticatedClient) {
    private val sessionId = UUID.randomUUID().toString()

    fun stream(request: CodexResponseRequest): Flow<CodexStreamEvent> = flow {
        val httpRequest = Request.Builder()
            .url("${CodexAuthenticatedClient.CODEX_BASE_URL}/responses")
            .header("Accept", "text/event-stream")
            // The per-chat cache key doubles as the session id so backend routing
            // and the prompt-cache shard follow the same conversation.
            .header("session-id", request.promptCacheKey ?: sessionId)
            .post(request.toBody())
        authenticatedClient.execute(httpRequest).use { response ->
            if (!response.isSuccessful) {
                throw responseFailure(response.code, runCatching { response.requireBodyText() }.getOrNull())
            }
            val source = response.body?.source() ?: throw IOException("AI returned an empty response")
            var completed = false
            val dataLines = mutableListOf<String>()
            while (!source.exhausted()) {
                val line = source.readUtf8Line() ?: break
                if (line.isBlank()) {
                    if (dataLines.isNotEmpty()) {
                        val data = dataLines.joinToString("\n")
                        dataLines.clear()
                        if (data != "[DONE]") {
                            val event = CodexSseParser.parse(data)
                            if (event != null) emit(event)
                            if (event is CodexStreamEvent.Completed || event is CodexStreamEvent.Failed) {
                                completed = true
                                break
                            }
                        }
                    }
                } else if (line.startsWith("data:")) {
                    dataLines += line.removePrefix("data:").trimStart()
                }
            }
            if (!completed) throw IOException("AI stream ended before completion")
        }
    }.flowOn(Dispatchers.IO)
}

private val JSON = "application/json; charset=utf-8".toMediaType()

internal fun CodexResponseRequest.toBody(): RequestBody {
    val json = toJson().toString()
    val files = buildMap<String, File> { input.forEach { if (it is CodexInputItem.Raw) putAll(it.files) } }
    return if (files.isEmpty()) json.toRequestBody(JSON) else AttachmentRequestBody(json, files)
}

private fun CodexResponseRequest.toJson(): JSONObject = JSONObject()
    .put("model", model)
    .put("instructions", instructions)
    .put("input", JSONArray().apply { input.forEach { put(it.toJson()) } })
    .put("tools", JSONArray(toolDefinitions.toString()))
    .put("tool_choice", "auto")
    .put("parallel_tool_calls", parallelToolCalls)
    .put(
        "reasoning",
        JSONObject()
            .put("effort", reasoningEffort)
            .put("summary", reasoningSummary),
    )
    .put("store", false)
    .put("stream", true)
    .put("include", JSONArray().put("reasoning.encrypted_content"))
    .apply { promptCacheKey?.takeIf(String::isNotBlank)?.let { put("prompt_cache_key", it) } }

/**
 * The request JSON with each attachment reference written as its file's data
 * URL, a chunk at a time: a 20 MB file held whole as base64, and copied at
 * every step, can run the phone out of memory. Each write opens the files
 * again, so the retry after a 401 sends the same bytes.
 */
private class AttachmentRequestBody(private val json: String, private val files: Map<String, File>) : RequestBody() {
    /** Counted by a dry run, because how many slashes get escaped depends on the bytes. */
    private val length by lazy {
        val counter = object : ForwardingSink(blackholeSink()) {
            var bytes = 0L

            override fun write(source: Buffer, byteCount: Long) {
                super.write(source, byteCount)
                bytes += byteCount
            }
        }
        counter.buffer().use { writeTo(it) }
        counter.bytes
    }

    override fun contentType() = JSON

    override fun contentLength(): Long = length

    override fun writeTo(sink: BufferedSink) {
        var written = 0
        for (match in REFERENCE.findAll(json)) {
            val id = match.groupValues[2]
            val file = files[id] ?: continue
            val reference = match.groups[1]!!.range
            sink.writeUtf8(json, written, reference.first)
            sink.writeUtf8("data:${ChatAttachments.mimeForId(id)};base64,".replace("/", SLASH))
            writeBase64(file, sink)
            written = reference.last + 1
        }
        sink.writeUtf8(json, written, json.length)
    }

    private fun writeBase64(file: File, sink: BufferedSink) {
        file.source().buffer().use { source ->
            while (!source.exhausted()) {
                source.request(CHUNK_BYTES)
                val chunk = source.readByteString(minOf(CHUNK_BYTES, source.buffer.size))
                sink.writeUtf8(chunk.base64().replace("/", SLASH))
            }
        }
    }

    private companion object {
        /** Typed text can't match: JSON writes a quote inside a string as `\"`, and these quotes are bare. */
        val REFERENCE = Regex("\"(?:image_url|file_data)\":\"(${ChatAttachments.REF_PREFIX}([^\"]+))\"")

        /** Android's JSONObject writes "/" as "\/", in base64 too. */
        val SLASH = JSONObject.quote("/").removeSurrounding("\"")

        /** A multiple of 3, so only the last chunk can end in base64 padding. */
        const val CHUNK_BYTES = 48L * 1024
    }
}

internal object CodexSseParser {
    fun parse(data: String): CodexStreamEvent? {
        val json = runCatching { JSONObject(data) }.getOrNull() ?: return null
        return when (json.optString("type")) {
            "response.output_text.delta" -> json.optString("delta").takeIf(String::isNotEmpty)
                ?.let(CodexStreamEvent::TextDelta)
            "response.reasoning_summary_text.delta", "response.reasoning_text.delta" ->
                json.optString("delta").takeIf(String::isNotEmpty)?.let(CodexStreamEvent::ReasoningDelta)
            // Summary parts arrive back to back with nothing between them; keep
            // each "**Title** body" part on its own so the chat can show it as a step.
            "response.reasoning_summary_part.added" -> CodexStreamEvent.ReasoningDelta("\n\n")
            "response.output_item.done" -> parseOutputItem(json.optJSONObject("item"))
            "response.completed" -> parseCompleted(json.optJSONObject("response"))
            "response.incomplete" -> json.optJSONObject("response").let { response ->
                parseCompleted(response).copy(
                    incompleteReason = response?.optJSONObject("incomplete_details")?.optString("reason")
                        ?.takeIf(String::isNotBlank) ?: "incomplete",
                )
            }
            "response.failed" -> parseFailure(json.optJSONObject("response"))
            else -> null
        }
    }

    private fun parseOutputItem(item: JSONObject?): CodexStreamEvent? {
        item ?: return null
        return when (item.optString("type")) {
            "function_call", "custom_tool_call" -> {
                val callId = item.optString("call_id").ifBlank { item.optString("id") }
                val name = item.optString("name")
                if (callId.isBlank() || name.isBlank()) null else CodexStreamEvent.ToolCall(
                    callId = callId,
                    name = name,
                    arguments = item.optString("arguments").ifBlank { item.optString("input", "{}") },
                )
            }
            else -> CodexStreamEvent.OutputItem(item.toString())
        }
    }

    private fun parseCompleted(response: JSONObject?): CodexStreamEvent.Completed {
        val usage = response?.optJSONObject("usage")
        return CodexStreamEvent.Completed(
            responseId = response?.optString("id")?.takeIf(String::isNotBlank),
            inputTokens = usage?.optLong("input_tokens", -1)?.takeIf { it >= 0 },
            outputTokens = usage?.optLong("output_tokens", -1)?.takeIf { it >= 0 },
            cachedInputTokens = usage?.optJSONObject("input_tokens_details")
                ?.optLong("cached_tokens", 0)
                ?.coerceAtLeast(0) ?: 0,
        )
    }

    private fun parseFailure(response: JSONObject?): CodexStreamEvent.Failed {
        val error = response?.optJSONObject("error")
        return CodexStreamEvent.Failed(
            code = error?.optString("code")?.takeIf(String::isNotBlank),
            message = error?.optString("message")?.takeIf(String::isNotBlank)
                ?: "AI could not complete the response",
        )
    }
}
