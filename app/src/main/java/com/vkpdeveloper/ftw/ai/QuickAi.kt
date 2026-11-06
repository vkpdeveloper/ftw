package com.vkpdeveloper.ftw.ai

import android.content.Context
import com.vkpdeveloper.ftw.chatgpt.CHAT_TITLE_MODEL
import com.vkpdeveloper.ftw.chatgpt.auth.CodexAuthRepository
import com.vkpdeveloper.ftw.chatgpt.auth.CodexCredentialStore
import com.vkpdeveloper.ftw.chatgpt.network.CodexAuthenticatedClient
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponseException
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponseRequest
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponsesRepository
import com.vkpdeveloper.ftw.chatgpt.network.CodexStreamEvent
import com.vkpdeveloper.ftw.chatgpt.network.DemoChatStream
import com.vkpdeveloper.ftw.data.Prefs
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject

/** What a short answer streams: text so far, then the sources it cited. */
sealed interface QuickEvent {
    data class Text(val delta: String) : QuickEvent

    /** The model searched the web for this answer. */
    data object Searched : QuickEvent

    data class Sources(val urls: List<String>) : QuickEvent

    data class Call(val call: CodexStreamEvent.ToolCall) : QuickEvent

    data class Item(val rawJson: String) : QuickEvent
}

/**
 * The fast model, for the one-shot answers FTW shows outside chat: the drawer's
 * answer row, selected text, the screen, capture. Chat stays in its own
 * view model; this only shares its account and network code.
 */
class QuickAi(context: Context) {
    private val app = context.applicationContext
    private val prefs = Prefs(app)
    private val auth = CodexAuthRepository(CodexCredentialStore(app), client)
    private val responses = CodexResponsesRepository(CodexAuthenticatedClient(client, auth))
    private val demo = DemoChatStream.isOn(app)

    /** Chat is on and there is an account (or the debug demo stream) to answer with. */
    suspend fun available(): Boolean =
        prefs.chatGptEnabled && (demo || runCatching { auth.currentAccount() }.getOrNull() != null)

    /**
     * Streams one answer. With [web] the hosted web search tool rides along; a
     * backend that refuses it gets the same request again without it, once.
     */
    fun ask(
        instructions: String,
        input: List<CodexInputItem>,
        web: Boolean = false,
        tools: JSONArray = JSONArray(),
        cacheKey: String? = null,
        model: String = QUICK_MODEL,
    ): Flow<QuickEvent> = flow {
        val withWeb = web && webSupported
        val request =
            CodexResponseRequest(
                model = model,
                instructions = instructions,
                input = input,
                toolDefinitions = if (withWeb) JSONArray(tools.toString()).put(WEB_SEARCH) else tools,
                reasoningEffort = QUICK_REASONING,
                promptCacheKey = cacheKey,
            )
        val stream = if (demo) DemoChatStream::stream else responses::stream
        var rejectedWeb = false
        stream(request)
            .catch { error ->
                if (withWeb && error is CodexResponseException && !error.retryable && rejectsWebSearch(error.message)) {
                    rejectedWeb = true
                } else throw error
            }
            .collect { event ->
                when (event) {
                    is CodexStreamEvent.TextDelta -> emit(QuickEvent.Text(event.text))
                    is CodexStreamEvent.ToolCall -> emit(QuickEvent.Call(event))
                    is CodexStreamEvent.OutputItem -> {
                        val item = runCatching { JSONObject(event.rawJson) }.getOrNull()
                        if (item?.optString("type") == "web_search_call") emit(QuickEvent.Searched)
                        val sources = item?.let(::citedUrls).orEmpty()
                        if (sources.isNotEmpty()) emit(QuickEvent.Sources(sources))
                        emit(QuickEvent.Item(event.rawJson))
                    }
                    is CodexStreamEvent.Failed -> throw IOException(event.message)
                    else -> Unit
                }
            }
        if (rejectedWeb) {
            webSupported = false
            ask(instructions, input, web = false, tools, cacheKey, model).collect { emit(it) }
        }
    }

    companion object {
        const val QUICK_MODEL = CHAT_TITLE_MODEL
        private const val QUICK_REASONING = "low"
        private val WEB_SEARCH = JSONObject().put("type", "web_search")

        /** Cleared for the process once the backend says no, so later asks skip it. */
        @Volatile private var webSupported = true

        private val client =
            OkHttpClient.Builder()
                .readTimeout(30, TimeUnit.SECONDS)
                .callTimeout(60, TimeUnit.SECONDS)
                .build()

        /** The hosted web search tool, while the backend hasn't refused it. Chat uses this too. */
        fun webSearchTool(): JSONObject? = if (webSupported) JSONObject(WEB_SEARCH.toString()) else null

        /** True when [error] is the backend refusing web search; it is then left out from here on. */
        fun dropWebSearchAfter(error: Throwable): Boolean {
            val refused = webSupported && error is CodexResponseException && !error.retryable && rejectsWebSearch(error.message)
            if (refused) webSupported = false
            return refused
        }

        internal fun rejectsWebSearch(message: String?): Boolean {
            val text = message.orEmpty().lowercase()
            return "web_search" in text || ("tool" in text && ("support" in text || "invalid" in text))
        }

        /** Distinct cited links in a finished message item, in the order cited. */
        internal fun citedUrls(item: JSONObject): List<String> {
            if (item.optString("type") != "message") return emptyList()
            val content = item.optJSONArray("content") ?: return emptyList()
            val urls = linkedSetOf<String>()
            for (i in 0 until content.length()) {
                val annotations = content.optJSONObject(i)?.optJSONArray("annotations") ?: continue
                for (j in 0 until annotations.length()) {
                    val annotation = annotations.optJSONObject(j) ?: continue
                    if (annotation.optString("type") == "url_citation") {
                        annotation.optString("url").takeIf { it.startsWith("http") }?.let(urls::add)
                    }
                }
            }
            return urls.toList()
        }

        /** "https://www.bmrc.co.in/x?y" -> "bmrc.co.in" */
        fun domain(url: String): String =
            url.substringAfter("://").substringBefore('/').substringBefore('?').removePrefix("www.")
    }
}
