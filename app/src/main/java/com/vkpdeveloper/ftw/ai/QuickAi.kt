package com.vkpdeveloper.ftw.ai

import android.content.Context
import com.vkpdeveloper.ftw.chatgpt.CHAT_TITLE_MODEL
import com.vkpdeveloper.ftw.chatgpt.auth.CodexAuthRepository
import com.vkpdeveloper.ftw.chatgpt.auth.CodexCredentialStore
import com.vkpdeveloper.ftw.chatgpt.network.CodexAuthenticatedClient
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponseRequest
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponsesRepository
import com.vkpdeveloper.ftw.chatgpt.network.CodexStreamEvent
import com.vkpdeveloper.ftw.chatgpt.network.DemoChatStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import okhttp3.OkHttpClient

/**
 * The fast model, for the one-shot answers ftw shows outside chat (selected
 * text). Chat stays in its own view model; this only shares its account and
 * network code.
 */
class QuickAi(context: Context) {
    private val app = context.applicationContext
    private val auth = CodexAuthRepository(CodexCredentialStore(app), client)
    private val responses = CodexResponsesRepository(CodexAuthenticatedClient(client, auth))
    private val demo = DemoChatStream.isOn(app)

    /** AI is On and there is an account (or the debug demo stream) to answer with. */
    suspend fun available(): Boolean =
        AiGate.cloudAllowed(app) && (demo || runCatching { auth.currentAccount() }.getOrNull() != null)

    /** Streams the text of one answer. */
    fun ask(instructions: String, input: List<CodexInputItem>, cacheKey: String): Flow<String> = flow {
        val request =
            CodexResponseRequest(
                model = CHAT_TITLE_MODEL,
                instructions = instructions,
                input = input,
                reasoningEffort = "low",
                promptCacheKey = cacheKey,
            )
        val stream = if (demo) DemoChatStream.stream(request) else responses.stream(request)
        stream.collect { event ->
            when (event) {
                is CodexStreamEvent.TextDelta -> emit(event.text)
                is CodexStreamEvent.Failed -> throw IOException(event.message)
                else -> Unit
            }
        }
    }

    private companion object {
        val client: OkHttpClient =
            OkHttpClient.Builder()
                .readTimeout(30, TimeUnit.SECONDS)
                .callTimeout(60, TimeUnit.SECONDS)
                .build()
    }
}
