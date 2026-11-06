package com.vkpdeveloper.ftw.chatgpt.network

import android.content.Context
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.actions.ActionsDemo
import com.vkpdeveloper.ftw.ai.AiDemo
import com.vkpdeveloper.ftw.ai.DemoQuick
import com.vkpdeveloper.ftw.chatgpt.auth.CodexAuthException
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
        ActionsDemo.quick(request)?.let { answer ->
            emit(CodexStreamEvent.TextDelta(answer))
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
        if (request.promptCacheKey?.startsWith("assistant-") == true) {
            assistant(last, userText.substringBefore("\n\nNow:").lowercase())
            emit(CodexStreamEvent.Completed(null, null, null))
            return@flow
        }
        val lower = userText.lowercase()
        val deepMode = "deep mode" in lower
        val timer = "timer" in lower
        val screenTime = "screen time" in lower || "instagram" in lower
        val sister = "sister" in lower
        val files = "did i write" in lower || "my files" in lower
        val logWater = "log" in lower && "water" in lower
        val actions = if (last is CodexInputItem.Message) ActionsDemo.callsFor(userText) else emptyList()
        val aiCall = if (last is CodexInputItem.Message) AiDemo.callFor(userText) else null
        when {
            last is CodexInputItem.Message && "sign me out" in lower -> throw CodexAuthException("Signed out")
            last is CodexInputItem.Message && "limit" in lower ->
                throw CodexUsageLimitException("The usage limit has been reached", System.currentTimeMillis() + 2 * 60 * 60_000L)
            last is CodexInputItem.ToolResult && last.callId == "demo-files" -> {
                val results = runCatching { org.json.JSONObject(last.output).getJSONObject("data").getJSONArray("results") }.getOrNull()
                write(
                    if (results == null || results.length() == 0) "I couldn't find that in your notes."
                    else (0 until results.length()).joinToString("\n") { i ->
                        results.getJSONObject(i).let { "- ${it.optString("text")} (${it.optString("source")})" }
                    },
                )
            }
            last is CodexInputItem.Message && files -> emit(
                CodexStreamEvent.ToolCall(
                    "demo-files",
                    "search_my_files",
                    org.json.JSONObject().put("query", lower.substringAfter("about ").trim('?', ' ')).put("limit", org.json.JSONObject.NULL).toString(),
                ),
            )
            last is CodexInputItem.ToolResult && last.callId.startsWith(AiDemo.CALL_PREFIX) -> write(AiDemo.reply(last.output))
            aiCall != null -> emit(CodexStreamEvent.ToolCall(AiDemo.CALL_PREFIX + aiCall.first, aiCall.first, aiCall.second.toString()))
            last is CodexInputItem.ToolResult && last.callId.startsWith(ActionsDemo.CALL_PREFIX) ->
                write(ActionsDemo.reply(last.output))
            actions.isNotEmpty() -> actions.forEachIndexed { i, (name, args) ->
                emit(CodexStreamEvent.ToolCall(ActionsDemo.CALL_PREFIX + name + "-" + i, name, args.toString()))
            }
            last is CodexInputItem.ToolResult && timer ->
                write(if ("\"ok\":true" in last.output) "Sent a 25 minute timer to Clock." else "Okay, no timer.")
            last is CodexInputItem.ToolResult && logWater ->
                write(if ("\"ok\":true" in last.output) "Logged 2 glasses of water." else "Okay, not logged.")
            logWater -> emit(CodexStreamEvent.ToolCall("demo-log", "append_log", """{"kind":"water","value":2,"note":null,"exercise":null}"""))
            last is CodexInputItem.ToolResult && sister -> write("Pune is lovely in winter. Try the misal at Bedekar.")
            last is CodexInputItem.ToolResult && screenTime ->
                write(
                    if ("usage_access_missing" in last.output) "I need usage access to read screen time."
                    else "About **1 h 12 min** on Instagram today, 50 min of it after 10 PM.",
                )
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
            sister -> emit(
                CodexStreamEvent.ToolCall(
                    "demo-memory",
                    "suggest_memory",
                    """{"key":"sister_city","question":"Where does my sister live?","answer":"sister Priya lives in Pune"}""",
                ),
            )
            timer -> emit(CodexStreamEvent.ToolCall("demo-timer", "start_timer", """{"seconds":1500,"label":"Tea"}"""))
            screenTime -> {
                val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
                think("Reading screen time", "Checking today's app use.")
                emit(CodexStreamEvent.ToolCall("demo-screen", "get_screen_time", """{"start_date":"$today","end_date":"$today","limit":5}"""))
            }
            "slow" in lower -> {
                think("Taking my time", "A long answer, so Stop can be tried halfway.")
                repeat(40) { write("This answer keeps going so you can stop it. ") }
            }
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

    /** The assistant over apps takes one tool per round and answers in a sentence or two. */
    private suspend fun FlowCollector<CodexStreamEvent>.assistant(last: CodexInputItem?, ask: String) {
        val spending = listOf("budget", "spend", "money").any { it in ask }
        val several = if (last is CodexInputItem.Message) ActionsDemo.callsFor(ask) else emptyList()
        when {
            // "reply to priya saying on my way" (N59): the draft is shown, nothing sent yet.
            last is CodexInputItem.ToolResult && last.callId == "demo-reply" ->
                write(org.json.JSONObject(last.output).optJSONObject("data")?.optString("message").orEmpty().ifBlank { "I couldn't find that chat." })
            last !is CodexInputItem.ToolResult && ask.startsWith("reply to ") -> {
                val (to, text) = ask.removePrefix("reply to ").split(" saying ", limit = 2).let { it[0] to it.getOrElse(1) { "OK" } }
                delay(400)
                emit(CodexStreamEvent.ToolCall("demo-reply", "reply_to_message", org.json.JSONObject().put("to", to).put("text", text).toString()))
            }
            several.isNotEmpty() -> several.forEachIndexed { i, (name, args) ->
                emit(CodexStreamEvent.ToolCall(ActionsDemo.CALL_PREFIX + name + "-" + i, name, args.toString()))
            }
            last is CodexInputItem.ToolResult && last.callId.startsWith(ActionsDemo.CALL_PREFIX) -> write(ActionsDemo.reply(last.output))
            last is CodexInputItem.ToolResult ->
                write("You've spent ₹1,30,488 this month, about ₹9,500 under your target. November is at ₹2,154 so far.")
            spending -> {
                delay(400)
                emit(CodexStreamEvent.ToolCall("demo-assistant", "get_spend_summary", "{}"))
            }
            else -> {
                delay(400)
                write(
                    "Paris is the capital of France. It sits on the Seine, and about two million people live in " +
                        "the city itself, with more than eleven million in the wider region around it. " +
                        "Its museums, cafes and old streets draw tens of millions of visitors every year.",
                )
            }
        }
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
