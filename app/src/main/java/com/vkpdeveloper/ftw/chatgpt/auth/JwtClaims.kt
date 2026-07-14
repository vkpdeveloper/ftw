package com.vkpdeveloper.ftw.chatgpt.auth

import android.util.Base64
import org.json.JSONObject

internal object JwtClaims {
    fun payload(token: String?): JSONObject? {
        if (token.isNullOrBlank()) return null
        val parts = token.split('.')
        if (parts.size != 3) return null
        return runCatching {
            val decoded = Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            JSONObject(String(decoded, Charsets.UTF_8))
        }.getOrNull()
    }

    fun accountId(idToken: String?, accessToken: String): String? {
        val claims = payload(idToken) ?: payload(accessToken) ?: return null
        claims.optString("chatgpt_account_id").takeIf(String::isNotBlank)?.let { return it }
        val auth = claims.optJSONObject("https://api.openai.com/auth")
        auth?.optString("chatgpt_account_id")?.takeIf(String::isNotBlank)?.let { return it }
        return claims.optJSONArray("organizations")
            ?.optJSONObject(0)
            ?.optString("id")
            ?.takeIf(String::isNotBlank)
    }

    fun expiryEpochMs(accessToken: String, nowEpochMs: Long): Long {
        val seconds = payload(accessToken)?.optLong("exp", 0L) ?: 0L
        return if (seconds > 0) seconds * 1_000L else nowEpochMs + 3_600_000L
    }

    fun account(credentials: CodexCredentials): CodexAccount {
        val claims = payload(credentials.idToken) ?: payload(credentials.accessToken)
        val auth = claims?.optJSONObject("https://api.openai.com/auth")
        return CodexAccount(
            accountId = credentials.accountId,
            email = claims?.optString("email")?.takeIf(String::isNotBlank),
            planType = auth?.optString("chatgpt_plan_type")?.takeIf(String::isNotBlank)
                ?: claims?.optString("chatgpt_plan_type")?.takeIf(String::isNotBlank),
        )
    }
}
