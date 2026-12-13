package com.vkpdeveloper.ftw.helper

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/** This week's deep work, as the Tasks view and Settings > Focus show it. Free of Android so it can be tested. */
object FocusWeek {

    /** When a session in `deep-work.json` started, or null when the time can't be read. */
    fun parse(iso: String): Long? = runCatching {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).parse(iso)?.time
    }.getOrNull()

    /** Midnight at the start of the week [now] falls in, by the phone's first day of the week. */
    fun weekStart(
        now: Long,
        zone: TimeZone = TimeZone.getDefault(),
        firstDayOfWeek: Int = Calendar.getInstance(zone).firstDayOfWeek,
    ): Long {
        val calendar = Calendar.getInstance(zone).apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val back = (calendar.get(Calendar.DAY_OF_WEEK) - firstDayOfWeek + 7) % 7
        calendar.add(Calendar.DAY_OF_MONTH, -back)
        return calendar.timeInMillis
    }

    /** Minutes of the sessions that started this week, up to [now]. */
    fun minutesThisWeek(
        sessions: List<DeepWorkSession>,
        now: Long,
        zone: TimeZone = TimeZone.getDefault(),
        firstDayOfWeek: Int = Calendar.getInstance(zone).firstDayOfWeek,
    ): Int {
        val start = weekStart(now, zone, firstDayOfWeek)
        return sessions
            .filter { session -> parse(session.startedAt)?.let { it in start..now } == true }
            .sumOf { it.totalMinutes.coerceAtLeast(0) }
    }

    /** "45 min", "2 h" or "3 h 20 min". */
    fun duration(minutes: Int): String {
        val hours = minutes / 60
        val rest = minutes % 60
        return when {
            hours == 0 -> "$rest min"
            rest == 0 -> "$hours h"
            else -> "$hours h $rest min"
        }
    }

    /** "3 h 20 min focused this week", or null when nothing was recorded. */
    fun line(minutes: Int): String? = if (minutes > 0) "${duration(minutes)} focused this week" else null
}
