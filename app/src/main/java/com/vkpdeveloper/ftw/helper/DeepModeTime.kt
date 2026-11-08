package com.vkpdeveloper.ftw.helper

import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs

/** The clock math of a deep mode session, kept free of Android so it can be tested. */
object DeepModeTime {

    /** The lengths a session can have, in minutes. */
    val LENGTHS = listOf(25, 50, 90)
    const val DEFAULT_MINUTES = 25

    /** What "10 more minutes" adds once time is up. */
    const val EXTRA_MINUTES = 10

    const val MINUTE_MS = 60_000L

    fun endsAt(startedAt: Long, minutes: Int): Long = startedAt + minutes * MINUTE_MS

    fun isDue(endsAt: Long, now: Long): Boolean = endsAt in 1..now

    /**
     * End time for a session started before sessions had a length: the
     * shortest length from its start, but never sooner than 10 minutes from
     * now, so an update never cuts someone off mid-thought.
     */
    fun legacyEndsAt(startedAt: Long, now: Long): Long =
        maxOf(endsAt(startedAt, DEFAULT_MINUTES), now + EXTRA_MINUTES * MINUTE_MS)

    /** The nearest allowed length; none given means the default. */
    fun length(requested: Int?): Int =
        if (requested == null) DEFAULT_MINUTES else LENGTHS.minBy { abs(it - requested) }

    /** Whole minutes left, rounded up, so the last minute reads "1 min left" until it ends. */
    fun minutesLeft(endsAt: Long, now: Long): Int {
        val left = endsAt - now
        return if (left <= 0L) 0 else ((left + MINUTE_MS - 1) / MINUTE_MS).toInt()
    }

    /** Time until [minutesLeft] next changes, or until the end. */
    fun millisToNextChange(endsAt: Long, now: Long): Long {
        val left = endsAt - now
        if (left <= 0L) return 0L
        val rest = left % MINUTE_MS
        return if (rest == 0L) MINUTE_MS else rest
    }

    fun minutesBetween(from: Long, to: Long): Int = ((to - from).coerceAtLeast(0L) / MINUTE_MS).toInt()

    /** "3:40 pm", or "15:40" on a 24-hour phone. */
    fun clock(millis: Long, is24Hour: Boolean, zone: TimeZone = TimeZone.getDefault()): String {
        val calendar = Calendar.getInstance(zone).apply { timeInMillis = millis }
        val hour = calendar.get(Calendar.HOUR_OF_DAY)
        val minute = calendar.get(Calendar.MINUTE)
        if (is24Hour) return "%02d:%02d".format(hour, minute)
        val hour12 = if (hour % 12 == 0) 12 else hour % 12
        return "%d:%02d %s".format(hour12, minute, if (hour < 12) "am" else "pm")
    }
}
