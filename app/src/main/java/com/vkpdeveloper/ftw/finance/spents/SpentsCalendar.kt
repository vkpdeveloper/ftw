package com.vkpdeveloper.ftw.finance.spents

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Date helpers for the Spents UI.
 *
 * Weeks are Mon–Sun in the device's default time zone, matching the convention
 * used by [com.vkpdeveloper.ftw.finance.MoneyLogRepository].
 */
object SpentsCalendar {

    private fun isoFormatter(): SimpleDateFormat =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = TimeZone.getDefault()
        }

    private fun rangeFormatter(): SimpleDateFormat =
        SimpleDateFormat("MMM d", Locale.getDefault()).apply {
            timeZone = TimeZone.getDefault()
        }

    /** "yyyy-MM-dd" for today in the device time zone. */
    fun today(): String = isoFormatter().format(Date())

    /** First day of this month in "yyyy-MM-dd". */
    fun thisMonthStart(): String {
        val calendar = Calendar.getInstance().apply {
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return isoFormatter().format(calendar.time)
    }

    /** Last day of this month in "yyyy-MM-dd". */
    fun thisMonthEnd(): String {
        val calendar = Calendar.getInstance().apply {
            set(Calendar.DAY_OF_MONTH, getActualMaximum(Calendar.DAY_OF_MONTH))
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return isoFormatter().format(calendar.time)
    }

    /** Monday-of-this-week in "yyyy-MM-dd". */
    fun thisWeekStart(): String = weekStartOf(System.currentTimeMillis())

    /** Monday of the week containing [timestamp]. */
    fun weekStartOf(timestamp: Long): String {
        val calendar = Calendar.getInstance().apply {
            timeInMillis = timestamp
            firstDayOfWeek = Calendar.MONDAY
            set(Calendar.DAY_OF_WEEK, Calendar.MONDAY)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return isoFormatter().format(calendar.time)
    }

    /** Sunday matching the given Monday "yyyy-MM-dd". */
    fun weekEndOf(weekStart: String): String {
        val cal = parseToCalendar(weekStart)
        cal.add(Calendar.DAY_OF_MONTH, 6)
        return isoFormatter().format(cal.time)
    }

    /** Shift a Monday "yyyy-MM-dd" by [weeks] (positive or negative). */
    fun shiftWeek(weekStart: String, weeks: Int): String {
        val cal = parseToCalendar(weekStart)
        cal.add(Calendar.DAY_OF_MONTH, weeks * 7)
        return isoFormatter().format(cal.time)
    }

    /** Human range like "Apr 29 – May 5" given a Monday "yyyy-MM-dd". */
    fun formatRange(weekStart: String): String {
        val startCal = parseToCalendar(weekStart)
        val endCal = (startCal.clone() as Calendar).apply {
            add(Calendar.DAY_OF_MONTH, 6)
        }
        val fmt = rangeFormatter()
        return "${fmt.format(startCal.time)} – ${fmt.format(endCal.time)}"
    }

    private fun parseToCalendar(isoDate: String): Calendar {
        val parsed = isoFormatter().parse(isoDate)
            ?: error("Could not parse $isoDate as yyyy-MM-dd")
        return Calendar.getInstance().apply {
            timeInMillis = parsed.time
        }
    }
}
