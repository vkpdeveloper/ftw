package com.vkpdeveloper.ftw.ai.providers

import android.content.Context
import com.vkpdeveloper.ftw.ai.AiProviderId
import com.vkpdeveloper.ftw.ai.AiSettings
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponseException
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponseRequest
import com.vkpdeveloper.ftw.chatgpt.network.CodexSseParser
import com.vkpdeveloper.ftw.chatgpt.network.CodexStreamEvent
import com.vkpdeveloper.ftw.chatgpt.network.await
import com.vkpdeveloper.ftw.chatgpt.network.requireBodyText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * Bring your own key (N09): providers paid for by the person's own key.
 * [models] doubles as the key check in Settings (listing models costs nothing).
 */
abstract class KeyProvider(context: Context, protected val client: OkHttpClient) : AiProvider {
    protected val keys = AiKeyStore(context)

    protected suspend fun key(): String = keys.get(id) ?: throw CodexResponseException("Add your ${id.label} in Settings > AI > Model.", retryable = false)

    override suspend fun isReady(): Boolean = keys.has(id)

    /** Models this key can use, newest first where the API says. Throws the API's own error when the key fails. */
    abstract override suspend fun models(): List<String>

    protected suspend fun getJson(request: Request): JSONObject = withContext(Dispatchers.IO) {
        client.newCall(request).await().use { response ->
            val text = runCatching { response.requireBodyText() }.getOrNull()
            if (!response.isSuccessful) throw keyFailure(response.code, text)
            JSONObject(text.orEmpty().ifBlank { "{}" })
        }
    }

    /**
     * POSTs [body] and streams the server-sent events through [parse]. [atEnd]
     * runs when the stream closes without a finishing event (some servers skip
     * `[DONE]`); it returns the events that close the turn, or nothing to fail.
     */
    protected fun sse(
        request: Request.Builder,
        body: JSONObject,
        parse: (String) -> List<CodexStreamEvent>,
        atEnd: () -> List<CodexStreamEvent> = { emptyList() },
    ): Flow<CodexStreamEvent> = flow {
        val call = request.header("Accept", "text/event-stream").post(body.toString().toRequestBody(JSON)).build()
        client.newCall(call).await().use { response ->
            if (!response.isSuccessful) throw keyFailure(response.code, runCatching { response.requireBodyText() }.getOrNull())
            val source = response.body?.source() ?: throw IOException("AI returned an empty response")
            val data = StringBuilder()
            var done = false
            suspend fun FlowCollector<CodexStreamEvent>.dispatch() {
                if (data.isEmpty()) return
                val events = parse(data.toString())
                data.clear()
                events.forEach { emit(it) }
                done = events.any { it is CodexStreamEvent.Completed || it is CodexStreamEvent.Failed }
            }
            while (!done && !source.exhausted()) {
                val line = source.readUtf8Line() ?: break
                when {
                    line.isBlank() -> dispatch()
                    line.startsWith("data:") -> {
                        if (data.isNotEmpty()) data.append('\n')
                        data.append(line.removePrefix("data:").trimStart())
                    }
                }
            }
            if (!done) dispatch()
            if (!done) {
                val closing = atEnd()
                if (closing.none { it is CodexStreamEvent.Completed }) throw IOException("AI stream ended before completion")
                closing.forEach { emit(it) }
            }
        }
    }.flowOn(Dispatchers.IO)

    companion object {
        internal val JSON = "application/json; charset=utf-8".toMediaType()
    }
}

/** A failed key request as one plain line. Error bodies differ (object, or Gemini's one-item list). */
internal fun keyFailure(code: Int, body: String?): CodexResponseException {
    val text = body.orEmpty().trim()
    val error = runCatching {
        if (text.startsWith("[")) JSONArray(text).optJSONObject(0)?.optJSONObject("error") else JSONObject(text).opt("error")
    }.getOrNull()
    val message = when (error) {
        is JSONObject -> error.optString("message")
        is String -> error
        else -> ""
    }.trim()
    val plain = when {
        code == 401 || code == 403 -> "The key didn't work" + (if (message.isNotBlank()) ": $message" else ".")
        message.isNotBlank() -> message
        else -> "AI request failed ($code)"
    }
    return CodexResponseException(plain, retryable = code == 408 || code == 429 || code >= 500)
}

/** An OpenAI API key, on the same Responses API the ChatGPT account uses. */
class OpenAiKeyProvider(context: Context, client: OkHttpClient = AiHttp.streaming) : KeyProvider(context, client) {
    override val id = AiProviderId.OPENAI
    override val defaultModel = "gpt-5-mini"

    override fun stream(request: CodexResponseRequest): Flow<CodexStreamEvent> = flow {
        val reasoning = request.model.startsWith("gpt-5") || Regex("^o\\d").containsMatchIn(request.model)
        val body = JSONObject()
            .put("model", request.model)
            .put("instructions", request.instructions)
            .put("input", JSONArray().apply { portableResponsesInput(request.input).forEach { put(it.toJson()) } })
            .put("tools", JSONArray(request.toolDefinitions.toString()))
            .put("tool_choice", "auto")
            .put("parallel_tool_calls", request.parallelToolCalls)
            .put("store", false)
            .put("stream", true)
            .apply {
                if (reasoning) put("reasoning", JSONObject().put("effort", request.reasoningEffort).put("summary", request.reasoningSummary))
                request.promptCacheKey?.takeIf(String::isNotBlank)?.let { put("prompt_cache_key", it) }
            }
        val call = Request.Builder().url("$BASE/responses").header("Authorization", "Bearer ${key()}")
        sse(call, body, parse = { listOfNotNull(CodexSseParser.parse(it)) }).collect { emit(it) }
    }

    override suspend fun models(): List<String> {
        val json = getJson(Request.Builder().url("$BASE/models").header("Authorization", "Bearer ${key()}").build())
        val skip = listOf("audio", "realtime", "tts", "transcribe", "image", "embedding", "search", "instruct", "moderation", "codex")
        return ids(json.optJSONArray("data"))
            .filter { id -> (id.startsWith("gpt-") || Regex("^o\\d").containsMatchIn(id)) && skip.none { it in id } }
            .sortedDescending()
    }

    private companion object {
        const val BASE = "https://api.openai.com/v1"
    }
}

/** An Anthropic API key, on the Messages API. */
class AnthropicKeyProvider(context: Context, client: OkHttpClient = AiHttp.streaming) : KeyProvider(context, client) {
    override val id = AiProviderId.ANTHROPIC
    override val defaultModel = "claude-opus-5-5"

    override fun stream(request: CodexResponseRequest): Flow<CodexStreamEvent> = flow {
        val parser = AnthropicFormat.Parser()
        sse(headers(Request.Builder().url("$BASE/messages")), AnthropicFormat.body(request), parse = parser::parse).collect { emit(it) }
    }

    override suspend fun models(): List<String> =
        ids(getJson(headers(Request.Builder().url("$BASE/models?limit=100")).build()).optJSONArray("data"))

    private suspend fun headers(builder: Request.Builder) = builder
        .header("x-api-key", key())
        .header("anthropic-version", AnthropicFormat.VERSION)

    private companion object {
        const val BASE = "https://api.anthropic.com/v1"
    }
}

/**
 * OpenAI-compatible chat completions: Google (Gemini's compatible endpoint),
 * OpenRouter, and a home server (Ollama, LM Studio) where the key is optional.
 */
class ChatCompletionsProvider(
    context: Context,
    override val id: AiProviderId,
    client: OkHttpClient = AiHttp.streaming,
) : KeyProvider(context, client) {
    private val settings = AiSettings(context)

    override val defaultModel = when (id) {
        AiProviderId.GOOGLE -> "gemini-2.5-flash"
        AiProviderId.OPENROUTER -> "openrouter/auto"
        else -> ""
    }

    private val base: String
        get() = when (id) {
            AiProviderId.GOOGLE -> "https://generativelanguage.googleapis.com/v1beta/openai"
            AiProviderId.OPENROUTER -> "https://openrouter.ai/api/v1"
            else -> settings.customUrl.trimEnd('/')
        }

    override suspend fun isReady(): Boolean = if (id == AiProviderId.CUSTOM) base.isNotBlank() else keys.has(id)

    override fun stream(request: CodexResponseRequest): Flow<CodexStreamEvent> = flow {
        val parser = ChatCompletionsFormat.Parser()
        val body = ChatCompletionsFormat.body(request, loose = id == AiProviderId.GOOGLE)
        sse(authorized(Request.Builder().url("$base/chat/completions")), body, parse = parser::parse, atEnd = parser::finish)
            .collect { emit(it) }
    }

    override suspend fun models(): List<String> {
        if (base.isBlank()) throw CodexResponseException("Add the server address first.", retryable = false)
        // OpenRouter lists models without a key, so check the key on its own.
        if (id == AiProviderId.OPENROUTER) getJson(authorized(Request.Builder().url("$base/key")).build())
        val data = getJson(authorized(Request.Builder().url("$base/models")).build()).optJSONArray("data")
        return when (id) {
            AiProviderId.GOOGLE -> ids(data).map { it.removePrefix("models/") }
                .filter { "gemini" in it && listOf("embedding", "image", "tts", "audio", "live").none { skip -> skip in it } }
            AiProviderId.OPENROUTER -> (0 until (data?.length() ?: 0)).mapNotNull { i ->
                val model = data?.optJSONObject(i) ?: return@mapNotNull null
                val params = model.optJSONArray("supported_parameters")
                val tools = params == null || (0 until params.length()).any { params.optString(it) == "tools" }
                model.optString("id").takeIf { tools && it.isNotBlank() }
            }
            else -> ids(data)
        }
    }

    private suspend fun authorized(builder: Request.Builder): Request.Builder {
        val key = if (id == AiProviderId.CUSTOM) keys.get(id) else key()
        if (!key.isNullOrBlank()) builder.header("Authorization", "Bearer $key")
        if (id == AiProviderId.OPENROUTER) builder.header("X-Title", "FTW")
        return builder
    }
}

private fun ids(data: JSONArray?): List<String> =
    (0 until (data?.length() ?: 0)).mapNotNull { data?.optJSONObject(it)?.optString("id")?.takeIf(String::isNotBlank) }
