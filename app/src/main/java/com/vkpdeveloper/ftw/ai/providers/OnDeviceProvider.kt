package com.vkpdeveloper.ftw.ai.providers

import android.os.Build
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import com.vkpdeveloper.ftw.ai.AiProviderId
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponseException
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponseRequest
import com.vkpdeveloper.ftw.chatgpt.network.CodexStreamEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

/** Where Gemini Nano stands on this phone. */
enum class OnDeviceState { NOT_SUPPORTED, DOWNLOADABLE, DOWNLOADING, READY }

/**
 * On this phone (N10): Gemini Nano through ML Kit GenAI, on phones whose
 * AICore offers it (API 26+, locked bootloader). Everything else reads
 * [OnDeviceState.NOT_SUPPORTED] and the router never picks it.
 *
 * Nano has no FTW tools and a ~4k token window, so it suits short jobs:
 * quick answers, rewrites, sorting notifications. It only runs while FTW is
 * in the foreground, which is why batch work (N39) waits for a home resume.
 * Nothing leaves the phone.
 */
class OnDeviceProvider : AiProvider {
    override val id = AiProviderId.ON_DEVICE
    override val defaultModel = "gemini-nano"

    override suspend fun isReady(): Boolean = state() == OnDeviceState.READY

    override fun stream(request: CodexResponseRequest): Flow<CodexStreamEvent> = flow {
        val model = model() ?: throw CodexResponseException("AI on this phone isn't available.", retryable = false)
        val full = StringBuilder()
        model.generateContentStream(generateContentRequest(TextPart(withInstructions(request.instructions, transcriptText(request)))) {}).collect { chunk ->
            val text = chunk.candidates.firstOrNull()?.text.orEmpty()
            if (text.isNotEmpty()) {
                full.append(text)
                emit(CodexStreamEvent.TextDelta(text))
            }
        }
        if (full.isNotEmpty()) emit(CodexStreamEvent.OutputItem(messageItem(full.toString())))
        emit(CodexStreamEvent.Completed(responseId = null, inputTokens = null, outputTokens = null))
    }

    /** One short answer, for jobs that want plain text (sorting notifications). */
    suspend fun answer(instructions: String, prompt: String): String? {
        val model = model() ?: return null
        val response = model.generateContent(generateContentRequest(TextPart(withInstructions(instructions, prompt))) {})
        return response.candidates.firstOrNull()?.text?.trim()
    }

    suspend fun state(): OnDeviceState {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return OnDeviceState.NOT_SUPPORTED
        return runCatching {
            when (Generation.getClient().checkStatus()) {
                FeatureStatus.AVAILABLE -> OnDeviceState.READY
                FeatureStatus.DOWNLOADABLE -> OnDeviceState.DOWNLOADABLE
                FeatureStatus.DOWNLOADING -> OnDeviceState.DOWNLOADING
                else -> OnDeviceState.NOT_SUPPORTED
            }
        }.getOrDefault(OnDeviceState.NOT_SUPPORTED)
    }

    /** Download progress as a fraction when known, then 1f; throws when it fails. */
    fun download(): Flow<Float?> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return emptyFlow()
        return Generation.getClient().download().map { status ->
            when (status) {
                is DownloadStatus.DownloadFailed -> throw status.e
                DownloadStatus.DownloadCompleted -> 1f
                else -> null
            }
        }
    }

    private suspend fun model(): GenerativeModel? =
        if (isReady()) Generation.getClient() else null

    private companion object {
        // 1.0.0-beta2: later releases need Kotlin 2.3+, and this one has no
        // system instruction part, so instructions lead the prompt.
        fun withInstructions(instructions: String, prompt: String) = "$instructions\n\n$prompt"

        /** Nano reads about 4k tokens; keep the newest part of the conversation. */
        const val MAX_PROMPT_CHARS = 9_000

        fun transcriptText(request: CodexResponseRequest): String {
            val lines = turns(request.input).mapNotNull { turn ->
                when (turn) {
                    is Turn.User -> "User: ${turn.text}"
                    is Turn.Assistant -> "Assistant: ${turn.text}"
                    else -> null
                }
            }
            // A single question goes as is; a conversation ends on the assistant's turn to speak.
            val text = if (lines.size == 1) lines.single().removePrefix("User: ") else lines.joinToString("\n\n") + "\n\nAssistant:"
            return text.takeLast(MAX_PROMPT_CHARS)
        }
    }
}
