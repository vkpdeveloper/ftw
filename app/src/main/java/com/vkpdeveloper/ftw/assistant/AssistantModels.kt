package com.vkpdeveloper.ftw.assistant

import com.vkpdeveloper.ftw.chatgpt.network.CodexModel
import com.vkpdeveloper.ftw.chatgpt.network.CodexModelsRepository

/** The assistant answers in one sentence, so it gets a quick model, not the chat's. */
internal object AssistantModels {
    private val quickEfforts = listOf("none", "minimal", "low")

    /**
     * FTW's default model when the account has it (it is the light one), else the
     * first listed, at the lowest effort it supports.
     */
    fun fast(available: List<CodexModel>): Pair<String, String> {
        val model =
            available.firstOrNull { it.id == CodexModelsRepository.DEFAULT_MODEL }
                ?: available.firstOrNull()
                ?: return CodexModelsRepository.DEFAULT_MODEL to "low"
        val effort =
            quickEfforts.firstOrNull { it in model.supportedReasoningEfforts }
                ?: model.defaultReasoningEffort
                ?: "low"
        return model.id to effort
    }
}
