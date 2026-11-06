package com.vkpdeveloper.ftw.ai

import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponseRequest
import com.vkpdeveloper.ftw.chatgpt.network.CodexStreamEvent
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.FlowCollector
import org.json.JSONArray
import org.json.JSONObject

/**
 * Debug demo answers for the surfaces outside chat (DemoChatStream hands
 * every "ftw-quick" request here), so they can be driven on a device with no
 * account. Tool calls stay real; only the model is faked.
 */
internal object DemoQuick {
    fun handles(request: CodexResponseRequest) = request.promptCacheKey?.startsWith("ftw-quick") == true

    suspend fun FlowCollector<CodexStreamEvent>.reply(request: CodexResponseRequest) {
        val user = request.input.filterIsInstance<CodexInputItem.Message>().lastOrNull { it.role == "user" }?.text.orEmpty().lowercase()
        val rules = request.instructions
        val web = (0 until request.toolDefinitions.length()).any {
            request.toolDefinitions.optJSONObject(it)?.optString("type") == "web_search"
        }
        val lastResult = request.input.lastOrNull() as? CodexInputItem.ToolResult
        if (lastResult == null && "edit photo" in user && "show_apps" in request.toolDefinitions.toString()) {
            emit(CodexStreamEvent.ToolCall("demo-apps", "show_apps", """{"names":["Photos","Snapseed","Gallery"],"kinds":["photos"]}"""))
            emit(CodexStreamEvent.Completed(null, null, null))
            return
        }
        val text = when {
            "set up FTW" in rules -> setup(request.input.filterIsInstance<CodexInputItem.Message>().last().text)
            lastResult?.callId == "demo-apps" -> JSONObject(lastResult.output).optJSONObject("data")?.optJSONArray("shown")
                ?.let { shown -> List(shown.length()) { shown.optString(it) } }?.takeIf { it.isNotEmpty() }
                ?.let { "${it.joinToString(" or ")} can do that." } ?: "Nothing on your phone does that yet."
            lastResult != null -> "Done. " + JSONObject(lastResult.output).optJSONObject("data")?.optString("message").orEmpty()
            "Break this task" in rules -> "[\"Pick dates with Ana\", \"Book flights\", \"Book stay\", \"Pack bags\"]"
            "smaller first step" in rules -> "Pump the bike tyres"
            "warmer and kinder" in rules -> "So sorry, I can't make it today, something came up. Could we do tomorrow instead?"
            "Fix spelling" in rules -> "Can't make it today, something came up. Let's do tomorrow."
            "shorter" in rules -> "Can't today. Tomorrow?"
            "more formal" in rules -> "I'm afraid I can't make it today as something has come up. Could we meet tomorrow instead?"
            "Translate" in rules -> "आज नहीं आ पाऊँगा, कुछ काम आ गया। कल मिलते हैं?"
            "Explain what the selected text" in rules -> "You can't rent the flat, or any room in it, to someone else unless the owner agrees in writing first."
            "You file one short sentence" in rules && "flat" in user ->
                """{"kind":"remember","text":"Ana's flat is 4B","key":"ana_flat","question":"Which flat is Ana's?","answer":"Ana's flat is 4B"}"""
            "You file one short sentence" in rules -> """{"kind":"note","text":"${user.replace("\"", "")}"}"""
            "<screen " in user && "summar" in user -> "Suresh wants you to confirm by Friday if you're renewing for 11 months. Rent goes to ₹19,500 from December."
            "<screen " in user -> "This screen is about a lease renewal. They want an answer by Friday."
            "metro" in user -> "Yes. Purple and Green lines run 5 AM to 11 PM today. Yellow Line trains every 15 minutes."
            "rice" in user -> "About 185 to 200 g of uncooked rice in a 240 ml cup. Cooked, the same cup is about 160 g because the grains hold water."
            else -> "Here is a short demo answer."
        }
        delay(400)
        text.split(" ").forEachIndexed { index, word ->
            delay(35)
            emit(CodexStreamEvent.TextDelta(if (index == 0) word else " $word"))
        }
        if (web && "metro" in user) {
            emit(CodexStreamEvent.OutputItem(JSONObject().put("type", "web_search_call").put("status", "completed").toString()))
            val annotations = JSONArray()
                .put(JSONObject().put("type", "url_citation").put("url", "https://english.bmrc.co.in/timings"))
                .put(JSONObject().put("type", "url_citation").put("url", "https://www.thehindu.com/news/cities/bangalore/metro"))
            emit(
                CodexStreamEvent.OutputItem(
                    JSONObject().put("type", "message").put("role", "assistant").put(
                        "content",
                        JSONArray().put(JSONObject().put("type", "output_text").put("text", text).put("annotations", annotations)),
                    ).toString()
                )
            )
        }
        emit(CodexStreamEvent.Completed(null, null, null))
    }

    /** Apps named in the description become Essentials, or pauses when wanted less. */
    private fun setup(message: String): String {
        val facts = JSONObject(message.substringBefore("\n\nHow I use my phone: "))
        val said = message.substringAfter("How I use my phone: ").lowercase()
        val apps = facts.optJSONArray("installedApps") ?: JSONArray()
        val essentials = JSONArray()
        val pause = JSONArray()
        for (i in 0 until apps.length()) {
            val (label, pkg) = apps.optString(i).split(" = ").let { it.first().lowercase() to it.last() }
            when {
                "less $label" in said -> pause.put(pkg)
                label in said -> essentials.put(pkg)
            }
        }
        val settings = JSONArray()
        if ("music" in said) settings.put(JSONObject().put("path", "appearance.nowPlaying").put("value", "true"))
        return JSONObject().put("essentials", essentials).put("pause", pause).put("settings", settings).toString()
    }
}
