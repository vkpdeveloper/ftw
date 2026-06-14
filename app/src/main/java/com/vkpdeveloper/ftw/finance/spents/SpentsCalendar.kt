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

    private fun dayFormatter(): SimpleDateFormat =
        SimpleDateFormat("EEE, MMM d", Locale.getDefault()).apply {
            timeZone = TimeZone.getDefault()
        }

    private fun monthFormatter(): SimpleDateFormat =
        SimpleDateFormat("MMMM yyyy", Locale.getDefault()).apply {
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

    // ── Period model ───────────────────────────────────────────────────────────

    /** Granularity the Spents panel is currently summarising. */
    enum class Period { DAY, WEEK, MONTH }

    /**
     * An inclusive day range plus a human label. [start] and [end] are
     * "yyyy-MM-dd" and feed the `day BETWEEN :start AND :end` cache queries.
     */
    data class PeriodRange(val start: String, val end: String, val label: String)

    /** The range containing today for the given [period]. */
    fun currentRange(period: Period): PeriodRange =
        rangeForAnchor(period, Calendar.getInstance())

    /** Shift a range by [steps] units of its [period] (negative = earlier). */
    fun shiftRange(period: Period, range: PeriodRange, steps: Int): PeriodRange {
        val anchor = parseToCalendar(range.start)
        when (period) {
            Period.DAY -> anchor.add(Calendar.DAY_OF_MONTH, steps)
            Period.WEEK -> anchor.add(Calendar.DAY_OF_MONTH, steps * 7)
            Period.MONTH -> anchor.add(Calendar.MONTH, steps)
        }
        return rangeForAnchor(period, anchor)
    }

    /** The range immediately before [range] — used for the "vs previous" delta. */
    fun previousRange(period: Period, range: PeriodRange): PeriodRange =
        shiftRange(period, range, -1)

    /** Short label for the previous period, e.g. "last week". */
    fun previousLabel(period: Period): String = when (period) {
        Period.DAY -> "yesterday"
        Period.WEEK -> "last week"
        Period.MONTH -> "last month"
    }

    private fun rangeForAnchor(period: Period, anchor: Calendar): PeriodRange {
        anchor.set(Calendar.HOUR_OF_DAY, 0)
        anchor.set(Calendar.MINUTE, 0)
        anchor.set(Calendar.SECOND, 0)
        anchor.set(Calendar.MILLISECOND, 0)
        return when (period) {
            Period.DAY -> {
                val day = isoFormatter().format(anchor.time)
                PeriodRange(day, day, dayFormatter().format(anchor.time))
            }
            Period.WEEK -> {
                val start = (anchor.clone() as Calendar).apply {
                    firstDayOfWeek = Calendar.MONDAY
                    set(Calendar.DAY_OF_WEEK, Calendar.MONDAY)
                }
                val end = (start.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, 6) }
                val fmt = rangeFormatter()
                PeriodRange(
                    isoFormatter().format(start.time),
                    isoFormatter().format(end.time),
                    "${fmt.format(start.time)} – ${fmt.format(end.time)}",
                )
            }
            Period.MONTH -> {
                val start = (anchor.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, 1) }
                val end = (start.clone() as Calendar).apply {
                    set(Calendar.DAY_OF_MONTH, getActualMaximum(Calendar.DAY_OF_MONTH))
                }
                PeriodRange(
                    isoFormatter().format(start.time),
                    isoFormatter().format(end.time),
                    monthFormatter().format(start.time),
                )
            }
        }
    }
}
