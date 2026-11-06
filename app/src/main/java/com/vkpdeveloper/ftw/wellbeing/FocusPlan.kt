package com.vkpdeveloper.ftw.wellbeing

import android.content.Context
import com.vkpdeveloper.ftw.chatgpt.ApprovalText
import androidx.core.content.edit
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

/** A focus block asked for in words: when it ends and what it is for. */
data class FocusRequest(val endsAt: Long?, val task: String?)

/**
 * Reads "focus on my thesis till 5", "deep mode for 25 minutes", "focus
 * until 17:30" in code. Only sentences that start with a focus word count, so
 * "work on the deck until 5" stays a task.
 */
object FocusSentence {
    private val START = Regex("^(?:start |begin |turn on )?(?:deep mode|deep work|focus mode|focus|deep focus)\\b\\s*(.*)$")
    private val UNTIL = Regex("\\b(?:till|until|to|til)\\s+(\\d{1,2})(?:[:.](\\d{2}))?\\s*(am|pm|a\\.m\\.|p\\.m\\.)?(?=\\s|$)")
    private val FOR = Regex("\\bfor\\s+(an?|half an|one|two|three|\\d+(?:\\.\\d+)?)\\s*(hours?|hrs?|h|minutes?|mins?|m)\\b")
    private val BARE = Regex("^(\\d+(?:\\.\\d+)?)\\s*(hours?|hrs?|h|minutes?|mins?|m)\\b")

    const val MAX_MINUTES = 12 * 60

    fun parse(text: String, now: Long = System.currentTimeMillis()): FocusRequest? {
        val s = text.trim().lowercase(Locale.ROOT).trimEnd('.', '!', '?')
        val rest = START.matchEntire(s)?.groupValues?.get(1)?.trim() ?: return null
        var endsAt: Long? = null
        var timePart: IntRange? = null
        UNTIL.find(rest)?.let { m ->
            endsAt = untilTime(m.groupValues[1].toInt(), m.groupValues[2].toIntOrNull() ?: 0, m.groupValues[3], now)
                ?: return null
            timePart = m.range
        }
        if (endsAt == null) {
            (FOR.find(rest) ?: BARE.find(rest))?.let { m ->
                val minutes = minutes(m.groupValues[1], m.groupValues[2]) ?: return null
                endsAt = now + minutes * 60_000L
                timePart = m.range
            }
        }
        val words = timePart?.let { rest.removeRange(it) } ?: rest
        val task = Regex("^(?:on|for)\\s+(.+)$").matchEntire(words.trim())?.groupValues?.get(1)?.trim()
            ?.takeIf { it.isNotBlank() }
        if (endsAt == null && task == null && rest.isNotBlank()) return null
        return FocusRequest(endsAt, task)
    }

    private fun minutes(amount: String, unit: String): Long? {
        val n = when (amount) {
            "a", "an", "one" -> 1.0
            "half an" -> 0.5
            "two" -> 2.0
            "three" -> 3.0
            else -> amount.toDoubleOrNull() ?: return null
        }
        val minutes = if (unit.startsWith("h")) n * 60 else n
        return minutes.toLong().takeIf { it in 1..MAX_MINUTES }
    }

    /**
     * The next time the clock reads [hour]:[minute]. Without am or pm a 1 to
     * 12 hour means the nearer of the two, so "till 5" at 2:46 pm is 5 pm.
     */
    fun untilTime(hour: Int, minute: Int, period: String, now: Long): Long? {
        if (minute !in 0..59) return null
        val p = period.replace(".", "")
        val candidates = when {
            p == "am" && hour in 1..12 -> listOf(hour % 12)
            p == "pm" && hour in 1..12 -> listOf(hour % 12 + 12)
            p.isEmpty() && (hour in 13..23 || hour == 0) -> listOf(hour)
            p.isEmpty() && hour in 1..12 -> listOf(hour % 12, hour % 12 + 12)
            else -> return null
        }
        val next = candidates.map { h ->
            Calendar.getInstance().apply {
                timeInMillis = now
                set(Calendar.HOUR_OF_DAY, h)
                set(Calendar.MINUTE, minute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                if (timeInMillis <= now) add(Calendar.DAY_OF_YEAR, 1)
            }.timeInMillis
        }.min()
        return next.takeIf { it - now <= MAX_MINUTES * 60_000L }
    }

    /** "5 pm (2 h 14 min)": the end and how long until it. */
    fun untilLabel(endsAt: Long, now: Long = System.currentTimeMillis()): String {
        val minutes = ((endsAt - now + 59_999) / 60_000).coerceAtLeast(1)
        val length = if (minutes >= 60) "${minutes / 60} h${if (minutes % 60 > 0) " ${minutes % 60} min" else ""}" else "$minutes min"
        return "${clock(endsAt)} ($length)"
    }

    /** "Start deep mode until 5 pm (2 h 14 min)", then what it blocks and which apps stay open. */
    fun approvalText(context: Context, args: JSONObject, now: Long = System.currentTimeMillis()): ApprovalText {
        val minutes = args.optInt("minutes", 0)
        val action = if (minutes > 0) "Start deep mode until ${untilLabel(now + minutes * 60_000L, now)}" else "Start deep mode"
        val pm = context.packageManager
        val apps = args.optJSONArray("allowed_apps")?.let { list ->
            (0 until list.length()).map { list.optString(it) }.filter { it.isNotBlank() }
        }.orEmpty().mapNotNull { pkg ->
            runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrNull()
        }
        val detail = "Do Not Disturb on, social apps blocked" +
            if (apps.isNotEmpty()) ". Apps you can open: ${apps.joinToString(", ")}" else ""
        return ApprovalText(action, detail)
    }

    fun clock(at: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = at }
        val h = c.get(Calendar.HOUR)
        val m = c.get(Calendar.MINUTE)
        val ampm = if (c.get(Calendar.AM_PM) == Calendar.AM) "am" else "pm"
        return "${if (h == 0) 12 else h}${if (m > 0) ":%02d".format(m) else ""} $ampm"
    }
}

/**
 * The running session's end time and allowed apps. Session state, so it sits
 * in a prefs file of its own and never in config.json.
 */
object FocusPlanStore {
    private const val FILE = "deep_mode_plan"
    private const val ENDS_AT = "ends_at"
    private const val ALLOWED = "allowed"
    private const val TASK = "task"

    private fun file(context: Context) = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun endsAt(context: Context): Long? = file(context).getLong(ENDS_AT, 0L).takeIf { it > 0L }

    fun allowed(context: Context): Set<String> = file(context).getStringSet(ALLOWED, emptySet()).orEmpty().toSet()

    fun task(context: Context): String? = file(context).getString(TASK, null)

    fun set(context: Context, endsAt: Long?, allowed: Set<String>, task: String?) = file(context).edit {
        if (endsAt != null) putLong(ENDS_AT, endsAt) else remove(ENDS_AT)
        putStringSet(ALLOWED, allowed)
        if (task != null) putString(TASK, task) else remove(TASK)
    }

    fun clear(context: Context) = file(context).edit { clear() }
}
