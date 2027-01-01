package com.vkpdeveloper.ftw.habits

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Pure date arithmetic on ISO yyyy-MM-dd strings, using the device's local
 * timezone. Strings sort lexically the same way they sort chronologically,
 * so we can compare them with the natural [String] ordering.
 *
 * The "habit day" boundary lives at 04:00 local — see [today]. Subtracting
 * four hours from the wall clock and reading the resulting calendar date
 * folds 00:00–03:59 onto the previous habit day for free.
 */
object HabitDay {

    const val ROLLOVER_HOUR = 4

    // SimpleDateFormat is not thread-safe, and habit days are worked out on
    // the main thread and IO at once, so each thread gets its own.
    private val isoFmtLocal = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue() = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = TimeZone.getDefault()
        }
    }
    private val isoFmt: SimpleDateFormat get() = isoFmtLocal.get()!!

    // 1583-01-01 to 9999-12-31 in days since 1970-01-01. Calendar switches to
    // Julian dates before 1583, and later years no longer fit yyyy.
    private const val FIRST_EPOCH_DAY = -141_349
    private const val LAST_EPOCH_DAY = 2_932_896

    /** ISO date for the "habit day" containing [now]. */
    fun today(now: Long = System.currentTimeMillis()): String {
        val cal = Calendar.getInstance()
        cal.timeInMillis = now
        cal.add(Calendar.HOUR_OF_DAY, -ROLLOVER_HOUR)
        return isoFmt.format(cal.time)
    }

    /** Wall-clock "now + days at 04:00" used by the daily worker scheduler. */
    fun nextRolloverAfter(now: Long = System.currentTimeMillis()): Long {
        val cal = Calendar.getInstance()
        cal.timeInMillis = now
        cal.set(Calendar.HOUR_OF_DAY, ROLLOVER_HOUR)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        if (cal.timeInMillis <= now) cal.add(Calendar.DAY_OF_YEAR, 1)
        return cal.timeInMillis
    }

    fun parseAtNoon(date: String): Calendar {
        val cal = Calendar.getInstance()
        cal.time = isoFmt.parse(date) ?: error("Invalid date: $date")
        cal.set(Calendar.HOUR_OF_DAY, 12)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal
    }

    /** [to] - [from] in whole days, robust to DST. */
    fun daysBetween(from: String, to: String): Int {
        val a = parseAtNoon(from).timeInMillis
        val b = parseAtNoon(to).timeInMillis
        return Math.round((b - a).toDouble() / 86_400_000.0).toInt()
    }

    fun addDays(date: String, n: Int): String {
        val day = epochDay(date)?.plus(n)
        if (day != null && day in FIRST_EPOCH_DAY..LAST_EPOCH_DAY) return isoDate(day)
        val cal = parseAtNoon(date)
        cal.add(Calendar.DAY_OF_YEAR, n)
        return isoFmt.format(cal.time)
    }

    /**
     * ISO weekday for [date]: 1=Mon, 2=Tue, …, 7=Sun. Matches the encoding
     * stored in [HabitDefinition.daysOfWeek].
     */
    fun isoWeekday(date: String): Int {
        epochDay(date)?.let { return isoWeekday(it) }
        val raw = parseAtNoon(date).get(Calendar.DAY_OF_WEEK)
        // Calendar: 1=Sun..7=Sat. ISO: 1=Mon..7=Sun.
        return if (raw == Calendar.SUNDAY) 7 else raw - 1
    }

    /** True iff [date] falls on one of the scheduled [days]. */
    fun isScheduled(date: String, days: Set<Int>): Boolean = isoWeekday(date) in days

    /**
     * First scheduled day on or after [date]. Returns [date] itself if it's
     * already scheduled. If [days] is empty (shouldn't happen — validation
     * prevents it) returns [date] unchanged to avoid an infinite loop.
     */
    fun firstScheduledOnOrAfter(date: String, days: Set<Int>): String {
        if (days.isEmpty()) return date
        var cur = date
        var hops = 0
        while (isoWeekday(cur) !in days && hops < 7) {
            cur = addDays(cur, 1)
            hops++
        }
        return cur
    }

    /**
     * Number of scheduled days in the half-open range `[from, to)`. Returns 0
     * when [to] <= [from] or [days] is empty.
     */
    fun scheduledDaysBetween(from: String, to: String, days: Set<Int>): Int {
        if (to <= from) return 0
        if (days.isEmpty()) return 0
        val start = epochDay(from)
        val end = epochDay(to)
        if (start != null && end != null) {
            val span = end - start
            return span / 7 * days.size + (0 until span % 7).count { isoWeekday(start + it) in days }
        }
        var count = 0
        var cur = from
        while (cur < to) {
            if (isoWeekday(cur) in days) count++
            cur = addDays(cur, 1)
        }
        return count
    }

    /** 1970-01-01 was a Thursday. */
    private fun isoWeekday(epochDay: Int): Int = (epochDay + 3).mod(7) + 1

    /**
     * Days since 1970-01-01, or null when [date] is not a real yyyy-MM-dd day.
     * Calendar still reads those its own lenient way. Plain integers because
     * tallies ask this for every check-in, and java.time needs API 26.
     */
    private fun epochDay(date: String): Int? {
        if (date.length != 10 || date[4] != '-' || date[7] != '-') return null
        val year = digits(date, 0, 4)
        val month = digits(date, 5, 7)
        val day = digits(date, 8, 10)
        if (year < 1583 || month !in 1..12 || day !in 1..daysInMonth(year, month)) return null
        // Years run March to February here, so a leap day comes last.
        val y = if (month <= 2) year - 1 else year
        val monthFromMarch = if (month <= 2) month + 9 else month - 3
        val dayOfYear = (153 * monthFromMarch + 2) / 5 + day - 1
        return y * 365 + y / 4 - y / 100 + y / 400 + dayOfYear - 719_468
    }

    /** Inverse of [epochDay]. */
    private fun isoDate(epochDay: Int): String {
        val shifted = epochDay + 719_468
        val era = shifted / 146_097
        val dayOfEra = shifted % 146_097
        val yearOfEra = (dayOfEra - dayOfEra / 1_460 + dayOfEra / 36_524 - dayOfEra / 146_096) / 365
        val dayOfYear = dayOfEra - (365 * yearOfEra + yearOfEra / 4 - yearOfEra / 100)
        val monthFromMarch = (5 * dayOfYear + 2) / 153
        val day = dayOfYear - (153 * monthFromMarch + 2) / 5 + 1
        val month = if (monthFromMarch < 10) monthFromMarch + 3 else monthFromMarch - 9
        val year = era * 400 + yearOfEra + if (month <= 2) 1 else 0
        return buildString(10) {
            append(year).append('-')
            if (month < 10) append('0')
            append(month).append('-')
            if (day < 10) append('0')
            append(day)
        }
    }

    private fun daysInMonth(year: Int, month: Int): Int = when (month) {
        2 -> if (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) 29 else 28
        4, 6, 9, 11 -> 30
        else -> 31
    }

    /** The number written in [text] from [from] until [until], or -1 when it is not all 0 to 9. */
    private fun digits(text: String, from: Int, until: Int): Int {
        var value = 0
        for (i in from until until) {
            val digit = text[i] - '0'
            if (digit !in 0..9) return -1
            value = value * 10 + digit
        }
        return value
    }
}

/**
 * What the home screen renders for one habit on one day.
 *
 * No streaks, no cycles: a habit is a running tally of "days you showed up"
 * against "days it was on the schedule". Missing a day costs that day and
 * nothing else — the counters never reset.
 */
data class HabitDisplayState(
    /** Scheduled days marked done since tracking began. Includes today when tapped. */
    val doneDays: Int,
    /** Scheduled days elapsed since tracking began, including today. */
    val elapsedDays: Int,
    val isDoneToday: Boolean,
    val canTapToday: Boolean,
)

/**
 * Turns a habit's stored check-ins into the two numbers home shows.
 *
 * Pure and read-only — unlike the old 21-day Rule-Z streak calculator there is
 * no derived cycle state, so nothing here needs persisting.
 *
 * Counting rules:
 *  - Tracking begins on the first day the habit was marked done — see
 *    [firstDoneDate]. Only days on or after that count, and only days matching
 *    [HabitDefinition.daysOfWeek] — off-days are invisible to both counters.
 *  - "done" means a TAPPED check-in. Legacy GRACED rows written by the old
 *    streak engine are not done days; they simply don't count.
 *  - "elapsed" includes today, so a fresh scheduled day reads `3/4` until it's
 *    tapped and `4/4` after.
 */
object HabitProgress {

    /**
     * The day the tally starts: the first day the habit was marked done, or
     * null when it never has been.
     *
     * [HabitsRepository.alignStartDates] writes this back to
     * [HabitDefinition.startDate], so the two normally agree. It's still
     * computed here rather than read from the definition because the rewrite
     * is lazy — a habit whose startDate predates its first real check-in must
     * read correctly on the very first render, before any realignment lands.
     */
    fun firstDoneDate(checkIns: List<HabitCheckInEntity>): String? =
        checkIns
            .filter { it.type == HabitCheckInEntity.TYPE_TAPPED }
            .minOfOrNull { it.date }

    fun evaluate(
        habit: HabitDefinition,
        checkIns: List<HabitCheckInEntity>,
        today: String,
    ): HabitDisplayState {
        val sched = habit.daysOfWeek
        val todayScheduled = HabitDay.isScheduled(today, sched)
        val isDoneToday = checkIns.any {
            it.date == today && it.type == HabitCheckInEntity.TYPE_TAPPED
        }
        val canTapToday = !isDoneToday && todayScheduled && today >= habit.startDate

        // Never marked done → the tally hasn't started. Today is still tappable
        // (that first tap is what starts it).
        val from = firstDoneDate(checkIns)
            ?: return HabitDisplayState(
                doneDays = 0,
                elapsedDays = 0,
                isDoneToday = false,
                canTapToday = canTapToday,
            )

        val elapsed = HabitDay.scheduledDaysBetween(from, today, sched) +
            (if (todayScheduled) 1 else 0)

        val done = checkIns.count { ci ->
            ci.type == HabitCheckInEntity.TYPE_TAPPED &&
                ci.date >= from &&
                ci.date <= today &&
                HabitDay.isScheduled(ci.date, sched)
        }

        return HabitDisplayState(
            doneDays = done,
            elapsedDays = elapsed,
            isDoneToday = isDoneToday,
            canTapToday = canTapToday,
        )
    }
}

/** How one calendar day reads for a habit in the dot strips and calendars. */
enum class HabitDayStatus { DONE, MISSED, OFF, PENDING, NONE }

/**
 * Status of [day] for this habit, given the set of [tapped] dates and the
 * first of them ([firstDone]). Days before tracking began and future days are
 * [HabitDayStatus.NONE]: they were never owed, so they're neither missed nor off.
 */
fun HabitDefinition.statusOn(day: String, tapped: Set<String>, firstDone: String?, today: String): HabitDayStatus {
    val scheduled = HabitDay.isScheduled(day, daysOfWeek)
    return when {
        day in tapped -> HabitDayStatus.DONE
        day > today -> HabitDayStatus.NONE
        day == today && scheduled && today >= startDate -> HabitDayStatus.PENDING
        firstDone == null || day < firstDone -> HabitDayStatus.NONE
        !scheduled -> HabitDayStatus.OFF
        else -> HabitDayStatus.MISSED
    }
}
