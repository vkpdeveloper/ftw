package com.vkpdeveloper.ftw.chatgpt.network

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
)

class CodexModelsRepository(
    context: Context,
    private val authenticatedClient: CodexAuthenticatedClient,
    private val clientVersion: String,
) {
    private val cache = AtomicFile(File(context.noBackupFilesDir, "chatgpt_models_cache.json"))

    suspend fun models(forceRefresh: Boolean = false): List<CodexModel> = withContext(Dispatchers.IO) {
        val cached = readCache()
        val compatibleCache = cached?.takeIf { it.clientVersion == clientVersion }
        if (!forceRefresh && compatibleCache != null && !compatibleCache.isStale()) {
            return@withContext compatibleCache.models
        }

        val builder = Request.Builder()
            .url("${CodexAuthenticatedClient.CODEX_BASE_URL}/models?client_version=$clientVersion")
            .get()
        compatibleCache?.etag?.let { builder.header("If-None-Match", it) }
        runCatching {
            authenticatedClient.execute(builder).use { response ->
                if (response.code == 304 && compatibleCache != null) {
                    writeCache(compatibleCache.copy(fetchedAtEpochMs = System.currentTimeMillis()))
                    return@withContext compatibleCache.models
                }
                if (!response.isSuccessful) throw IOException("Model list request failed (${response.code})")
                val models = parseModels(JSONObject(response.requireBodyText()))
                if (models.isEmpty()) throw IOException("Model list was empty")
                writeCache(
                    ModelCache(
                        models = models,
                        etag = response.header("ETag"),
                        fetchedAtEpochMs = System.currentTimeMillis(),
                        clientVersion = clientVersion,
                    ),
                )
                return@withContext models
            }
        }
        compatibleCache?.models ?: FALLBACK_MODELS
    }

    private fun parseModels(root: JSONObject): List<CodexModel> {
        val array = root.optJSONArray("models") ?: return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val json = array.optJSONObject(index) ?: continue
                val id = json.optString("slug").takeIf(String::isNotBlank) ?: continue
                if (!json.optBoolean("supported_in_api", true)) continue
                val visibility = json.optString("visibility")
                if (visibility.isNotBlank() && visibility != "list") continue
                val efforts = json.optJSONArray("supported_reasoning_levels").toStringList { item ->
                    when (item) {
                        is JSONObject -> item.optString("effort").takeIf(String::isNotBlank)
                        is String -> item
                        else -> null
                    }
                }
                add(
                    CodexModel(
                        id = id,
                        displayName = json.optString("display_name", id),
                        description = json.optString("description").takeIf(String::isNotBlank),
                        defaultReasoningEffort = json.optString("default_reasoning_level")
                            .takeIf(String::isNotBlank),
                        supportedReasoningEfforts = efforts,
                        contextWindow = json.optLong("context_window", 0L).takeIf { it > 0 },
                    ),
                )
            }
        }.sortedBy { model ->
            val json = (0 until array.length())
                .mapNotNull(array::optJSONObject)
                .firstOrNull { it.optString("slug") == model.id }
            json?.optInt("priority", Int.MAX_VALUE) ?: Int.MAX_VALUE
        }
    }

    private fun readCache(): ModelCache? = runCatching {
        if (!cache.baseFile.exists()) return null
        val json = cache.openRead().use { JSONObject(String(it.readBytes(), Charsets.UTF_8)) }
        ModelCache(
            models = parseModels(JSONObject().put("models", json.getJSONArray("models"))),
            etag = json.optString("etag").takeIf(String::isNotBlank),
            fetchedAtEpochMs = json.getLong("fetched_at"),
            clientVersion = json.optString("client_version"),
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
                    .put("context_window", model.contextWindow),
            )
        }
        val bytes = JSONObject()
            .put("etag", value.etag)
            .put("fetched_at", value.fetchedAtEpochMs)
            .put("client_version", value.clientVersion)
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
    ) {
        fun isStale(now: Long = System.currentTimeMillis()): Boolean = now - fetchedAtEpochMs > CACHE_TTL_MS
    }

    companion object {
        const val DEFAULT_MODEL = "gpt-5.6-terra"
        private const val CACHE_TTL_MS = 24 * 60 * 60_000L
        val FALLBACK_MODELS = listOf(
            CodexModel(
                id = DEFAULT_MODEL,
                displayName = "GPT-5.6 Terra",
                description = null,
                defaultReasoningEffort = "medium",
                supportedReasoningEfforts = listOf("low", "medium"),
                contextWindow = null,
            ),
        )
    }
}

private inline fun JSONArray?.toStringList(transform: (Any?) -> String?): List<String> {
    if (this == null) return emptyList()
    return buildList {
        for (index in 0 until length()) transform(opt(index))?.let(::add)
    }
}
