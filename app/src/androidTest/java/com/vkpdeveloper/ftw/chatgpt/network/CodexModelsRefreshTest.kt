package com.vkpdeveloper.ftw.chatgpt.network

import android.app.Application
import android.content.Context
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.vkpdeveloper.ftw.chatgpt.ChatGptAccountState
import com.vkpdeveloper.ftw.chatgpt.ChatGptPersonaPreset
import com.vkpdeveloper.ftw.chatgpt.ChatGptViewModel
import com.vkpdeveloper.ftw.chatgpt.auth.CodexAuthRepository
import com.vkpdeveloper.ftw.chatgpt.auth.CodexCredentialStore
import com.vkpdeveloper.ftw.chatgpt.auth.CodexCredentials
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class CodexModelsRefreshTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val prefs = Prefs(application)
    private val store = CodexCredentialStore(application)
    private val cache = File(application.noBackupFilesDir, "chatgpt_models_cache.json")
    private var previousPrefs: Map<String, *> = emptyMap<String, Any>()
    private var previousCache: ByteArray? = null
    private val viewModels = ViewModelStore()

    @Before
    fun setUp(): Unit = runBlocking {
        previousPrefs = application.getSharedPreferences("com.vkpdeveloper.ftw", 0).all
        previousCache = cache.takeIf(File::exists)?.readBytes()
        prefs.chatGptEnabled = false
        prefs.chatGptModel = CodexModelsRepository.DEFAULT_MODEL
        store.clear()
        cache.delete()
        WorkManagerTestInitHelper.initializeTestWorkManager(application, Configuration.Builder().build())
    }

    @After
    fun tearDown(): Unit = runBlocking {
        withContext(Dispatchers.Main) { viewModels.clear() }
        val manager = WorkManager.getInstance(application)
        manager.cancelAllWork()
        withTimeout(5_000) {
            manager.getWorkInfosForUniqueWorkFlow(CodexModelsWorker.WORK_NAME).first { work ->
                work.all { it.state.isFinished }
            }
        }
        store.clear()
        cache.delete()
        previousCache?.let(cache::writeBytes)
        val editor = application.getSharedPreferences("com.vkpdeveloper.ftw", 0).edit().clear()
        previousPrefs.forEach { (key, value) ->
            when (value) {
                is Boolean -> editor.putBoolean(key, value)
                is String -> editor.putString(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
            }
        }
        editor.commit()
    }

    @Test
    fun dailyRefreshIsUniqueNetworkConstrainedAndCancelledWhenDisabled(): Unit = runBlocking {
        prefs.chatGptEnabled = true
        CodexModelsWorker.sync(application)
        CodexModelsWorker.sync(application)
        val manager = WorkManager.getInstance(application)
        val work = withTimeout(5_000) {
            manager.getWorkInfosForUniqueWorkFlow(CodexModelsWorker.WORK_NAME).first { it.isNotEmpty() }
        }
        assertEquals(1, work.size)
        assertEquals(NetworkType.CONNECTED, work.single().constraints.requiredNetworkType)
        assertEquals(TimeUnit.DAYS.toMillis(1), work.single().periodicityInfo?.repeatIntervalMillis)

        prefs.chatGptEnabled = false
        CodexModelsWorker.sync(application)
        withTimeout(5_000) {
            manager.getWorkInfosForUniqueWorkFlow(CodexModelsWorker.WORK_NAME).first { work ->
                work.all { it.state.isFinished }
            }
        }
    }

    @Test
    fun catalogRefreshUsesCurrentVersionAndRevalidatesAfterOneDay(): Unit = runBlocking {
        store.write(credentials())
        val requests = AtomicInteger()
        val client = client { request ->
            assertEquals(CodexModelsRepository.CLIENT_VERSION, request.url.queryParameter("client_version"))
            if (requests.incrementAndGet() == 1) {
                response(request, catalog("gpt-6.1-sol"), etag = "catalog-1")
            } else {
                assertEquals("catalog-1", request.header("If-None-Match"))
                response(request, "", code = 304)
            }
        }
        val models = repository(client)
        assertEquals("gpt-6.1-sol", models.refresh().single().id)
        models.refresh()
        assertEquals(1, requests.get())
        ageCache()
        assertEquals("gpt-6.1-sol", models.refresh().single().id)
        assertEquals(2, requests.get())
        models.refresh()
        assertEquals(2, requests.get())
    }

    @Test
    fun failedRefreshRetainsLastCatalogAndWorkerRetries(): Unit = runBlocking {
        store.write(credentials())
        repository(client { response(it, catalog("gpt-6.1-sol")) }).refresh()
        val originalCache = cache.readText()
        val offline = client { throw IOException("Offline") }
        val models = repository(offline)
        assertEquals("gpt-6.1-sol", models.models(forceRefresh = true).single().id)
        assertEquals(originalCache, cache.readText())
        prefs.chatGptEnabled = true
        assertEquals(ListenableWorker.Result.retry(), worker(offline).doWork())
        assertEquals(originalCache, cache.readText())
    }

    @Test
    fun workerUpdatesCacheWithoutOpeningSettingsAndSkipsSignedOutAccounts(): Unit = runBlocking {
        val requests = AtomicInteger()
        val client = client { request ->
            requests.incrementAndGet()
            response(request, catalog("gpt-6-luna"))
        }
        prefs.chatGptEnabled = true
        assertEquals(ListenableWorker.Result.success(), worker(client).doWork())
        assertEquals(0, requests.get())
        store.write(credentials())
        assertEquals(ListenableWorker.Result.success(), worker(client).doWork())
        assertEquals("gpt-6-luna", repository(client).cachedModels().single().id)
        assertEquals(1, requests.get())
        prefs.chatGptEnabled = false
        assertEquals(ListenableWorker.Result.success(), worker(client).doWork())
        assertEquals(1, requests.get())
    }

    @Test
    fun aDifferentAccountCannotUseThePreviousAccountsCatalog(): Unit = runBlocking {
        store.write(credentials())
        repository(client { response(it, catalog("account-one-only")) }).refresh()
        store.write(credentials("account-two"))
        val models = repository(client { throw IOException("Offline") }).models()
        assertFalse(models.any { it.id == "account-one-only" })
    }

    @Test
    fun loginFinishingAfterSettingsResumesUpdatesWithoutAnotherResume(): Unit = runBlocking {
        val client = client { request ->
            response(request, if (request.url.encodedPath.endsWith("/models")) catalog("gpt-6-luna") else "{}")
        }
        val viewModel = settingsViewModel(client)
        withContext(Dispatchers.Main) {
            prefs.chatGptEnabled = true
            viewModel.refreshLocalSettings()
        }
        store.write(credentials())
        withTimeout(5_000) {
            while (viewModel.uiState.value.availableModels.none { it.id == "gpt-6-luna" } ||
                viewModel.uiState.value.accountState != ChatGptAccountState.READY
            ) yield()
        }
        store.clear()
        withTimeout(5_000) {
            while (viewModel.uiState.value.accountState != ChatGptAccountState.SIGNED_OUT) yield()
        }
    }

    @Test
    fun returningFromLoginAndBotSetupRefreshesSettingsBeforeUsageCompletes(): Unit = runBlocking {
        val usageStarted = CountDownLatch(1)
        val releaseUsage = CountDownLatch(1)
        val client = client { request ->
            if (request.url.encodedPath.endsWith("/models")) {
                response(request, catalog("gpt-6.1-sol"))
            } else {
                usageStarted.countDown()
                check(releaseUsage.await(10, TimeUnit.SECONDS))
                response(request, "{}")
            }
        }
        val viewModel = settingsViewModel(client)
        try {
            store.write(credentials())
            withContext(Dispatchers.Main) {
                prefs.chatGptEnabled = true
                prefs.chatGptBotName = "Updated bot"
                prefs.chatGptPersonaPreset = "deadpan"
                prefs.chatGptCustomPersona = "Updated instructions"
                viewModel.refreshLocalSettings()
            }
            withContext(Dispatchers.IO) { assertTrue(usageStarted.await(5, TimeUnit.SECONDS)) }
            val state = viewModel.uiState.value
            assertEquals(ChatGptAccountState.READY, state.accountState)
            assertEquals(listOf("gpt-6.1-sol"), state.availableModels.map { it.id })
            assertEquals("Updated bot", state.persona.botName)
            assertEquals(ChatGptPersonaPreset.DEADPAN, state.persona.preset)
            assertEquals("Updated instructions", state.persona.customInstructions)
            // Showing an offline fallback must not overwrite the user's saved model.
            assertEquals("gpt-5.6-terra", prefs.chatGptModel)
            releaseUsage.countDown()
            withContext(Dispatchers.Main) { viewModel.selectModel("gpt-6.1-sol") }
            assertEquals("gpt-6.1-sol", prefs.chatGptModel)

            store.clear()
            withContext(Dispatchers.Main) { viewModel.refreshLocalSettings() }
            withTimeout(5_000) {
                while (viewModel.uiState.value.accountState != ChatGptAccountState.SIGNED_OUT) yield()
            }
            assertTrue(viewModel.uiState.value.availableModels.isEmpty())
        } finally {
            releaseUsage.countDown()
            withContext(Dispatchers.Main) { viewModels.clear() }
        }
    }

    private suspend fun settingsViewModel(client: OkHttpClient): ChatGptViewModel = withContext(Dispatchers.Main) {
        ChatGptViewModel(application, client).also { viewModels.put("settings", it) }
    }

    private fun repository(client: OkHttpClient) = CodexModelsRepository(
        application,
        CodexAuthenticatedClient(client, CodexAuthRepository(store, client)),
        CodexModelsRepository.CLIENT_VERSION,
    )

    private fun worker(client: OkHttpClient): CodexModelsWorker =
        TestListenableWorkerBuilder<CodexModelsWorker>(application)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(context: Context, name: String, parameters: WorkerParameters): ListenableWorker =
                    CodexModelsWorker(context, parameters, client)
            }).build()

    private fun ageCache() {
        val json = JSONObject(cache.readText()).put("fetched_at", System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1))
        cache.writeText(json.toString())
    }

    private fun credentials(accountId: String = "test-account") = CodexCredentials(
        "synthetic-access", "synthetic-refresh", null, accountId, System.currentTimeMillis() + 3_600_000L,
    )

    private fun client(handler: (Request) -> Response): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { handler(it.request()) }.build()

    private fun response(request: Request, body: String, code: Int = 200, etag: String? = null): Response =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("Test response")
            .body(body.toResponseBody()).apply { etag?.let { header("ETag", it) } }.build()

    private fun catalog(model: String) = """{"models":[{"slug":"$model","display_name":"$model"}]}"""
}
