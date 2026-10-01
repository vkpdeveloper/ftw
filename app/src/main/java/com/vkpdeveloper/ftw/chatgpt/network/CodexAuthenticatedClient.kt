package com.vkpdeveloper.ftw.chatgpt.network

import com.vkpdeveloper.ftw.chatgpt.auth.CodexAuthRepository
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.util.UUID

class CodexAuthenticatedClient(
    private val client: OkHttpClient,
    private val authRepository: CodexAuthRepository,
) {
    suspend fun accountId(): String? = authRepository.currentAccount()?.accountId

    suspend fun execute(builder: Request.Builder, retryUnauthorized: Boolean = true): Response {
        val credentials = authRepository.accessToken()
        val response = client.newCall(authorize(builder, credentials.accessToken, credentials.accountId).build()).await()
        if (response.code != 401 || !retryUnauthorized) return response
        response.close()
        val refreshed = authRepository.refreshAfterUnauthorized(credentials.accessToken)
        return client.newCall(authorize(builder, refreshed.accessToken, refreshed.accountId).build()).await()
    }

    private fun authorize(builder: Request.Builder, token: String, accountId: String): Request.Builder =
        builder
            .header("Authorization", "Bearer $token")
            .header("ChatGPT-Account-ID", accountId)
            .header("originator", ORIGINATOR)
            .header("User-Agent", USER_AGENT)
            .apply {
                if (build().header("session-id") == null) header("session-id", UUID.randomUUID().toString())
            }

    companion object {
        const val CODEX_BASE_URL = "https://chatgpt.com/backend-api/codex"
        const val CHATGPT_BASE_URL = "https://chatgpt.com/backend-api"
        private const val ORIGINATOR = "ftw"
        private const val USER_AGENT = "ftw-android"
    }
}
