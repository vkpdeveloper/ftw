package com.vkpdeveloper.ftw.chatgpt.network

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.vkpdeveloper.ftw.chatgpt.auth.CodexAuthException
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

data class CodexModel(
    val id: String,
    val displayName: String,
    val description: String?,
    val defaultReasoningEffort: String?,
    val supportedReasoningEfforts: List<String>,
    val contextWindow: Long?,
    /** False only when the model list says it takes text alone (C19). */
    val acceptsImages: Boolean = true,
)

class CodexModelsRepository(
    context: Context,
    private val authenticatedClient: CodexAuthenticatedClient,
    private val clientVersion: String,
) {
    private val cache = AtomicFile(File(context.noBackupFilesDir, "chatgpt_models_cache.json"))

    suspend fun models(forceRefresh: Boolean = false): List<CodexModel> = try {
        refresh(forceRefresh)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        cachedModels()
    }

    suspend fun cachedModels(): List<CodexModel> = withContext(Dispatchers.IO) {
        cacheMutex.withLock {
            compatibleCache(authenticatedClient.accountId())?.models ?: FALLBACK_MODELS
        }
    }

    suspend fun refresh(forceRefresh: Boolean = false): List<CodexModel> = withContext(Dispatchers.IO) {
        cacheMutex.withLock {
            val accountId = authenticatedClient.accountId() ?: throw CodexAuthException("Not signed in")
            val cached = compatibleCache(accountId)
            if (!forceRefresh && cached != null && !cached.isStale()) return@withLock cached.models

            val builder = Request.Builder()
                .url("${CodexAuthenticatedClient.CODEX_BASE_URL}/models?client_version=$clientVersion")
                .get()
            cached?.etag?.let { builder.header("If-None-Match", it) }
            authenticatedClient.execute(builder).use { response ->
                val updated = if (response.code == 304 && cached != null) {
                    cached.copy(fetchedAtEpochMs = System.currentTimeMillis())
                } else {
                    if (!response.isSuccessful) throw IOException("Model list request failed (${response.code})")
                    val models = parseCodexModels(JSONObject(response.requireBodyText()))
                    if (models.isEmpty()) throw IOException("Model list was empty")
                    ModelCache(
                        models = models,
                        etag = response.header("ETag"),
                        fetchedAtEpochMs = System.currentTimeMillis(),
                        clientVersion = clientVersion,
                        accountId = accountId,
                    )
                }
                if (authenticatedClient.accountId() != accountId) {
                    throw CodexAuthException("ChatGPT account changed while refreshing models")
                }
                writeCache(updated)
                updated.models
            }
        }
    }

    private fun compatibleCache(accountId: String?): ModelCache? = readCache()?.takeIf {
        accountId != null && it.accountId == accountId && it.clientVersion == clientVersion && it.models.isNotEmpty()
    }

    private fun readCache(): ModelCache? = runCatching {
        if (!cache.baseFile.exists()) return null
        val json = cache.openRead().use { JSONObject(String(it.readBytes(), Charsets.UTF_8)) }
        ModelCache(
            models = parseCodexModels(JSONObject().put("models", json.getJSONArray("models"))),
            etag = json.optString("etag").takeIf(String::isNotBlank),
            fetchedAtEpochMs = json.getLong("fetched_at"),
            clientVersion = json.optString("client_version"),
            accountId = json.optString("account_id"),
        )
    }.getOrNull()

    private fun writeCache(value: ModelCache) {
        val models = JSONArray()
        value.models.forEach { model ->
            models.put(
                JSONObject()
                    .put("slug", model.id)
                    .put("display_name", model.displayName)
                    .put("description", model.description)
                    .put("default_reasoning_level", model.defaultReasoningEffort)
                    .put("supported_reasoning_levels", JSONArray(model.supportedReasoningEfforts))
                    .put("context_window", model.contextWindow)
                    .put("input_modalities", if (model.acceptsImages) null else JSONArray(listOf("text"))),
            )
        }
        val bytes = JSONObject()
            .put("etag", value.etag)
            .put("fetched_at", value.fetchedAtEpochMs)
            .put("client_version", value.clientVersion)
            .put("account_id", value.accountId)
            .put("models", models)
            .toString()
            .toByteArray(Charsets.UTF_8)
        val output = cache.startWrite()
        try {
            output.write(bytes)
            cache.finishWrite(output)
        } catch (error: Throwable) {
            cache.failWrite(output)
            throw error
        }
    }

    private data class ModelCache(
        val models: List<CodexModel>,
        val etag: String?,
        val fetchedAtEpochMs: Long,
        val clientVersion: String,
        val accountId: String,
    ) {
        fun isStale(now: Long = System.currentTimeMillis()): Boolean =
            fetchedAtEpochMs > now || now - fetchedAtEpochMs >= CACHE_TTL_MS
    }

    companion object {
        const val CLIENT_VERSION = "0.159.0"
        const val DEFAULT_MODEL = "gpt-5.6-terra"
        internal const val CACHE_TTL_MS = 24 * 60 * 60_000L
        private val cacheMutex = Mutex()
        val FALLBACK_MODELS = listOf(
            fallbackModel(DEFAULT_MODEL, "GPT-5.6 Terra", listOf("low", "medium")),
            fallbackModel("gpt-6.1-sol", "GPT-6.1 Sol"),
            fallbackModel("gpt-6-sol", "GPT-6 Sol"),
            fallbackModel("gpt-6-astra", "GPT-6 Astra"),
            fallbackModel("gpt-6-luna", "GPT-6 Luna"),
        )

        private fun fallbackModel(
            id: String,
            name: String,
            efforts: List<String> = listOf("low", "medium", "high", "xhigh"),
        ) = CodexModel(id, name, null, "medium", efforts, null)
    }
}
