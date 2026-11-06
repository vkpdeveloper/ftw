package com.vkpdeveloper.ftw.briefs

import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.ai.AiScope
import android.content.Context
import com.vkpdeveloper.ftw.ai.AiClient
import com.vkpdeveloper.ftw.ai.AiSurface
import com.vkpdeveloper.ftw.ai.AiTier
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponseRequest
import com.vkpdeveloper.ftw.chatgpt.network.CodexStreamEvent
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout
import java.io.IOException

/**
 * One short model answer for the life features (brief wording, the week's
 * story, a habit from a wish). Goes through [AiClient], so AI off, phone
 * only and the daily limit all apply. Null on any failure: every caller has
 * a plain fallback.
 */
object LifeAi {
    /** Cache keys start with this; the debug demo stream echoes the input for them. */
    const val CACHE_PREFIX = "ftw-life-"

    suspend fun text(
        context: Context,
        key: String,
        instructions: String,
        input: String,
        surface: AiSurface = AiSurface.HOME,
        tier: AiTier = surface.tier,
        timeoutMs: Long = 20_000L,
    ): String? = try {
        withTimeout(timeoutMs) {
            val buffer = StringBuilder()
            AiClient(context, surface, tier).stream(
                CodexResponseRequest(
                    model = Prefs(context).chatGptModel,
                    instructions = instructions,
                    input = listOf(CodexInputItem.Message("user", input)),
                    reasoningEffort = if (tier == AiTier.THINKING) "medium" else "low",
                    promptCacheKey = CACHE_PREFIX + key,
                ),
            ).collect { event ->
                when (event) {
                    is CodexStreamEvent.TextDelta -> buffer.append(event.text)
                    is CodexStreamEvent.Failed -> throw IOException(event.message)
                    else -> Unit
                }
            }
            buffer.toString().trim().ifBlank { null }
        }
    } catch (error: CancellationException) {
        // A timeout is a fallback, not a cancel of the caller.
        if (error is kotlinx.coroutines.TimeoutCancellationException) null else throw error
    } catch (_: Throwable) {
        null
    }

    /** Whether What AI can use allows every one of [scopes]; facts from a scope that's off never reach the model. */
    fun allows(context: Context, vararg scopes: AiScope): Boolean = scopes.all { AiGate.allows(context, it) }

    /** The model's lines, cleaned: no bullets or numbering, no blank lines, at most [max]. */
    fun lines(text: String?, max: Int): List<String> =
        text.orEmpty().lines()
            .map { it.trim().removePrefix("-").removePrefix("•").removePrefix("*").trim() }
            .map { it.replace(Regex("^\\d+[.)]\\s*"), "") }
            .filter { it.isNotBlank() }
            .map { it.replace(Regex("\\s*—\\s*"), ", ") }
            .take(max)
}
