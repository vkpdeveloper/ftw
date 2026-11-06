package com.vkpdeveloper.ftw.ai.providers

import android.content.Context
import com.vkpdeveloper.ftw.ai.AiProviderId
import com.vkpdeveloper.ftw.chatgpt.auth.CodexAuthRepository
import com.vkpdeveloper.ftw.chatgpt.auth.CodexCredentialStore
import com.vkpdeveloper.ftw.chatgpt.network.CodexAuthenticatedClient
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponseRequest
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponsesRepository
import com.vkpdeveloper.ftw.chatgpt.network.CodexStreamEvent
import kotlinx.coroutines.flow.Flow
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * A place answers come from. Every provider speaks FTW's one request shape
 * ([CodexResponseRequest], Responses API style) and streams the same events,
 * translating tools and transcript items to its own API inside.
 */
interface AiProvider {
    val id: AiProviderId

    /** Default model when a route names none. */
    val defaultModel: String

    suspend fun isReady(): Boolean

    /** Models this provider offers, for Settings > AI > Model. */
    suspend fun models(): List<String> = listOf(defaultModel)

    fun stream(request: CodexResponseRequest): Flow<CodexStreamEvent>
}

/** The signed-in ChatGPT account (Codex OAuth), the original path. */
class ChatGptProvider(context: Context, client: OkHttpClient = AiHttp.streaming) : AiProvider {
    private val auth = CodexAuthRepository(CodexCredentialStore(context.applicationContext), client)
    private val responses = CodexResponsesRepository(CodexAuthenticatedClient(client, auth))
    override val id = AiProviderId.CHATGPT
    override val defaultModel = "gpt-5.6-terra"

    override suspend fun isReady(): Boolean = runCatching { auth.currentAccount() != null }.getOrDefault(false)

    override fun stream(request: CodexResponseRequest): Flow<CodexStreamEvent> =
        responses.stream(request.copy(input = withoutPrivateItems(request.input)))
}

object AiHttp {
    /**
     * No overall deadline: answers stream for as long as the model writes. A
     * stream silent for two minutes has stalled (often a wifi to mobile
     * switch), so the read times out and the caller's retry takes over (C13).
     * Long thinking still sends summary events, so a healthy stream is never
     * this quiet.
     */
    val streaming: OkHttpClient by lazy {
        OkHttpClient.Builder().readTimeout(120, TimeUnit.SECONDS).build()
    }

    val short: OkHttpClient by lazy {
        OkHttpClient.Builder().readTimeout(20, TimeUnit.SECONDS).callTimeout(30, TimeUnit.SECONDS).build()
    }
}
