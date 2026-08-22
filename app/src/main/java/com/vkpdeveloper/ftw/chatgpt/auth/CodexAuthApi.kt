package com.vkpdeveloper.ftw.chatgpt.auth

import com.vkpdeveloper.ftw.chatgpt.network.await
import com.vkpdeveloper.ftw.chatgpt.network.requireBodyText
import kotlinx.coroutines.delay
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException

data class DeviceCodeSession(
    val verificationUrl: String,
    val userCode: String,
    val deviceAuthId: String,
    val pollingIntervalSeconds: Long,
)

internal data class TokenResponse(
    val accessToken: String,
    val refreshToken: String?,
    val idToken: String?,
)

internal class CodexAuthApi(private val client: OkHttpClient) {
    fun startBrowserLogin(): BrowserAuthSession = CodexBrowserOAuth.createSession()

    suspend fun completeBrowserLogin(session: BrowserAuthSession, timeoutMs: Long): TokenResponse {
        val code = session.awaitAuthorizationCode(timeoutMs)
        return exchangeAuthorizationCode(code, session.codeVerifier, session.redirectUri)
    }

    suspend fun requestDeviceCode(): DeviceCodeSession {
        val body = JSONObject().put("client_id", CLIENT_ID).toString().toRequestBody(JSON)
        val request = Request.Builder().url("$ISSUER/api/accounts/deviceauth/usercode").post(body).build()
        client.newCall(request).await().use { response ->
            val text = response.requireBodyText()
            if (!response.isSuccessful) throw CodexAuthException("Device authorization failed", response.code)
            val json = JSONObject(text)
            return DeviceCodeSession(
                verificationUrl = "$ISSUER/codex/device",
                userCode = json.getString("user_code"),
                deviceAuthId = json.getString("device_auth_id"),
                pollingIntervalSeconds = json.optString("interval", "5").toLongOrNull()?.coerceAtLeast(1) ?: 5,
            )
        }
    }

    suspend fun completeDeviceCode(session: DeviceCodeSession, timeoutMs: Long = 15 * 60_000L): TokenResponse {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val requestBody = JSONObject()
                .put("device_auth_id", session.deviceAuthId)
                .put("user_code", session.userCode)
                .toString()
                .toRequestBody(JSON)
            val request = Request.Builder().url("$ISSUER/api/accounts/deviceauth/token").post(requestBody).build()
            client.newCall(request).await().use { response ->
                val text = response.requireBodyText()
                if (response.isSuccessful) {
                    val result = JSONObject(text)
                    return exchangeAuthorizationCode(
                        code = result.getString("authorization_code"),
                        verifier = result.getString("code_verifier"),
                        redirectUri = "$ISSUER/deviceauth/callback",
                    )
                }
                if (response.code != 403 && response.code != 404) {
                    throw CodexAuthException("Device authorization failed", response.code)
                }
            }
            delay(session.pollingIntervalSeconds * 1_000L + 3_000L)
        }
        throw CodexAuthException("Device authorization timed out")
    }

    suspend fun refresh(refreshToken: String): TokenResponse {
        val body = JSONObject()
            .put("client_id", CLIENT_ID)
            .put("grant_type", "refresh_token")
            .put("refresh_token", refreshToken)
            .toString()
            .toRequestBody(JSON)
        val request = Request.Builder().url("$ISSUER/oauth/token").post(body).build()
        client.newCall(request).await().use { response ->
            val text = response.requireBodyText()
            if (!response.isSuccessful) {
                val code = runCatching {
                    val json = JSONObject(text)
                    val error = json.opt("error")
                    if (error is JSONObject) error.optString("code") else error?.toString()
                }.getOrNull()
                throw CodexRefreshException(code, response.code)
            }
            return parseTokenResponse(JSONObject(text))
        }
    }

    private suspend fun exchangeAuthorizationCode(
        code: String,
        verifier: String,
        redirectUri: String,
    ): TokenResponse {
        val form = "grant_type=authorization_code" +
            "&code=${urlEncode(code)}" +
            "&redirect_uri=${urlEncode(redirectUri)}" +
            "&client_id=${urlEncode(CLIENT_ID)}" +
            "&code_verifier=${urlEncode(verifier)}"
        val request = Request.Builder()
            .url("$ISSUER/oauth/token")
            .post(form.toRequestBody(FORM))
            .build()
        client.newCall(request).await().use { response ->
            val text = response.requireBodyText()
            if (!response.isSuccessful) throw CodexAuthException("Token exchange failed", response.code)
            return parseTokenResponse(JSONObject(text))
        }
    }

    private fun parseTokenResponse(json: JSONObject) = TokenResponse(
        accessToken = json.getString("access_token"),
        refreshToken = json.optString("refresh_token").takeIf(String::isNotBlank),
        idToken = json.optString("id_token").takeIf(String::isNotBlank),
    )

    private fun urlEncode(value: String): String = java.net.URLEncoder.encode(value, Charsets.UTF_8.name())

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
        val FORM = "application/x-www-form-urlencoded".toMediaType()
    }
}

open class CodexAuthException(message: String, val statusCode: Int? = null) : IOException(message)

class CodexRefreshException(val backendCode: String?, statusCode: Int) :
    CodexAuthException("ChatGPT session could not be refreshed", statusCode) {
    val isTerminal: Boolean = statusCode == 401 || backendCode in setOf(
        "invalid_grant",
        "refresh_token_expired",
        "refresh_token_reused",
        "refresh_token_invalidated",
    )
}

internal const val CLIENT_ID = "app_EMoamEEZ73f0CkXaXp7hrann"
internal const val ISSUER = "https://auth.openai.com"
