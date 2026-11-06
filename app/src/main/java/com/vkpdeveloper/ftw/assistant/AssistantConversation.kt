package com.vkpdeveloper.ftw.assistant

import android.content.Context
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.data.Prefs
import java.util.Calendar
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject

internal class AssistantConversation(
    private val read: (() -> String)? = null,
    private val write: (String) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: () -> TimeZone = TimeZone::getDefault,
) {
    internal data class Snapshot(val day: Long, val messages: List<CodexInputItem.Message>)

    private var cached = ""

    fun snapshot(): Snapshot =
        synchronized(lock) {
            val day = dayStart(now(), zone())
            val stored = runCatching { JSONObject(read?.invoke() ?: cached) }.getOrNull()
            if (stored?.optLong("day") != day) {
                save(day, emptyList())
                return@synchronized Snapshot(day, emptyList())
            }
            val turns = stored.optJSONArray("turns") ?: JSONArray()
            val messages = buildList {
                for (i in 0 until turns.length()) {
                    val turn = turns.optJSONObject(i) ?: continue
                    add(CodexInputItem.Message("user", turn.optString("user").take(2000)))
                    add(CodexInputItem.Message("assistant", turn.optString("assistant").take(2000)))
                }
            }
            Snapshot(day, messages)
        }

    fun append(day: Long, user: String, assistant: String) =
        synchronized(lock) {
            val current = snapshot()
            // A reply finishing after 06:00 must not repopulate the new day's context.
            if (current.day != day) return@synchronized
            val messages = current.messages.toMutableList()
            messages += CodexInputItem.Message("user", user.take(2000))
            messages += CodexInputItem.Message("assistant", assistant.take(2000))
            var characters = messages.sumOf { it.text.length }
            while (messages.size > 200 || characters > 48_000) {
                characters -= messages.removeAt(0).text.length
                characters -= messages.removeAt(0).text.length
            }
            save(day, messages)
        }

    fun clear() = synchronized(lock) { save(dayStart(now(), zone()), emptyList()) }

    private fun save(day: Long, messages: List<CodexInputItem.Message>) {
        val turns = JSONArray()
        messages.chunked(2).forEach { turn ->
            turns.put(JSONObject().put("user", turn[0].text).put("assistant", turn[1].text))
        }
        cached = JSONObject().put("day", day).put("turns", turns).toString()
        write(cached)
    }

    companion object {
        private val lock = Any()

        /** Today's turns from the phone's copy, the one the capsule keeps until 6 AM. */
        fun stored(context: Context): AssistantConversation {
            val prefs = Prefs(context)
            return AssistantConversation({ prefs.assistantConversation }, { prefs.assistantConversation = it })
        }

        fun today(context: Context): Snapshot = stored(context).snapshot()

        internal fun dayStart(now: Long, zone: TimeZone): Long =
            Calendar.getInstance(zone)
                .apply {
                    timeInMillis = now
                    if (get(Calendar.HOUR_OF_DAY) < 6) add(Calendar.DAY_OF_YEAR, -1)
                    set(Calendar.HOUR_OF_DAY, 6)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                .timeInMillis
    }
}
