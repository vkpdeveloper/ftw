package com.vkpdeveloper.ftw.tasks

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * A typed task line with any day or time phrase taken out. [spans] are the
 * ranges of the original line that were read as the day or time, so the field
 * can highlight them. [date] is the task day it lands on and [time] is
 * "HH:mm"; both are null when nothing was found.
 */
data class TaskLine(
    val text: String,
    val date: String? = null,
    val time: String? = null,
    val spans: List<IntRange> = emptyList(),
) {
    val hasWhen: Boolean get() = date != null
}

/**
 * Reads "tomorrow 9pm", "in 3 days", "next friday", "8th november" and the
 * like out of a typed task, with fixed rules and no AI. The first day phrase
 * and the first time phrase win; anything else stays in the text.
 *
 * Relative days count from the task day (which turns at 04:00, see
 * [TaskDay]). A time with no day lands at its next occurrence.
 */
object TaskLineParser {

    fun parse(raw: String, now: Long = System.currentTimeMillis(), dayFirst: Boolean = true): TaskLine {
        val plain = TaskLine(raw.trim())
        if (raw.isBlank()) return plain
        // Lowercased char by char so every index still points into `raw`.
        val lower = String(CharArray(raw.length) { raw[it].lowercaseChar() })
        val today = TaskDay.today(now)

        val day = findDay(lower, today, now, dayFirst)
        val time = findTime(lower, day?.range)
        val part = if (time == null && day != null) partAfter(lower, day.range.last + 1) else null
        if (day == null && time == null) return plain

        var clock = time?.clock ?: part?.clock
        val date: String
        if (day != null) {
            date = day.date
            // A bare hour on a named day: 1 to 6 is afternoon, 7 to 11 morning.
            if (time != null && time.ambiguous && clock!!.first in 1..6) clock = clock.first + 12 to clock.second
        } else {
            val next = nextOccurrence(clock!!, time!!.ambiguous, now)
            date = next.first
            clock = next.second
        }
        val hhmm = clock?.let { (h, m) -> "%02d:%02d".format(Locale.US, h, m) }

        val spans = listOfNotNull(day?.range, time?.range, part?.range).sortedBy { it.first }
        val text = strip(raw, spans)
        // "tomorrow" on its own is a task about tomorrow, not an empty task.
        if (text.isEmpty()) return plain
        return TaskLine(text = text, date = date, time = hhmm, spans = spans)
    }

    // ---- Days ----------------------------------------------------------------

    private class DayMatch(val range: IntRange, val date: String)

    private fun findDay(lower: String, today: String, now: Long, dayFirst: Boolean): DayMatch? {
        val found = mutableListOf<DayMatch>()
        fun add(m: MatchResult, date: String?) {
            if (date != null) found += DayMatch(m.range, date)
        }

        DAY_AFTER.findAll(lower).forEach { add(it, TaskDay.addDays(today, 2)) }
        TODAY.findAll(lower).forEach { add(it, today) }
        TOMORROW.findAll(lower).forEach { add(it, TaskDay.addDays(today, 1)) }
        IN_N.findAll(lower).forEach { m ->
            val n = count(m.groupValues[1]) ?: return@forEach
            val days = if (m.groupValues[2].startsWith("week")) n * 7 else n
            add(m, TaskDay.addDays(today, days))
        }
        NEXT_WEEK.findAll(lower).forEach { add(it, TaskDay.addDays(today, 8 - weekday(today))) }
        WEEKEND.findAll(lower).forEach {
            val wd = weekday(today)
            add(it, if (wd >= 6) today else TaskDay.addDays(today, 6 - wd))
        }
        NEXT_WEEKDAY.findAll(lower).forEach { m ->
            val target = weekdayIndex(m.groupValues[1]) ?: return@forEach
            val nextMonday = TaskDay.addDays(today, 8 - weekday(today))
            add(m, TaskDay.addDays(nextMonday, target - 1))
        }
        WEEKDAY.findAll(lower).forEach { m ->
            val target = weekdayIndex(m.groupValues[2]) ?: return@forEach
            // A weekday is often what the task is about ("Reply to Priya about
            // Saturday plans"), so it only counts after "on"/"this"/"by", or
            // last on the line (a time may follow) and not after "about" and the like.
            val prefixed = m.groupValues[1].isNotEmpty()
            if (!prefixed) {
                val last = WEEKDAY_TAIL.matches(lower.substring(m.range.last + 1))
                if (!last || TOPIC_BEFORE.containsMatchIn(lower.substring(0, m.range.first))) return@forEach
            }
            val ahead = (target - weekday(today) + 7) % 7
            add(m, TaskDay.addDays(today, if (ahead == 0) 7 else ahead))
        }
        DAY_MONTH.findAll(lower).forEach { m ->
            add(m, calendarDate(m.groupValues[1], monthIndex(m.groupValues[2]), m.groupValues[3], today))
        }
        MONTH_DAY.findAll(lower).forEach { m ->
            add(m, calendarDate(m.groupValues[2], monthIndex(m.groupValues[1]), m.groupValues[3], today))
        }
        NUMERIC.findAll(lower).forEach { m ->
            val (d, mo) = if (dayFirst) m.groupValues[1] to m.groupValues[2] else m.groupValues[2] to m.groupValues[1]
            add(m, calendarDate(d, mo.toIntOrNull(), m.groupValues[3], today))
        }

        // Earliest phrase wins; at the same spot the longer reading does
        // ("day after tomorrow" over "tomorrow", "next friday" over "friday").
        return found.minWithOrNull(compareBy<DayMatch> { it.range.first }.thenByDescending { it.range.last })
    }

    /**
     * An explicit calendar date. Without a year, a date already past means
     * next year; with one, a past date isn't read as a day at all.
     */
    private fun calendarDate(dayText: String, month: Int?, yearText: String, today: String): String? {
        val day = dayText.toIntOrNull() ?: return null
        if (month == null || month !in 1..12 || day !in 1..31) return null
        val thisYear = today.substring(0, 4).toInt()
        val year = when {
            yearText.isEmpty() -> thisYear
            yearText.length == 2 -> 2000 + yearText.toInt()
            else -> yearText.toInt()
        }
        val iso = isoOrNull(year, month, day) ?: return null
        if (iso >= today) return iso
        if (yearText.isNotEmpty()) return null
        return isoOrNull(year + 1, month, day)
    }

    // ---- Times ---------------------------------------------------------------

    private class TimeMatch(val range: IntRange, val clock: Pair<Int, Int>, val ambiguous: Boolean)

    private fun findTime(lower: String, dayRange: IntRange?): TimeMatch? {
        val found = mutableListOf<TimeMatch>()
        fun add(m: MatchResult, hour: Int, minute: Int, ambiguous: Boolean) {
            if (hour !in 0..23 || minute !in 0..59) return
            if (dayRange != null && m.range.first <= dayRange.last && dayRange.first <= m.range.last) return
            found += TimeMatch(m.range, hour to minute, ambiguous)
        }

        MERIDIEM.findAll(lower).forEach { m ->
            val h = m.groupValues[1].toInt()
            if (h !in 1..12) return@forEach
            val pm = m.groupValues[3].startsWith("p")
            add(m, h % 12 + if (pm) 12 else 0, m.groupValues[2].ifEmpty { "0" }.toInt(), false)
        }
        COLON.findAll(lower).forEach { m ->
            val text = m.groupValues[1]
            val h = text.toInt()
            // "21:00" and "09:00" say which half of the day; "9:30" doesn't.
            add(m, h, m.groupValues[2].toInt(), h in 1..12 && !text.startsWith("0"))
        }
        AT_HOUR.findAll(lower).forEach { m -> add(m, m.groupValues[1].toInt(), 0, true) }
        NOON.findAll(lower).forEach { m -> add(m, 12, 0, false) }
        PART.findAll(lower).forEach { m -> add(m, partHour(m.groupValues[1]), 0, false) }

        return found.minWithOrNull(compareBy<TimeMatch> { it.range.first }.thenByDescending { it.range.last })
    }

    /** "tomorrow morning": a part of the day right after the day phrase. */
    private fun partAfter(lower: String, from: Int): TimeMatch? {
        val m = PART_AFTER_DAY.find(lower.substring(from)) ?: return null
        val lead = m.value.length - m.value.trimStart().length
        val range = (from + lead)..(from + m.range.last)
        return TimeMatch(range, partHour(m.groupValues[1]) to 0, false)
    }

    /**
     * The task day for a time typed with no day: today if it's still ahead,
     * otherwise tomorrow. An hour with no am/pm is whichever of its two
     * readings comes next ("at 9" after 9 am is 9 pm).
     */
    private fun nextOccurrence(clock: Pair<Int, Int>, ambiguous: Boolean, now: Long): Pair<String, Pair<Int, Int>> {
        val (hour, minute) = clock
        val hours = if (ambiguous && hour < 12) listOf(hour, hour + 12) else listOf(hour)
        val base = Calendar.getInstance().apply { timeInMillis = now }
        for (dayOffset in 0..1) {
            for (h in hours) {
                val at = (base.clone() as Calendar).apply {
                    add(Calendar.DAY_OF_YEAR, dayOffset)
                    set(Calendar.HOUR_OF_DAY, h)
                    set(Calendar.MINUTE, minute)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                if (at.timeInMillis > now) return TaskDay.today(at.timeInMillis) to (h to minute)
            }
        }
        return TaskDay.addDays(TaskDay.today(now), 1) to clock
    }

    // ---- Text ----------------------------------------------------------------

    /** The line without the matched phrases or the little words left dangling. */
    private fun strip(raw: String, spans: List<IntRange>): String {
        val chunks = mutableListOf<String>()
        var at = 0
        for (span in spans) {
            if (span.first > at) {
                var chunk = raw.substring(at, span.first).replace(BEFORE_SPAN, "")
                if (at > 0) chunk = chunk.replace(AFTER_SPAN, "")
                chunks += chunk
            }
            at = maxOf(at, span.last + 1)
        }
        if (at < raw.length) chunks += raw.substring(at).replace(AFTER_SPAN, "")
        return chunks.joinToString(" ").replace(SPACES, " ").trim()
    }

    // ---- Words ---------------------------------------------------------------

    /** Monday = 1 … Sunday = 7. */
    private fun weekday(iso: String): Int {
        val cal = Calendar.getInstance()
        cal.time = ISO.parse(iso)!!
        return (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7 + 1
    }

    private fun weekdayIndex(word: String): Int? =
        WEEKDAY_PREFIXES.indexOfFirst { word.startsWith(it) }.takeIf { it >= 0 }?.plus(1)

    private fun monthIndex(word: String): Int? =
        MONTH_PREFIXES.indexOfFirst { word.startsWith(it) }.takeIf { it >= 0 }?.plus(1)

    private fun count(word: String): Int? = word.toIntOrNull() ?: NUMBER_WORDS[word]

    private fun partHour(word: String): Int = when (word) {
        "morning" -> 9
        "afternoon" -> 14
        else -> 18
    }

    private fun isoOrNull(year: Int, month: Int, day: Int): String? {
        val cal = Calendar.getInstance().apply {
            isLenient = false
            clear()
            set(year, month - 1, day, 12, 0)
        }
        return runCatching { ISO.format(cal.time) }.getOrNull()
    }

    // SimpleDateFormat isn't thread-safe, and parsing runs on any thread.
    private val ISO: SimpleDateFormat get() = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    private val NUMBER_WORDS = mapOf(
        "a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4,
        "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10,
    )
    private val WEEKDAY_PREFIXES = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")
    private val MONTH_PREFIXES = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

    private const val WEEKDAY_WORD =
        "monday|tuesday|wednesday|thursday|friday|saturday|sunday|tues|thurs|thur|mon|tue|wed|thu|fri|sat|sun"
    private const val MONTH_WORD =
        "january|february|march|april|june|july|august|september|october|november|december|" +
            "jan|feb|mar|apr|may|jun|jul|aug|sept|sep|oct|nov|dec"
    private const val ON = "(?:(?:on|by) )?"
    /** A year after a date, but not an hour ("8 nov 10:30", "8 nov 10 pm"). */
    private const val YEAR = "(?:,? (\\d{4}|\\d{2})(?![:.\\d]| ?[ap]\\.?m\\b))?"

    private val DAY_AFTER = Regex("\\b${ON}(?:the )?day after (?:tomorrow|tmrw|tmr)\\b")
    private val TODAY = Regex("\\b(?:today|tonight)\\b(?!['’])")
    private val TOMORROW = Regex("\\b${ON}(?:tomorrow|tmrw|tmr|tmw)\\b(?!['’])")
    private val IN_N = Regex("\\bin (\\d{1,3}|an?|one|two|three|four|five|six|seven|eight|nine|ten) (days?|weeks?)\\b")
    private val NEXT_WEEK = Regex("\\bnext week\\b")
    private val WEEKEND = Regex("\\b(?:this |on the |at the )?weekend\\b")
    private val NEXT_WEEKDAY = Regex("\\b${ON}next ($WEEKDAY_WORD)\\b")
    private val WEEKDAY = Regex("\\b((?:on|this|by) )?($WEEKDAY_WORD)\\b")
    /** What may follow an unprefixed weekday: nothing, or only a time ("friday 5pm", "friday morning"). */
    private val WEEKDAY_TAIL = Regex(
        "\\s*(?:(?:at |by |@ ?)?\\d{1,2}(?:[:.]\\d{2})? ?(?:[ap]\\.?m\\b\\.?)?|(?:in the )?(?:morning|afternoon|evening)|(?:at )?(?:noon|midday))?[\\s.!]*",
    )
    /** Words that make the weekday the task's subject, not its day. */
    private val TOPIC_BEFORE = Regex("\\b(?:about|re|regarding|since|from|last|of)\\s+$")
    private val DAY_MONTH = Regex("\\b$ON(?:the )?(\\d{1,2})(?:st|nd|rd|th)? (?:of )?($MONTH_WORD)\\b$YEAR")
    private val MONTH_DAY = Regex("\\b$ON($MONTH_WORD) (\\d{1,2})(?:st|nd|rd|th)?\\b$YEAR")
    private val NUMERIC = Regex("\\b$ON(\\d{1,2})/(\\d{1,2})(?:/(\\d{4}|\\d{2}))?\\b")

    private const val AT = "(?:(?:at|by|@) ?)?"
    private val MERIDIEM = Regex("(?<![\\w:/])$AT(\\d{1,2})(?:[:.](\\d{2}))? ?([ap])\\.?m\\b\\.?")
    private val COLON = Regex("(?<![\\w:/])$AT(\\d{1,2}):(\\d{2})\\b(?! ?[ap]\\.?m\\b)")
    private val AT_HOUR = Regex("(?:\\bat|@) ?(\\d{1,2})\\b(?![:/.]\\d| ?(?:[ap]\\.?m\\b|days?|weeks?|%))")
    private val NOON = Regex("\\b(?:at )?(?:noon|midday)\\b")
    private val PART = Regex("\\b(?:in the|this) (morning|afternoon|evening)\\b")
    private val PART_AFTER_DAY = Regex("^\\s+(?:in the )?(morning|afternoon|evening)\\b")

    private val SPACES = Regex("\\s+")
    /** Commas or a lone "on"/"at"/"by" left just before a removed phrase. */
    private val BEFORE_SPAN = Regex("(?:\\s+(?:on|at|by))?[\\s,;:\\-]*$", RegexOption.IGNORE_CASE)
    private val AFTER_SPAN = Regex("^[\\s,;:\\-]+")
}
