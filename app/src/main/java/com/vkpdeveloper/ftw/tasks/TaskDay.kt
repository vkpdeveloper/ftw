package com.vkpdeveloper.ftw.tasks

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * ISO yyyy-MM-dd date arithmetic for tasks, in the device's local timezone.
 *
 * Tasks share the habits' 04:00 day boundary so a late-night session still
 * counts as "today" — see [com.vkpdeveloper.ftw.habits.HabitDay]. Kept
 * separate rather than reused so the two features can drift apart later.
 */
object TaskDay {

    const val ROLLOVER_HOUR = 4

    // SimpleDateFormat is not thread-safe, and task days are worked out on the
    // main thread and IO at once, so it is only used through the two functions below.
    private val isoFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
        timeZone = TimeZone.getDefault()
    }

    private fun format(date: Date): String = synchronized(isoFmt) { isoFmt.format(date) }

    private fun parse(date: String): Date? = synchronized(isoFmt) { isoFmt.parse(date) }

    /** ISO date for the task day containing [now]. */
    fun today(now: Long = System.currentTimeMillis()): String {
        val cal = Calendar.getInstance()
        cal.timeInMillis = now
        cal.add(Calendar.HOUR_OF_DAY, -ROLLOVER_HOUR)
        return format(cal.time)
    }

    fun isValid(date: String): Boolean = DATE_PATTERN.matches(date)

    private fun parseAtNoon(date: String): Calendar {
        val cal = Calendar.getInstance()
        cal.time = parse(date) ?: error("Invalid date: $date")
        cal.set(Calendar.HOUR_OF_DAY, 12)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal
    }

    fun addDays(date: String, n: Int): String {
        val cal = parseAtNoon(date)
        cal.add(Calendar.DAY_OF_YEAR, n)
        return format(cal.time)
    }

    /** [to] - [from] in whole days, robust to DST. */
    fun daysBetween(from: String, to: String): Int {
        val a = parseAtNoon(from).timeInMillis
        val b = parseAtNoon(to).timeInMillis
        return Math.round((b - a).toDouble() / 86_400_000.0).toInt()
    }

    private val DATE_PATTERN = Regex("""^\d{4}-\d{2}-\d{2}$""")
}
