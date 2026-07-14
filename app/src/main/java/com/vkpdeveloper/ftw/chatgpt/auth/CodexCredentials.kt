package com.vkpdeveloper.ftw.chatgpt.auth

data class CodexCredentials(
    val accessToken: String,
    val refreshToken: String,
    val idToken: String?,
    val accountId: String,
    val expiresAtEpochMs: Long,
) {
    fun isExpired(nowEpochMs: Long, skewMs: Long = 60_000L): Boolean =
        expiresAtEpochMs <= nowEpochMs + skewMs
}

data class CodexAccount(
    val accountId: String,
    val email: String?,
    val planType: String?,
)
