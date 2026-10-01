package com.vkpdeveloper.ftw.chatgpt.auth

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient

class CodexAuthRepository(
    private val credentialStore: CodexCredentialStore,
    client: OkHttpClient,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val api = CodexAuthApi(client)

    fun startBrowserLogin(): BrowserAuthSession = api.startBrowserLogin()

    suspend fun completeBrowserLogin(session: BrowserAuthSession, timeoutMs: Long): CodexAccount {
        val snapshot = credentialStore.readSnapshot()
        val tokens = api.completeBrowserLogin(session, timeoutMs)
        val credentials = credentialsFrom(tokens, previous = null)
        if (!credentialStore.writeIfCurrent(snapshot, credentials)) {
            throw CodexAuthException("ChatGPT sign in was cancelled because the account changed")
        }
        return JwtClaims.account(credentials)
    }

    suspend fun currentAccount(): CodexAccount? = credentialStore.read()?.let(JwtClaims::account)

    suspend fun accessToken(): CodexCredentials {
        val existing = credentialStore.read() ?: throw CodexAuthException("Not signed in")
        if (!existing.isExpired(clock())) return existing
        return refreshMutex.withLock {
            val snapshot = credentialStore.readSnapshot()
            val latest = snapshot.credentials ?: throw CodexAuthException("Not signed in")
            if (!latest.isExpired(clock())) return@withLock latest
            refreshUnlocked(snapshot, latest)
        }
    }

    suspend fun refreshAfterUnauthorized(failedAccessToken: String): CodexCredentials = refreshMutex.withLock {
        val snapshot = credentialStore.readSnapshot()
        val latest = snapshot.credentials ?: throw CodexAuthException("Not signed in")
        if (latest.accessToken != failedAccessToken) return@withLock latest
        refreshUnlocked(snapshot, latest)
    }

    suspend fun logout() = credentialStore.clear()

    private suspend fun refreshUnlocked(
        snapshot: CodexCredentialSnapshot,
        credentials: CodexCredentials,
    ): CodexCredentials = try {
        val refreshed = credentialsFrom(api.refresh(credentials.refreshToken), credentials)
        if (!credentialStore.writeIfCurrent(snapshot, refreshed)) {
            throw CodexAuthException("ChatGPT account changed while refreshing the session")
        }
        refreshed
    } catch (error: CodexRefreshException) {
        if (error.isTerminal) credentialStore.clearIfCurrent(snapshot)
        throw error
    }

    private fun credentialsFrom(tokens: TokenResponse, previous: CodexCredentials?): CodexCredentials {
        val idToken = tokens.idToken ?: previous?.idToken
        val accountId = JwtClaims.accountId(idToken, tokens.accessToken) ?: previous?.accountId
            ?: throw CodexAuthException("ChatGPT account was missing from the login response")
        return CodexCredentials(
            accessToken = tokens.accessToken,
            refreshToken = tokens.refreshToken ?: previous?.refreshToken
                ?: throw CodexAuthException("Refresh token was missing from the login response"),
            idToken = idToken,
            accountId = accountId,
            expiresAtEpochMs = JwtClaims.expiryEpochMs(tokens.accessToken, clock()),
        )
    }

    private companion object {
        val refreshMutex = Mutex()
    }
}
