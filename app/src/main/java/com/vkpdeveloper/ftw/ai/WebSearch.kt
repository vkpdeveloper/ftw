package com.vkpdeveloper.ftw.ai

import com.vkpdeveloper.ftw.chatgpt.network.CodexResponseException
import org.json.JSONObject

/**
 * The hosted web search tool for chat and the assistant (N29), and the
 * sources an answer cited (C06). Some accounts' backends refuse the tool;
 * after the first refusal it is left out for the rest of the process.
 */
object WebSearch {
    @Volatile private var supported = true

    /** A fresh tool definition to add to a request, or null once the backend refused it. */
    fun tool(): JSONObject? = if (supported) JSONObject().put("type", "web_search") else null

    /** True when [error] is the backend refusing web search; ask again without it. */
    fun refusedBy(error: Throwable): Boolean {
        val refused = supported && error is CodexResponseException && !error.retryable && rejects(error.message)
        if (refused) supported = false
        return refused
    }

    internal fun rejects(message: String?): Boolean {
        val text = message.orEmpty().lowercase()
        return "web_search" in text || ("tool" in text && ("support" in text || "invalid" in text))
    }

    fun isSearch(item: JSONObject?) = item?.optString("type") == "web_search_call"

    /** Distinct cited links in a finished message item, in the order cited. */
    fun citedUrls(item: JSONObject?): List<String> {
        if (item?.optString("type") != "message") return emptyList()
        val content = item.optJSONArray("content") ?: return emptyList()
        val urls = linkedSetOf<String>()
        for (i in 0 until content.length()) {
            val annotations = content.optJSONObject(i)?.optJSONArray("annotations") ?: continue
            for (j in 0 until annotations.length()) {
                val annotation = annotations.optJSONObject(j) ?: continue
                if (annotation.optString("type") == "url_citation") {
                    annotation.optString("url").takeIf { it.startsWith("http") }?.let(urls::add)
                }
            }
        }
        return urls.toList()
    }

    /** "https://www.bmrc.co.in/x?y" -> "bmrc.co.in" */
    fun domain(url: String): String =
        url.substringAfter("://").substringBefore('/').substringBefore('?').removePrefix("www.")

    internal fun resetForTest() {
        supported = true
    }
}
