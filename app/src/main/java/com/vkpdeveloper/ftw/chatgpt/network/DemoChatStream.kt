package com.vkpdeveloper.ftw.chatgpt.network

import android.content.Context
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.assistant.AssistantCommandRouter
import com.vkpdeveloper.ftw.chatgpt.attachments.ChatAttachments
import com.vkpdeveloper.ftw.chatgpt.auth.CodexAuthException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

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
        if (com.vkpdeveloper.ftw.ai.DemoQuick.handles(request)) {
            with(com.vkpdeveloper.ftw.ai.DemoQuick) { reply(request) }
            return@flow
        }
        if (request.promptCacheKey?.startsWith("ftw-chat-title") == true) {
            emit(CodexStreamEvent.TextDelta("Budget check"))
            emit(CodexStreamEvent.Completed(null, null, null))
            return@flow
        }
        val last = request.input.lastOrNull()
        attachmentReply(last)?.let { reply ->
            delay(600)
            write(reply)
            emit(CodexStreamEvent.Completed(null, null, null))
            return@flow
        }
        val userText = request.input.filterIsInstance<CodexInputItem.Message>().lastOrNull { it.role == "user" }?.text.orEmpty()
        if (request.promptCacheKey?.startsWith("assistant-") == true) {
            assistant(request, last, userText.substringBefore("\n\nNow:").lowercase(), userText)
            emit(CodexStreamEvent.Completed(null, null, null))
            return@flow
        }
        val lower = userText.lowercase()
        if (last is CodexInputItem.Message && "metro" in lower) {
            webAnswer()
            emit(CodexStreamEvent.Completed(null, null, null))
            return@flow
        }
        val deepMode = "deep mode" in lower
        val timer = "timer" in lower
        val screenTime = "screen time" in lower || "instagram" in lower
        val sister = "sister" in lower
        val action = DemoActions.call(userText, null)
        when {
            last is CodexInputItem.ToolResult && action != null -> write(DemoActions.answer(last.output))
            last is CodexInputItem.Message && action != null ->
                emit(CodexStreamEvent.ToolCall("demo-action-${System.nanoTime()}", action.first, action.second.toString()))
            last is CodexInputItem.Message && "sign me out" in lower -> throw CodexAuthException("Signed out")
            last is CodexInputItem.Message && "limit" in lower ->
                throw CodexUsageLimitException("The usage limit has been reached", System.currentTimeMillis() + 2 * 60 * 60_000L)
            last is CodexInputItem.ToolResult && timer ->
                write(if ("\"ok\":true" in last.output) "Starting a timer for 25 minutes." else "Okay, no timer.")
            last is CodexInputItem.ToolResult && sister -> write("Pune is lovely in winter. Try the misal at Bedekar.")
            last is CodexInputItem.ToolResult && screenTime ->
                write(
                    if ("usage_access_missing" in last.output) "I need usage access to read screen time."
                    else "About **1 h 12 min** on Instagram today, 50 min of it after 10 PM.",
                )
            last is CodexInputItem.ToolResult && deepMode ->
                write(
                    if ("\"active\":true" in last.output) "Deep mode is on. It ends on its own, or hold End on home to stop early."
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
            deepMode -> {
                val args = org.json.JSONObject()
                    .put("active", true)
                    .put("goal", userText.substringAfter(", ", "").trim().ifBlank { null } ?: org.json.JSONObject.NULL)
                    .put("minutes", Regex("(\\d+) min").find(lower)?.groupValues?.get(1)?.toInt() ?: org.json.JSONObject.NULL)
                    .put("description", org.json.JSONObject.NULL)
                emit(CodexStreamEvent.ToolCall("demo-deep", "set_deep_mode", args.toString()))
            }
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
    private suspend fun FlowCollector<CodexStreamEvent>.assistant(request: CodexResponseRequest, last: CodexInputItem?, ask: String, raw: String) {
        val spending = listOf("budget", "spend", "money").any { it in ask }
        val onScreen = raw.startsWith("<screen app=\"")
        val spoken = if (onScreen) raw.substringAfterLast("</screen>").substringBefore("\n\nNow:").trim() else ask
        val action = DemoActions.call(spoken, if (onScreen) raw.substringAfter(">\n").substringBefore("\n</screen>") else null)
        val asked = request.input.filterIsInstance<CodexInputItem.Message>().lastOrNull { it.role == "assistant" }?.text
        val alarmTime = HOUR.find(AssistantCommandRouter.numbers(ask))
        when {
            // A question of the model's own: "set an alarm", then a time as the answer.
            last is CodexInputItem.Message && asked == ALARM_QUESTION && alarmTime != null -> {
                delay(400)
                val (hour, minute, period) = alarmTime.destructured
                val time = JSONObject().put("hour", hour.toInt()).put("minute", minute.ifEmpty { "0" }.toInt())
                    .put("period", period.replace(".", "").ifEmpty { "nearest" }).put("label", JSONObject.NULL)
                emit(CodexStreamEvent.ToolCall("demo-alarm", "set_alarm", time.toString()))
            }
            last is CodexInputItem.Message && "set an alarm" in ask && alarmTime == null -> {
                delay(400)
                emit(CodexStreamEvent.ToolCall("demo-ask", "ask_user", JSONObject().put("question", ALARM_QUESTION).toString()))
            }
            last is CodexInputItem.Message && action != null -> {
                delay(400)
                emit(CodexStreamEvent.ToolCall("demo-action", action.first, action.second.toString()))
            }
            last is CodexInputItem.ToolResult && action != null -> write(DemoActions.answer(last.output))
            // Answers with the name in the persona block, so a test can see which bot the bar was given.
            last is CodexInputItem.Message && "your name" in ask -> {
                delay(300)
                val name = Regex("You are (.+?), the AI assistant").find(request.instructions)?.groupValues?.get(1)
                write(if (name != null) "I'm $name." else "I have no name in my instructions.")
            }
            last is CodexInputItem.Message && "titanoboa" in spoken.lowercase() -> {
                delay(400)
                write(
                    "**Titanoboa** was about *13 meters* (43 feet) long. " +
                        "([nature.com](https://www.nature.com/articles/nature07671?utm_source=openai))\n\n" +
                        "- About `1 m` wide\n- Over 1,100 kg, like a ~~bike~~ small car\n\n" +
                        "> Bigger than any snake alive.",
                )
            }
            // The bar opened over an app: answer from the screen it was sent.
            last is CodexInputItem.Message && raw.startsWith("<screen app=\"") -> {
                delay(500)
                val app = raw.substringAfter("<screen app=\"").substringBefore('"')
                val lines = raw.substringAfter(">\n").substringBefore("\n</screen>").lines().filter { it.isNotBlank() }
                write("You're in $app. It shows " + lines.take(4).joinToString(", ") + ".")
            }
            // Multi-turn check: says back what earlier turns the request carried.
            last is CodexInputItem.Message && "what did i" in ask -> {
                delay(300)
                val earlier = request.input.filterIsInstance<CodexInputItem.Message>()
                    .filter { it.role == "user" }
                    .dropLast(1)
                    .map { it.text.substringBefore("\n\nNow:").substringAfterLast("</screen>").trim() }
                write(
                    if (earlier.isEmpty()) "Nothing yet today."
                    else "${earlier.size} earlier. Last: " + earlier.takeLast(3).joinToString(", ") { "\"$it\"" } + ".",
                )
            }
            last is CodexInputItem.Message && "metro" in ask -> webAnswer()
            last is CodexInputItem.ToolResult && "task" in ask -> {
                val tasks = JSONObject(last.output).optJSONObject("data")?.optJSONArray("tasks") ?: JSONArray()
                val open = (0 until tasks.length()).map { tasks.getJSONObject(it) }.filterNot { it.optBoolean("done") }
                write(
                    if (open.isEmpty()) "Nothing open today."
                    else "You have ${open.size} open: " + open.joinToString(", ") { it.optString("text") } + ".",
                )
            }
            "task" in ask -> {
                delay(400)
                emit(CodexStreamEvent.ToolCall("demo-assistant", "list_tasks", "{\"date\":null}"))
            }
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

    private const val ALARM_QUESTION = "What time should I set it for?"
    private val HOUR = Regex("\\b(1[0-2]|[1-9])(?::(\\d{2}))? ?(am|pm|a\\.m\\.|p\\.m\\.)?(?= |$|\\.)")

    /**
     * Says back what a message with attachments carried once inlined: how many
     * photos, which files and how big, or which ones are gone from the phone.
     * Asking with "fail" gives a backend-style error instead.
     */
    private fun attachmentReply(last: CodexInputItem?): String? {
        val raw = last as? CodexInputItem.Raw ?: return null
        val item = runCatching { JSONObject(raw.json) }.getOrNull() ?: return null
        if (item.optString("role") != "user") return null
        val content = item.optJSONArray("content") ?: return null
        val parts = (0 until content.length()).mapNotNull(content::optJSONObject)
        val photos = parts.filter { it.optString("type") == "input_image" }
        val files = parts.filter { it.optString("type") == "input_file" }
        val missing = parts.count { it.optString("type") == "input_text" && "no longer on this phone" in it.optString("text") }
        if (photos.isEmpty() && files.isEmpty() && missing == 0) return null
        val text = parts.lastOrNull { it.optString("type") == "input_text" }?.optString("text").orEmpty()
        if ("fail" in text.lowercase()) {
            throw CodexResponseException("Invalid file data: unsupported MIME type", retryable = false)
        }
        fun kb(reference: String) = (raw.files[reference.removePrefix(ChatAttachments.REF_PREFIX)]?.length() ?: 0L) / 1024
        val lines = buildList {
            if (photos.isNotEmpty()) {
                add(
                    "I can see **${photos.size} photo${if (photos.size == 1) "" else "s"}** (" +
                        photos.joinToString(", ") { "${kb(it.optString("image_url"))} KB" } + ").",
                )
            }
            files.forEach { add("Got **${it.optString("filename")}**, ${kb(it.optString("file_data"))} KB.") }
            if (missing > 0) add("$missing attachment${if (missing == 1) " is" else "s are"} no longer on this phone.")
        }
        return lines.joinToString(" ")
    }

    /** A web search, then an answer citing two pages, like the hosted web_search tool. */
    private suspend fun FlowCollector<CodexStreamEvent>.webAnswer() {
        delay(400)
        emit(CodexStreamEvent.OutputItem(JSONObject().put("type", "web_search_call").put("status", "completed").toString()))
        val text = "Yes. Purple and Green lines run 5 AM to 11 PM today. Yellow Line trains every 15 minutes."
        write(text)
        val annotations = JSONArray()
            .put(JSONObject().put("type", "url_citation").put("url", "https://english.bmrc.co.in/timings"))
            .put(JSONObject().put("type", "url_citation").put("url", "https://www.thehindu.com/news/cities/bangalore/metro"))
        val content = JSONObject().put("type", "output_text").put("text", text).put("annotations", annotations)
        emit(
            CodexStreamEvent.OutputItem(
                JSONObject().put("type", "message").put("role", "assistant").put("content", JSONArray().put(content)).toString()
            )
        )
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
