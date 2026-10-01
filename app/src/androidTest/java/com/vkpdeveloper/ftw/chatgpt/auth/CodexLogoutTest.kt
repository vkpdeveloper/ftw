package com.vkpdeveloper.ftw.chatgpt.auth

import android.app.Application
import android.util.Base64
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.vkpdeveloper.ftw.chatgpt.ChatGptAccountState
import com.vkpdeveloper.ftw.chatgpt.ChatGptUiState
import com.vkpdeveloper.ftw.chatgpt.ChatGptViewModel
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.Socket
import java.security.KeyStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class CodexLogoutTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val prefs = Prefs(application)
    private val store = CodexCredentialStore(application)
    private val viewModels = ViewModelStore()
    private var previousEnabled = false

    @Before
    fun setUp() = runBlocking {
        previousEnabled = prefs.chatGptEnabled
        prefs.chatGptEnabled = false
        store.clear()
    }

    @After
    fun tearDown() = runBlocking {
        withContext(Dispatchers.Main) { viewModels.clear() }
        store.clear()
        prefs.chatGptEnabled = previousEnabled
    }

    @Test
    fun settingsRefreshCannotCancelSignOut() = runBlocking {
        val viewModel = withContext(Dispatchers.Main) {
            ViewModelProvider(
                viewModels,
                ViewModelProvider.AndroidViewModelFactory(application),
            )[ChatGptViewModel::class.java]
        }
        store.write(credentials())
        val lock = credentialMutex(viewModel)
        lock.lock()
        try {
            withContext(Dispatchers.Main) {
                prefs.chatGptEnabled = false
                viewModel.disconnect()
                viewModel.refreshLocalSettings()
                prefs.chatGptEnabled = true
                viewModel.refreshLocalSettings()
            }
        } finally {
            lock.unlock()
        }
        withTimeout(5_000) {
            while (store.read() != null) yield()
        }

        assertFalse(File(application.noBackupFilesDir, "chatgpt_credentials.enc").exists())
        assertFalse(KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            .containsAlias("ftw_chatgpt_credentials_v1"))
        assertNull(CodexAuthRepository(CodexCredentialStore(application), OkHttpClient()).currentAccount())
        assertEquals(ChatGptAccountState.SIGNED_OUT, viewModel.uiState.value.accountState)
    }

    @Test
    fun clearingViewModelCannotInterruptCredentialDeletion() = runBlocking {
        val viewModel = withContext(Dispatchers.Main) {
            ViewModelProvider(
                viewModels,
                ViewModelProvider.AndroidViewModelFactory(application),
            )[ChatGptViewModel::class.java]
        }
        store.write(credentials())
        val lock = credentialMutex(viewModel)
        lock.lock()
        try {
            withContext(Dispatchers.Main) {
                viewModel.disconnect()
                viewModels.clear()
            }
        } finally {
            lock.unlock()
        }
        withTimeout(5_000) {
            while (store.read() != null) yield()
        }
        assertNull(store.read())
    }

    @Test
    fun resumedChatRechecksAccountAfterSignOutElsewhere() = runBlocking {
        val viewModel = withContext(Dispatchers.Main) {
            ViewModelProvider(
                viewModels,
                ViewModelProvider.AndroidViewModelFactory(application),
            )[ChatGptViewModel::class.java]
        }
        store.write(credentials())
        withContext(Dispatchers.Main) {
            @Suppress("UNCHECKED_CAST")
            val state = ChatGptViewModel::class.java.getDeclaredField("mutableUiState")
                .apply { isAccessible = true }.get(viewModel) as MutableStateFlow<ChatGptUiState>
            state.value = state.value.copy(
                accountState = ChatGptAccountState.READY,
                accountLabel = "Previous account",
            )
        }
        CodexAuthRepository(CodexCredentialStore(application), OkHttpClient()).logout()
        withContext(Dispatchers.Main) {
            prefs.chatGptEnabled = true
            viewModel.refreshLocalSettings()
        }
        withTimeout(5_000) {
            while (viewModel.uiState.value.accountState != ChatGptAccountState.SIGNED_OUT) yield()
        }
        assertNull(viewModel.uiState.value.accountLabel)
    }

    @Test
    fun refreshFromAnotherRepositoryCannotRestoreSignedOutTokens() = runBlocking {
        store.write(credentials())
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            started.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS))
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("""{"access_token":"refreshed-access","refresh_token":"refreshed-refresh"}"""
                    .toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val refreshing = CodexAuthRepository(CodexCredentialStore(application), client)
        val signingOut = CodexAuthRepository(CodexCredentialStore(application), OkHttpClient())
        val result = async { runCatching { refreshing.refreshAfterUnauthorized("original-access") } }
        try {
            withTimeout(5_000) { started.await() }
            signingOut.logout()
        } finally {
            release.countDown()
        }

        assertTrue(result.await().exceptionOrNull() is CodexAuthException)
        assertNull(store.read())
        assertNull(signingOut.currentAccount())
    }

    @Test
    fun pendingBrowserLoginCannotRestoreSignedOutTokens() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val accessToken = jwt(JSONObject().put("chatgpt_account_id", "test-account"))
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            started.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS))
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(JSONObject().put("access_token", accessToken).put("refresh_token", "test-refresh")
                    .toString().toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val auth = CodexAuthRepository(store, client)
        auth.startBrowserLogin().use { session ->
            val result = async(start = CoroutineStart.UNDISPATCHED) {
                runCatching { auth.completeBrowserLogin(session, 5_000) }
            }
            try {
                withContext(Dispatchers.IO) {
                    val port = java.net.URI(session.redirectUri).port
                    Socket("127.0.0.1", port).use { socket ->
                        socket.getOutputStream().write(
                            "GET /auth/callback?code=test-code&state=${session.state} HTTP/1.1\r\nHost: localhost\r\n\r\n"
                                .toByteArray(Charsets.US_ASCII),
                        )
                        socket.getOutputStream().flush()
                        socket.getInputStream().readBytes()
                    }
                }
                withTimeout(5_000) { started.await() }
                auth.logout()
            } finally {
                release.countDown()
            }
            assertTrue(result.await().exceptionOrNull() is CodexAuthException)
        }
        assertNull(store.read())
    }

    private fun credentialMutex(viewModel: ChatGptViewModel): Mutex {
        // Hold storage busy so cancellation is tested before deletion can run.
        val auth = ChatGptViewModel::class.java.getDeclaredField("auth")
            .apply { isAccessible = true }.get(viewModel)
        val credentials = CodexAuthRepository::class.java.getDeclaredField("credentialStore")
            .apply { isAccessible = true }.get(auth)
        return CodexCredentialStore::class.java.getDeclaredField("mutex")
            .apply { isAccessible = true }.get(credentials) as Mutex
    }

    private fun jwt(claims: JSONObject): String = "test." + Base64.encodeToString(
        claims.toString().toByteArray(Charsets.UTF_8),
        Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
    ) + ".test"

    private fun credentials() = CodexCredentials(
        accessToken = "original-access",
        refreshToken = "original-refresh",
        idToken = null,
        accountId = "test-account",
        expiresAtEpochMs = System.currentTimeMillis() + 3_600_000L,
    )
}
