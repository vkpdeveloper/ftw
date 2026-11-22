package com.vkpdeveloper.ftw.assistant

import android.content.Context
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.data.Prefs
import java.util.Calendar
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject

/**
 * The assistant's conversation for one assistant day, 06:00 to 06:00, shared
 * by the bar over home and over apps. One instance is one opening of the bar:
 * its turns are the ones tagged with [opening], however many
 * [AssistantSession]s the view model goes through while it stays open.
 *
 * A conversation still going when 06:00 passes keeps its day until it ends:
 * the bar closes (this instance goes away) or nobody talks for [IDLE_MS].
 * The next opening starts the new day, which drops the old turns.
 */
internal class AssistantConversation(
    private val read: (() -> String)? = null,
    private val write: (String) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: () -> TimeZone = TimeZone::getDefault,
) {
    /** [opened] is the index in [messages] where this opening's own turns begin. */
    internal data class Snapshot(val day: Long, val messages: List<CodexInputItem.Message>, val opened: Int)

    private class Turn(val user: String, val assistant: String, val by: String)

    private var cached = ""
    private val opening = java.util.UUID.randomUUID().toString()
    /** The day this opening talks in, held past 06:00 while it is in use. */
    private var day: Long? = null
    private var lastActive = now()

    fun snapshot(): Snapshot =
        synchronized(lock) {
            val (day, turns) = load()
            val own = turns.indexOfFirst { it.by == opening }.takeIf { it >= 0 } ?: turns.size
            Snapshot(day, turns.flatMap { listOf(user(it.user), assistant(it.assistant)) }, own * 2)
        }

    fun append(day: Long, user: String, assistant: String) =
        synchronized(lock) {
            val (current, turns) = load()
            // A reply from an ended day must not repopulate the new day's context.
            if (current != day) return@synchronized
            turns += Turn(user.take(MAX_TEXT), assistant.take(MAX_TEXT), opening)
            trim(turns)
            save(day, turns)
        }

    /** Today's turns, or none once the day this opening talks in has ended. */
    private fun load(): Pair<Long, MutableList<Turn>> {
        val time = now()
        val today = dayStart(time, zone())
        var day = day?.takeIf { time - lastActive < IDLE_MS } ?: today
        val stored = runCatching { JSONObject(read?.invoke() ?: cached) }.getOrNull()
        val storedDay = stored?.optLong("day")
        // Another opening already moved on to a newer day: never write over it.
        if (storedDay != null && storedDay > day) day = today
        this.day = day
        lastActive = time
        if (storedDay != day) {
            save(day, emptyList())
            return day to mutableListOf()
        }
        val array = stored.optJSONArray("turns") ?: JSONArray()
        val turns = mutableListOf<Turn>()
        for (i in 0 until array.length()) {
            val turn = array.optJSONObject(i) ?: continue
            turns += Turn(turn.optString("user").take(MAX_TEXT), turn.optString("assistant").take(MAX_TEXT), turn.optString("by"))
        }
        return day to turns
    }

    private fun save(day: Long, turns: List<Turn>) {
        val array = JSONArray()
        turns.forEach { array.put(JSONObject().put("user", it.user).put("assistant", it.assistant).put("by", it.by)) }
        cached = JSONObject().put("day", day).put("turns", array).toString()
        write(cached)
    }

    companion object {
        private val lock = Any()

        /**
         * Long enough to read an answer or think about the next question,
         * short enough that a bar left open on the table isn't still in
         * yesterday's day hours after 06:00. Leaving the screen closes the bar,
         * so this only counts while it stays open.
         */
        internal const val IDLE_MS = 10 * 60_000L

        private const val MAX_TEXT = 2000

        /**
         * The prompt is today's turns, oldest first. They are trimmed in jumps,
         * not one turn at a time, so the head of the prompt stays byte-stable
         * (and cached) for many turns between trims; see CodexTranscriptWindow.
         */
        internal const val MAX_TURNS = 100
        internal const val KEEP_TURNS = 70
        internal const val MAX_CHARS = 48_000
        internal const val KEEP_CHARS = 32_000

        private fun trim(turns: MutableList<Turn>) {
            fun chars() = turns.sumOf { it.user.length + it.assistant.length }
            if (turns.size <= MAX_TURNS && chars() <= MAX_CHARS) return
            var characters = chars()
            while (turns.size > 1 && (turns.size > KEEP_TURNS || characters > KEEP_CHARS)) {
                val dropped = turns.removeAt(0)
                characters -= dropped.user.length + dropped.assistant.length
            }
        }

        private fun user(text: String) = CodexInputItem.Message("user", text)

        private fun assistant(text: String) = CodexInputItem.Message("assistant", text)

        /** Today's turns from the phone's copy. */
        fun stored(context: Context): AssistantConversation {
            val prefs = Prefs(context)
            return AssistantConversation({ prefs.assistantConversation }, { prefs.assistantConversation = it })
        }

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
