package com.vkpdeveloper.ftw.index

import android.content.Context
import com.vkpdeveloper.ftw.actions.ToolSpecs
import com.vkpdeveloper.ftw.ai.AiRisk
import com.vkpdeveloper.ftw.ai.AiScope
import com.vkpdeveloper.ftw.ai.AiToolInfo
import com.vkpdeveloper.ftw.ai.AiTools
import com.vkpdeveloper.ftw.chatgpt.tools.ToolInput
import com.vkpdeveloper.ftw.chatgpt.tools.optionalInt
import com.vkpdeveloper.ftw.chatgpt.tools.requiredString
import org.json.JSONArray
import org.json.JSONObject

/**
 * N71: chat and the assistant answer from the user's own files, citing
 * where each line came from ("journal, 12 Oct"). Reads the [PersonalIndex];
 * snippets are bounded so a search never pours whole files into the chat.
 */
object IndexTools {
    const val SEARCH_MY_FILES = "search_my_files"
    val NAMES = setOf(SEARCH_MY_FILES)

    val specs = listOf(
        ToolSpecs.spec(
            SEARCH_MY_FILES,
            "Search the user's own notes kept by FTW: journal and other logs, reports, saved memories, summaries of saved links and text in screenshots they added. Use it for 'what did I write about Pune', 'when did I last feel tired', 'that article about sleep I saved'. Cite each answer by its source, such as 'journal, 12 Oct'.",
            "query" to ToolSpecs.string("Keywords to find.", 80),
            "limit" to ToolSpecs.nullableInteger("Most results to return, or null for 8.", 1, 15),
        ),
    )

    init {
        AiTools.register(SEARCH_MY_FILES, AiToolInfo(AiRisk.READ, setOf(AiScope.MEMORY)))
    }

    suspend fun execute(context: Context, name: String, args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "query", "limit")
        val query = args.requiredString("query", 80)
        val limit = args.optionalInt("limit", 1, 15) ?: 8
        val hits = PersonalIndex.search(context, query, limit = limit)
        return JSONObject()
            .put("count", hits.size)
            .put("results", JSONArray().apply {
                hits.forEach { hit ->
                    put(JSONObject().put("source", citation(hit.doc)).put("text", hit.snippet))
                }
            })
    }

    /** "journal, 12 Oct", "saved link: Sleep and memory", "screenshot, 3 Nov". */
    fun citation(doc: IndexDoc): String = when (doc.source) {
        IndexSource.LINK.id -> "saved link: ${doc.title}"
        IndexSource.SCREENSHOT.id -> "screenshot, ${doc.title}"
        else -> doc.title
    }
}
