package com.vkpdeveloper.ftw.habits

import java.util.Calendar
import java.util.Locale

/**
 * Reads a habit typed as one line, like `read 20 pages weekdays by 9pm ask`.
 *
 * Fixed rules on the phone, nothing is sent anywhere: a few known phrases set
 * the schedule, the reminder, the start day and the note question, and every
 * other word is the name. Text in quotes is always name, which is how a name
 * can hold a word the rules would otherwise take (`"sunday reset" every sun`).
 */
object HabitLine {

    data class Parsed(
        /** Unrecognised words in order, quotes unwrapped. Blank when none. */
        val name: String,
        /** ISO weekdays (1=Mon..7=Sun). Every day when none were typed; empty if `except` removed them all. */
        val days: Set<Int>,
        /** HH:mm, or null when no reminder was typed. */
        val doneBy: String?,
        /** yyyy-MM-dd, or null for today. */
        val startDate: String?,
        val ask: Boolean,
        /** Character ranges of the recognised phrases, for highlighting. */
        val rules: List<IntRange>,
        /** Character ranges of quoted text, quotes included. */
        val quotes: List<IntRange>,
    )

    fun parse(text: String, today: String): Parsed {
        val items = tokenize(text)
        val rules = ArrayList<IntRange>()
        // Index of each item that a rule consumed.
        val used = BooleanArray(items.size)
        var days: Set<Int>? = null
        var except: Set<Int> = emptySet()
        var doneBy: String? = null
        var start: String? = null
        val askAt = ArrayList<Int>()

        fun take(from: Int, count: Int) {
            for (k in from until from + count) used[k] = true
            rules += items[from].start..items[from + count - 1].end
        }

        var i = 0
        while (i < items.size) {
            val w = items[i].word
            if (w == null) {
                i++
                continue
            }
            if (w == "ask") {
                askAt += i
                i++
                continue
            }
            if (w == "except") {
                val (n, set) = dayExpression(items, i + 1, allowEvery = false)
                if (n > 0) {
                    except = except + set
                    take(i, n + 1)
                    i += n + 1
                    continue
                }
            }
            if (w == "by" || w == "before") {
                val (n, time) = time(items, i + 1)
                if (time != null) {
                    doneBy = time
                    take(i, n + 1)
                    i += n + 1
                    continue
                }
            }
            if (w == "from" || w == "starting" || w == "start" || w == "starts") {
                val (n, date) = date(items, i + 1, today)
                if (date != null) {
                    start = date
                    take(i, n + 1)
                    i += n + 1
                    continue
                }
            }
            val (n, set) = dayExpression(items, i, allowEvery = true)
            if (n > 0) {
                days = (days ?: emptySet()) + set
                take(i, n)
                i += n
                continue
            }
            i++
        }

        // "ask" is only the note question in the tail of the line; with name
        // words after it, it's part of the name ("ask mom how she is").
        var ask = false
        for (at in askAt) {
            val nameAfter = (at + 1 until items.size).any { !used[it] && items[it].word != "ask" }
            if (!nameAfter) {
                ask = true
                used[at] = true
                rules += items[at].start..items[at].end
            }
        }

        val name = items.indices
            .filter { !used[it] }
            .joinToString(" ") { items[it].nameText }
            .replace(Regex("\\s+"), " ")
            .trim()

        return Parsed(
            name = name,
            days = (days ?: HabitDefinition.ALL_DAYS) - except,
            doneBy = doneBy,
            startDate = start?.takeIf { it != today },
            ask = ask,
            rules = rules.sortedBy { it.first },
            quotes = items.filter { it.word == null }.map { it.start..it.end },
        )
    }

    // ---------------------------------------------------------------- tokens

    /**
     * A word (lowercased, for matching) or a quoted run (word = null). [start]
     * and [end] are inclusive offsets into the original text.
     */
    private class Item(val word: String?, val nameText: String, val start: Int, val end: Int)

    private val OPEN_QUOTES = setOf('"', '“', '”')

    private fun tokenize(text: String): List<Item> {
        val out = ArrayList<Item>()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c.isWhitespace() || c == ',' -> i++
                c in OPEN_QUOTES -> {
                    // Unclosed quotes run to the end, so the name grows as it's typed.
                    var j = i + 1
                    while (j < text.length && text[j] !in OPEN_QUOTES) j++
                    val inner = text.substring(i + 1, minOf(j, text.length))
                    val end = if (j < text.length) j else text.length - 1
                    out += Item(null, inner.trim(), i, end)
                    i = j + 1
                }
                else -> {
                    var j = i
                    while (j < text.length && !text[j].isWhitespace() && text[j] != ',' && text[j] !in OPEN_QUOTES) j++
                    val raw = text.substring(i, j)
                    out += Item(raw.lowercase(Locale.US), raw, i, j - 1)
                    i = j
                }
            }
        }
        return out
    }

    // ---------------------------------------------------------------- days

    private val DAY_NAMES: Map<String, Int> = buildMap {
        fun add(day: Int, vararg names: String) = names.forEach { put(it, day) }
        add(1, "mon", "monday", "mondays")
        add(2, "tue", "tues", "tuesday", "tuesdays")
        add(3, "wed", "weds", "wednesday", "wednesdays")
        add(4, "thu", "thur", "thurs", "thursday", "thursdays")
        add(5, "fri", "friday", "fridays")
        add(6, "sat", "saturday", "saturdays")
        add(7, "sun", "sunday", "sundays")
    }

    private val WEEKDAYS = setOf(1, 2, 3, 4, 5)
    private val WEEKENDS = setOf(6, 7)

    /** One day, or a range like `mon-fri`. */
    private fun dayWord(w: String): Set<Int>? {
        DAY_NAMES[w]?.let { return setOf(it) }
        val dash = w.indexOf('-')
        if (dash > 0) {
            val a = DAY_NAMES[w.substring(0, dash)] ?: return null
            val b = DAY_NAMES[w.substring(dash + 1)] ?: return null
            return if (a <= b) (a..b).toSet() else ((a..7) + (1..b)).toSet()
        }
        return when (w) {
            "weekday", "weekdays" -> WEEKDAYS
            "weekend", "weekends" -> WEEKENDS
            else -> null
        }
    }

    /**
     * Days starting at [from]: `daily`, `every day`, `weekdays`, or a list of
     * day names joined by spaces, commas, `and` or `&`, optionally after
     * `every` / `on`. Returns how many items it used (0 = no match).
     */
    private fun dayExpression(items: List<Item>, from: Int, allowEvery: Boolean): Pair<Int, Set<Int>> {
        fun word(k: Int) = items.getOrNull(k)?.word
        val first = word(from) ?: return 0 to emptySet()
        if (allowEvery && (first == "daily" || first == "everyday")) return 1 to HabitDefinition.ALL_DAYS
        var k = from
        if (allowEvery && (first == "every" || first == "on" || first == "each")) {
            if (first != "on" && word(from + 1) == "day") return 2 to HabitDefinition.ALL_DAYS
            k++
        }
        val set = HashSet<Int>()
        var lastDay = -1
        while (true) {
            val w = word(k) ?: break
            val d = dayWord(w)
            if (d != null) {
                set += d
                lastDay = k
                k++
                continue
            }
            // A joiner only counts when a day follows it.
            if ((w == "and" || w == "&") && word(k + 1)?.let(::dayWord) != null) {
                k++
                continue
            }
            break
        }
        if (lastDay < 0) return 0 to emptySet()
        return (lastDay - from + 1) to set
    }

    // ---------------------------------------------------------------- time

    private val TIME = Regex("""^(\d{1,2})(?:[:.](\d{2}))?(am|pm|a|p)?$""")

    /**
     * `9pm`, `9 pm`, `9:30pm`, `21:30`, `noon`. A bare hour without am/pm is
     * left alone: `by 9` could be either, and half-typed `by 9` shouldn't
     * guess while the user is still typing `pm`.
     */
    private fun time(items: List<Item>, from: Int): Pair<Int, String?> {
        val w = items.getOrNull(from)?.word ?: return 0 to null
        if (w == "noon") return 1 to "12:00"
        val m = TIME.matchEntire(w) ?: return 0 to null
        var hour = m.groupValues[1].toInt()
        val minute = m.groupValues[2].ifEmpty { "0" }.toInt()
        var suffix = m.groupValues[3]
        var used = 1
        if (suffix.isEmpty()) {
            val next = items.getOrNull(from + 1)?.word?.replace(".", "")
            if (next == "am" || next == "pm") {
                suffix = next
                used = 2
            }
        }
        if (minute > 59) return 0 to null
        if (suffix.isEmpty()) {
            if (m.groupValues[2].isEmpty() || hour > 23) return 0 to null
        } else {
            if (hour !in 1..12) return 0 to null
            hour %= 12
            if (suffix.startsWith("p")) hour += 12
        }
        return used to "%02d:%02d".format(Locale.US, hour, minute)
    }

    // ---------------------------------------------------------------- date

    private val MONTHS: Map<String, Int> = buildMap {
        listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
            .forEachIndexed { i, m -> put(m, i + 1) }
        listOf("january", "february", "march", "april", "june", "july", "august", "september", "october", "november", "december")
            .forEach { put(it, getValue(it.take(3))) }
        put("sept", 9)
    }

    private val DAY_NUMBER = Regex("""^(\d{1,2})(st|nd|rd|th)?$""")

    /**
     * `today`, `tomorrow`, a weekday (the next one after today), `3 nov` or
     * `nov 3`. A day-month already past this year means next year: a habit
     * never starts in the past.
     */
    private fun date(items: List<Item>, from: Int, today: String): Pair<Int, String?> {
        val w = items.getOrNull(from)?.word ?: return 0 to null
        when (w) {
            "today" -> return 1 to today
            "tomorrow", "tmrw", "tmr" -> return 1 to HabitDay.addDays(today, 1)
        }
        DAY_NAMES[w]?.let { target ->
            val ahead = (target - HabitDay.isoWeekday(today) + 7) % 7
            return 1 to HabitDay.addDays(today, if (ahead == 0) 7 else ahead)
        }
        val next = items.getOrNull(from + 1)?.word
        val dayFirst = DAY_NUMBER.matchEntire(w)
        if (dayFirst != null && next != null) {
            val month = MONTHS[next] ?: return 0 to null
            return dayMonth(dayFirst.groupValues[1].toInt(), month, today)?.let { 2 to it } ?: (0 to null)
        }
        val month = MONTHS[w]
        val monthFirst = next?.let { DAY_NUMBER.matchEntire(it) }
        if (month != null && monthFirst != null) {
            return dayMonth(monthFirst.groupValues[1].toInt(), month, today)?.let { 2 to it } ?: (0 to null)
        }
        return 0 to null
    }

    private fun dayMonth(day: Int, month: Int, today: String): String? {
        var year = today.take(4).toInt()
        repeat(2) {
            val first = HabitDay.parseAtNoon("%04d-%02d-01".format(Locale.US, year, month))
            if (day in 1..first.getActualMaximum(Calendar.DAY_OF_MONTH)) {
                val iso = "%04d-%02d-%02d".format(Locale.US, year, month, day)
                if (iso >= today) return iso
            } else if (it == 0 && !(month == 2 && day == 29)) {
                return null
            }
            year++
        }
        // 29 Feb: the next leap year may be further out; not worth chasing.
        return null
    }

    // ---------------------------------------------------------------- labels

    private val SHORT_DAYS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
    private val LONG_DAYS = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
    private val SHORT_MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    /** "Every day", "Weekdays", "Every day but Sun", "Mon, Wed, Fri". */
    fun daysLabel(days: Set<Int>): String = when {
        days.size == 7 -> "Every day"
        days == WEEKDAYS -> "Weekdays"
        days == WEEKENDS -> "Weekends"
        days.size == 6 -> "Every day but ${SHORT_DAYS[(1..7).first { it !in days } - 1]}"
        else -> days.sorted().joinToString(", ") { SHORT_DAYS[it - 1] }
    }

    /** "21:30" to "9:30 pm". */
    fun timeLabel(hhmm: String): String {
        val (h, m) = hhmm.split(":").map { it.toInt() }
        val hour12 = if (h % 12 == 0) 12 else h % 12
        return "%d:%02d %s".format(Locale.US, hour12, m, if (h < 12) "am" else "pm")
    }

    /** "Today", "Tomorrow, 2 Nov", "Tue, 10 Nov". */
    fun startLabel(date: String?, today: String): String {
        if (date == null || date == today) return "Today"
        val prefix = if (date == HabitDay.addDays(today, 1)) "Tomorrow" else SHORT_DAYS[HabitDay.isoWeekday(date) - 1]
        return "$prefix, ${dayMonthLabel(date)}"
    }

    /** "3 Nov". */
    fun dayMonthLabel(date: String): String =
        "${date.substring(8).toInt()} ${SHORT_MONTHS[date.substring(5, 7).toInt() - 1]}"

    /** "Monday" for a date, used for recent notes. */
    fun weekdayName(date: String): String = LONG_DAYS[HabitDay.isoWeekday(date) - 1]
}
