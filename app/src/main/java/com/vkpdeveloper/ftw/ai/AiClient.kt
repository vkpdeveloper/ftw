package com.vkpdeveloper.ftw.ai

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.vkpdeveloper.ftw.ai.providers.AiProviders
import com.vkpdeveloper.ftw.ai.providers.OnDeviceProvider
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponseRequest
import com.vkpdeveloper.ftw.chatgpt.network.CodexStreamEvent
import com.vkpdeveloper.ftw.chatgpt.network.DemoChatStream
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.json.JSONObject

/**
 * The one way FTW sends a request to a model. Every surface (chat,
 * assistant, search, tasks, background jobs) builds a [CodexResponseRequest]
 * and streams it through here, which:
 *
 * 1. picks the provider and model for the surface's [AiTier] ([AiRouter]),
 * 2. refuses when AI is off, phone-only with a cloud route, or over the daily
 *    limit ([AiGate.block], throws [AiBlockedException]),
 * 3. drops tools for data scopes that are off ([AiTools.filter]),
 * 4. swaps numbers and codes for placeholders and restores them in the
 *    answer ([AiRedactor]),
 * 5. records usage and what was sent ([AiLog]).
 *
 * [sent] lists context the caller added beyond the transcript, in plain
 * words ("Screen text from Chrome, 1,240 letters"), for Activity.
 */
class AiClient(
    context: Context,
    private val surface: AiSurface,
    private val tier: AiTier = surface.tier,
) {
    private val appContext = context.applicationContext

    fun stream(request: CodexResponseRequest, sent: List<String> = emptyList()): Flow<CodexStreamEvent> = flow {
        if (DemoChatStream.isOn(appContext)) {
            AiGate.block(appContext, surface, cloud = false)?.let { throw AiBlockedException(it) }
            DemoChatStream.stream(request).collect { event ->
                if (event is CodexStreamEvent.Completed) {
                    AiLog.record(appContext, surface, AiProviderId.CHATGPT, "demo", describe(request, sent))
                }
                emit(event)
            }
            return@flow
        }
        val picked = AiRouter.route(appContext, tier) ?: throw AiBlockedException(
            if (AiGate.mode(appContext) == AiMode.OFF) AiBlock.OFF else AiBlock.NO_MODEL,
        )
        // Offline, a cloud route falls back to the model on this phone when there is one (N10).
        val route = if (picked.provider.cloud && !online() && OnDeviceProvider().isReady()) AiRoute(AiProviderId.ON_DEVICE) else picked
        AiGate.block(appContext, surface, route.provider.cloud)?.let { throw AiBlockedException(it) }
        val provider = AiProviders.get(appContext, route.provider)
        val settings = AiSettings(appContext)
        val redactor = if (settings.hideNumbers && route.provider.cloud) AiRedactor() else null
        val outgoing = request.copy(
            instructions = com.vkpdeveloper.ftw.ai.voice.VoiceLanguages.withReply(appContext, request.instructions),
            model = route.model.ifBlank { if (route.provider == AiProviderId.CHATGPT) request.model else provider.defaultModel },
            toolDefinitions = AiTools.filter(request.toolDefinitions, settings.scopes),
        ).let { redactor?.redact(it) ?: it }
        val restorer = redactor?.restorer()
        provider.stream(outgoing).collect { event ->
            when (event) {
                is CodexStreamEvent.TextDelta -> restorer?.let { emitAll(it.push(event.text)) } ?: emit(event)
                is CodexStreamEvent.ToolCall -> emit(redactor?.let { event.copy(arguments = it.restore(event.arguments)) } ?: event)
                is CodexStreamEvent.Completed -> {
                    restorer?.let { emitAll(it.flush()) }
                    AiLog.record(
                        appContext,
                        surface,
                        route.provider,
                        outgoing.model,
                        describe(request, sent),
                        inputTokens = event.inputTokens ?: 0,
                        outputTokens = event.outputTokens ?: 0,
                        hidden = redactor?.count ?: 0,
                    )
                    emit(event)
                }
                else -> emit(event)
            }
        }
    }

    private fun online(): Boolean {
        val connectivity = appContext.getSystemService(ConnectivityManager::class.java) ?: return true
        val capabilities = connectivity.getNetworkCapabilities(connectivity.activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<CodexStreamEvent>.emitAll(texts: List<String>) {
        texts.filter { it.isNotEmpty() }.forEach { emit(CodexStreamEvent.TextDelta(it)) }
    }

    companion object {
        /**
         * "Your question, 4 earlier messages, Money: 2 lookups": what a request
         * carries, in words, without any of the content.
         */
        fun describe(request: CodexResponseRequest, extra: List<String> = emptyList()): String {
            val messages = request.input.filterIsInstance<CodexInputItem.Message>()
            val userTurns = messages.count { it.role == "user" }
            val callNames = request.input.filterIsInstance<CodexInputItem.Raw>().mapNotNull { raw ->
                runCatching { JSONObject(raw.json) }.getOrNull()
                    ?.takeIf { it.optString("type") == "function_call" }
                    ?.let { it.optString("call_id") to it.optString("name") }
            }.toMap()
            val lookups = request.input.filterIsInstance<CodexInputItem.ToolResult>()
                .map { result ->
                    val name = callNames[result.callId]
                    name?.let(AiTools::scopes)?.firstOrNull()?.label
                        ?: if (name == "get_settings" || name == "propose_config_change") "Settings" else "Phone"
                }
                .groupingBy { it }.eachCount()
            return buildList {
                if (userTurns > 0) add("Your question")
                if (messages.size > 1) add("${messages.size - 1} earlier ${if (messages.size == 2) "message" else "messages"}")
                lookups.forEach { (label, count) -> add("$label: $count ${if (count == 1) "lookup" else "lookups"}") }
                addAll(extra)
            }.joinToString(", ").ifBlank { "Instructions only" }
        }
    }
}
