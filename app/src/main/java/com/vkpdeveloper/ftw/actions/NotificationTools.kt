package com.vkpdeveloper.ftw.actions

import android.content.Context
import android.text.format.DateUtils
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.ai.AiScope
import com.vkpdeveloper.ftw.chatgpt.tools.ToolInput
import com.vkpdeveloper.ftw.chatgpt.tools.ToolInputException
import com.vkpdeveloper.ftw.chatgpt.tools.optionalInt
import com.vkpdeveloper.ftw.chatgpt.tools.optionalString
import com.vkpdeveloper.ftw.notifications.history.HistoryNote
import com.vkpdeveloper.ftw.notifications.history.NotificationHistory
import org.json.JSONArray
import org.json.JSONObject

/** Reading the notification history (N04) from chat and the assistant. */
class NotificationTools(context: Context) {
    private val appContext = context.applicationContext

    suspend fun execute(name: String, args: JSONObject): JSONObject = when (name) {
        SEARCH_NOTIFICATIONS -> search(args)
        else -> throw ToolInputException("unknown_tool", "This tool is not available.")
    }

    private suspend fun search(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "query", "app", "hours")
        requireHistory()
        val query = args.optionalString("query", 80)
        val app = args.optionalString("app", 60)
        val hours = args.optionalInt("hours", 1, 24 * 30) ?: 48
        val since = System.currentTimeMillis() - hours * HOUR_MS
        val labels = mutableMapOf<String, String>()
        val rows = NotificationHistory.recent(appContext, since, 500)
            .filter { note -> app == null || appLabel(note.pkg, labels).contains(app, ignoreCase = true) }
            .filter { note -> query == null || matches(note, query) }
            .take(MAX_ROWS)
        return JSONObject()
            .put("kept_days", ActionsSettings(appContext).config.historyDays)
            .put("notifications", JSONArray().apply {
                rows.forEach { note ->
                    put(JSONObject()
                        .put("app", appLabel(note.pkg, labels))
                        .put("from", note.sender.ifBlank { note.conversation })
                        .put("chat", if (note.isMessage) note.conversation else JSONObject.NULL)
                        .put("text", note.text.take(600))
                        .put("when", DateUtils.getRelativeTimeSpanString(note.postedAt).toString()))
                }
            })
    }

    private fun requireHistory() {
        if (!AiGate.allows(appContext, AiScope.NOTIFICATIONS) || ActionsSettings(appContext).config.historyDays == 0) {
            throw ToolInputException(
                "history_off",
                "Notification history is off. Turn it on in Settings, AI, Notification history.",
            )
        }
    }

    private fun appLabel(pkg: String, cache: MutableMap<String, String>): String = cache.getOrPut(pkg) {
        runCatching {
            val pm = appContext.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
    }

    companion object {
        const val SEARCH_NOTIFICATIONS = "search_notifications"
        private const val MAX_ROWS = 25
        private const val HOUR_MS = 60 * 60 * 1000L

        /** Every word of [query] appears in who wrote it, the chat or the text. */
        internal fun matches(note: HistoryNote, query: String): Boolean {
            val haystack = "${note.sender} ${note.conversation} ${note.text}".lowercase()
            return query.lowercase().split(Regex("\\s+")).filter { it.length > 1 }.all { haystack.contains(it) }
        }

        val specs = listOf(
            ToolSpecs.spec(
                SEARCH_NOTIFICATIONS,
                "Search notifications kept on this phone, including ones already swiped away: messages, mail, delivery and app alerts. Codes and bank messages are never kept. Use it for 'what did Rahul send', 'when is my delivery', 'did anyone message about Friday'.",
                "query" to ToolSpecs.nullableString("Words to find in the sender, chat or text, or null for the latest.", 80),
                "app" to ToolSpecs.nullableString("App name to limit to, or null.", 60),
                "hours" to ToolSpecs.nullableInteger("How far back in hours, or null for 48.", 1, 720),
            ),
        )
    }
}
