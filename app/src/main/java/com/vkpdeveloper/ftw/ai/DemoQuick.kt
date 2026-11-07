package com.vkpdeveloper.ftw.ai

import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponseRequest
import com.vkpdeveloper.ftw.chatgpt.network.CodexStreamEvent
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.FlowCollector

/**
 * Debug demo answers for selected text and Capture (DemoChatStream hands every
 * "ftw-quick" request here), so it can be driven on a device with no account.
 */
internal object DemoQuick {
    fun handles(request: CodexResponseRequest) = request.promptCacheKey?.startsWith("ftw-quick") == true

    suspend fun FlowCollector<CodexStreamEvent>.reply(request: CodexResponseRequest) {
        val rules = request.instructions
        val user = request.input.filterIsInstance<CodexInputItem.Message>().lastOrNull { it.role == "user" }?.text.orEmpty()
        val text = when {
            "You file one short sentence" in rules && "flat" in user.lowercase() ->
                """{"kind":"remember","text":"Ana's flat is 4B","key":"ana_flat","question":"Which flat is Ana's?","answer":"Ana's flat is 4B"}"""
            "You file one short sentence" in rules -> """{"kind":"task","text":"${user.replace("\"", "")}"}"""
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
