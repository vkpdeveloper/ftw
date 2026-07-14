package com.vkpdeveloper.ftw.chatgpt.network

import okhttp3.Request
import org.json.JSONObject
import java.io.IOException

data class CodexUsage(
    val planType: String,
    val allowed: Boolean,
    val limitReached: Boolean,
    val primaryWindow: UsageWindow?,
    val secondaryWindow: UsageWindow?,
    val additionalLimits: List<AdditionalUsageLimit>,
)

data class UsageWindow(
    val usedPercent: Int,
    val windowSeconds: Long,
    val resetAfterSeconds: Long,
    val resetAtEpochSeconds: Long,
)

data class AdditionalUsageLimit(
    val name: String,
    val meteredFeature: String,
    val allowed: Boolean,
    val limitReached: Boolean,
    val primaryWindow: UsageWindow?,
    val secondaryWindow: UsageWindow?,
)

class CodexUsageRepository(private val authenticatedClient: CodexAuthenticatedClient) {
    suspend fun usage(): CodexUsage {
        val request = Request.Builder()
            .url("${CodexAuthenticatedClient.CHATGPT_BASE_URL}/wham/usage")
            .get()
        authenticatedClient.execute(request).use { response ->
            if (!response.isSuccessful) throw IOException("Usage request failed (${response.code})")
            return parse(JSONObject(response.requireBodyText()))
        }
    }

    internal fun parse(root: JSONObject): CodexUsage {
        val rateLimit = root.optJSONObject("rate_limit")
        val additional = root.optJSONArray("additional_rate_limits")
        return CodexUsage(
            planType = root.optString("plan_type", "unknown"),
            allowed = rateLimit?.optBoolean("allowed", true) ?: true,
            limitReached = rateLimit?.optBoolean("limit_reached", false) ?: false,
            primaryWindow = rateLimit?.optJSONObject("primary_window")?.toWindow(),
            secondaryWindow = rateLimit?.optJSONObject("secondary_window")?.toWindow(),
            additionalLimits = buildList {
                if (additional != null) for (index in 0 until additional.length()) {
                    val item = additional.optJSONObject(index) ?: continue
                    val limit = item.optJSONObject("rate_limit")
                    add(
                        AdditionalUsageLimit(
                            name = item.optString("limit_name"),
                            meteredFeature = item.optString("metered_feature"),
                            allowed = limit?.optBoolean("allowed", true) ?: true,
                            limitReached = limit?.optBoolean("limit_reached", false) ?: false,
                            primaryWindow = limit?.optJSONObject("primary_window")?.toWindow(),
                            secondaryWindow = limit?.optJSONObject("secondary_window")?.toWindow(),
                        ),
                    )
                }
            },
        )
    }
}

private fun JSONObject.toWindow() = UsageWindow(
    usedPercent = optInt("used_percent"),
    windowSeconds = optLong("limit_window_seconds"),
    resetAfterSeconds = optLong("reset_after_seconds"),
    resetAtEpochSeconds = optLong("reset_at"),
)
