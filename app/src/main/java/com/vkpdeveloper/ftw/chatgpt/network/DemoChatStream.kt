package com.vkpdeveloper.ftw.chatgpt.network

import android.content.Context
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.actions.ActionsDemo
import com.vkpdeveloper.ftw.ai.DemoQuick
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import java.io.File

/**
 * Debug builds only: a scripted stand-in for the Responses API so the chat UI
 * (thinking, tool steps, streaming text) can be exercised without signing in.
 * Turned on by an empty `files/chat_demo` file:
 * `adb shell run-as com.vkpdeveloper.ftw.debug touch files/chat_demo`.
 * Tool calls are real; only the model is faked.
 */
object DemoChatStream {

    fun isOn(context: Context): Boolean =
        BuildConfig.DEBUG && File(context.filesDir, "chat_demo").exists()

    fun stream(request: CodexResponseRequest): Flow<CodexStreamEvent> = flow {
        if (request.promptCacheKey?.startsWith("ftw-life-") == true) {
            // Life features (briefs, the week's story) get their input back, so
            // the device shows the plain facts the model would have reworded.
            val input = request.input.filterIsInstance<CodexInputItem.Message>().lastOrNull()?.text.orEmpty()
            val answer = when (request.promptCacheKey) {
                // A habit line in the fixed syntax, as the model would write it.
                "ftw-life-habit" -> "drink water daily by 8pm"
                // A bank text read as strict JSON: the first rupee amount, as a debit.
                "ftw-life-txn" -> Regex("""(?:rs\.?|inr|₹)\s*([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
                    .find(input)?.groupValues?.get(1)?.replace(",", "")
                    ?.let { """{"direction":"debit","amount":$it,"merchant":"Demo Store","account_tail":"","bank":"Demo"}""" }
                    .orEmpty()
                else -> input.lines().filterNot { it.startsWith("#") }.joinToString("\n")
            }
            emit(CodexStreamEvent.TextDelta(answer))
            emit(CodexStreamEvent.Completed(null, null, null))
            return@flow
        }
        if (request.promptCacheKey?.startsWith("ftw-chat-title") == true) {
            emit(CodexStreamEvent.TextDelta("Budget check"))
            emit(CodexStreamEvent.Completed(null, null, null))
            return@flow
        }
        // Questions about the metro get the web answer with sources, in chat too.
        val asksFresh = request.input.filterIsInstance<CodexInputItem.Message>().lastOrNull()?.text?.contains("metro", true) == true
        if (DemoQuick.handles(request) || asksFresh) {
            with(DemoQuick) { reply(request) }
            return@flow
        }
        val last = request.input.lastOrNull()
        val userText = request.input.filterIsInstance<CodexInputItem.Message>().lastOrNull { it.role == "user" }?.text.orEmpty()
        val deepMode = "deep mode" in userText.lowercase()
        val action = if (last is CodexInputItem.Message) ActionsDemo.callFor(userText) else null
        when {
            last is CodexInputItem.ToolResult && last.callId.startsWith(ActionsDemo.CALL_PREFIX) ->
                write(ActionsDemo.reply(last.output))
            action != null -> emit(CodexStreamEvent.ToolCall(ActionsDemo.CALL_PREFIX + action.first, action.first, action.second.toString()))
            last is CodexInputItem.ToolResult && deepMode ->
                write(
                    if ("\"active\":true" in last.output) "Deep mode is on. Hold the timer on home when you're done."
                    else "Okay, deep mode stays off.",
                )
            last is CodexInputItem.ToolResult -> {
                think("Comparing against your budget", "Spend is close to the monthly limit, savings goals are behind.")
                write(
                    "You've spent **₹1,30,488** this month, about **₹9,500** under your ₹1.4L target. " +
                        "That leaves little room for goals: ₹20,000 invested against a ₹38,000 target.\n\n" +
                        "November is at ₹2,154 so far, from two shopping payments.",
                )
            }
            deepMode && "till" in userText.lowercase() -> emit(
                CodexStreamEvent.ToolCall(
                    "demo-deep",
                    "set_deep_mode",
                    """{"active":true,"description":"my thesis","minutes":135,"allowed_apps":["com.android.chrome","com.google.android.apps.docs"]}""",
                ),
            )
            deepMode -> emit(CodexStreamEvent.ToolCall("demo-deep", "set_deep_mode", """{"active":true,"description":null}"""))
            listOf("budget", "spend", "money").any { it in userText.lowercase() } -> {
                think("Checking the budget", "Looking at this month's limits and what's been spent so far.")
                emit(CodexStreamEvent.ReasoningDelta("\n\n"))
                think("Pulling recent spending", "Reading the spend summary to compare month to date.")
                emit(CodexStreamEvent.ToolCall("demo-1", "get_budget_overview", "{}"))
                emit(CodexStreamEvent.ToolCall("demo-2", "get_spend_summary", "{}"))
            }
            else -> {
                delay(900)
                write("hey, what's up?")
            }
        }
        emit(CodexStreamEvent.Completed(null, null, null))
    }

    private suspend fun FlowCollector<CodexStreamEvent>.think(title: String, body: String) {
        delay(500)
        emit(CodexStreamEvent.ReasoningDelta("**$title**\n\n"))
        body.split(" ").forEach { word ->
            delay(70)
            emit(CodexStreamEvent.ReasoningDelta("$word "))
        }
        delay(600)
    }

    private suspend fun FlowCollector<CodexStreamEvent>.write(text: String) {
        text.split(" ").forEachIndexed { index, word ->
            delay(45)
            emit(CodexStreamEvent.TextDelta(if (index == 0) word else " $word"))
        }
    }
}
