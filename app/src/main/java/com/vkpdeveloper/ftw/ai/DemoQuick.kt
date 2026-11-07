package com.vkpdeveloper.ftw.ai

import com.vkpdeveloper.ftw.chatgpt.network.CodexResponseRequest
import com.vkpdeveloper.ftw.chatgpt.network.CodexStreamEvent
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.FlowCollector

/**
 * Debug demo answers for the selected-text sheet (DemoChatStream hands every
 * "ftw-quick" request here), so it can be driven on a device with no account.
 */
internal object DemoQuick {
    fun handles(request: CodexResponseRequest) = request.promptCacheKey?.startsWith("ftw-quick") == true

    suspend fun FlowCollector<CodexStreamEvent>.reply(request: CodexResponseRequest) {
        val rules = request.instructions
        val text = when {
            "warmer and kinder" in rules -> "So sorry, I can't make it today, something came up. Could we do tomorrow instead?"
            "Fix spelling" in rules -> "Can't make it today, something came up. Let's do tomorrow."
            "shorter" in rules -> "Can't today. Tomorrow?"
            "more formal" in rules -> "I'm afraid I can't make it today as something has come up. Could we meet tomorrow instead?"
            "Translate" in rules -> "आज नहीं आ पाऊँगा, कुछ काम आ गया। कल मिलते हैं?"
            "Explain what the selected text" in rules -> "You can't rent the flat, or any room in it, to someone else unless the owner agrees in writing first."
            else -> "Here is a short demo answer."
        }
        delay(400)
        text.split(" ").forEachIndexed { index, word ->
            delay(35)
            emit(CodexStreamEvent.TextDelta(if (index == 0) word else " $word"))
        }
        emit(CodexStreamEvent.Completed(null, null, null))
    }
}
