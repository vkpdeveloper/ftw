package com.vkpdeveloper.ftw.calendar

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import android.provider.CalendarContract.Instances
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.data.Prefs

data class CalendarEvent(
    val title: String,
    val begin: Long,
    val end: Long,
    val allDay: Boolean,
    val location: String,
    val calendar: String,
    /** Marked free, or declined: shown, but never blocks time. */
    val free: Boolean,
)

/**
 * The phone's calendar (N06), read through CalendarContract so every synced
 * account (Google included) works with no extra sign-in. Reading needs
 * READ_CALENDAR, asked at first use; adding an event hands a prefilled screen
 * to the calendar app, so FTW never needs write access.
 */
class CalendarEvents(context: Context) {
    private val appContext = context.applicationContext

    fun hasAccess(): Boolean =
        PermissionStatus.isGranted(appContext, Prefs(appContext), PermissionStatus.Capability.CALENDAR)

    /** Event instances overlapping [from, to), recurring ones expanded, earliest first. */
    fun list(from: Long, to: Long, limit: Int = 100): List<CalendarEvent> {
        if (!hasAccess()) return emptyList()
        val uri = Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, from)
            ContentUris.appendId(it, to)
        }.build()
        val projection = arrayOf(
            Instances.TITLE,
            Instances.BEGIN,
            Instances.END,
            Instances.ALL_DAY,
            Instances.EVENT_LOCATION,
            Instances.CALENDAR_DISPLAY_NAME,
            Instances.AVAILABILITY,
            Instances.SELF_ATTENDEE_STATUS,
        )
        val events = mutableListOf<CalendarEvent>()
        appContext.contentResolver.query(uri, projection, "${Instances.VISIBLE} = 1", null, "${Instances.BEGIN} ASC")?.use { c ->
            while (c.moveToNext() && events.size < limit) {
                val allDay = c.getInt(3) == 1
                events += CalendarEvent(
                    title = c.getString(0).orEmpty().ifBlank { "(No title)" },
                    begin = c.getLong(1),
                    end = c.getLong(2),
                    allDay = allDay,
                    location = c.getString(4).orEmpty(),
                    calendar = c.getString(5).orEmpty(),
                    free = c.getInt(6) == Instances.AVAILABILITY_FREE ||
                        c.getInt(7) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED,
                )
            }
        }
        return events
    }

    companion object {
        /** The calendar app's new-event screen, filled in; the person saves it there. */
        fun insertIntent(title: String, begin: Long, end: Long, allDay: Boolean, location: String?): Intent =
            Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
                .putExtra(CalendarContract.Events.TITLE, title)
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
                .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, allDay)
                .apply { if (!location.isNullOrBlank()) putExtra(CalendarContract.Events.EVENT_LOCATION, location) }
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

/**
 * Open stretches of at least [durationMs] between [from] and [to], inside
 * waking hours ([dayStartMinute]..[dayEndMinute] local) each day. All-day
 * and free events never block; overlapping busy events merge.
 */
object FreeTime {
    fun slots(
        events: List<CalendarEvent>,
        from: Long,
        to: Long,
        durationMs: Long,
        zone: java.util.TimeZone = java.util.TimeZone.getDefault(),
        dayStartMinute: Int = 8 * 60,
        dayEndMinute: Int = 21 * 60,
        limit: Int = 12,
    ): List<Pair<Long, Long>> {
        val busy = events.filter { !it.allDay && !it.free && it.end > from && it.begin < to }
            .map { it.begin to it.end }
            .sortedBy { it.first }
        val result = mutableListOf<Pair<Long, Long>>()
        val day = java.util.Calendar.getInstance(zone).apply {
            timeInMillis = from
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        while (day.timeInMillis < to && result.size < limit) {
            val midnight = day.timeInMillis
            val open = maxOf(from, midnight + dayStartMinute * 60_000L)
            val close = minOf(to, midnight + dayEndMinute * 60_000L)
            var cursor = open
            for ((begin, end) in busy) {
                if (end <= cursor || begin >= close) continue
                if (begin - cursor >= durationMs) result += cursor to begin
                cursor = maxOf(cursor, end)
            }
            if (close - cursor >= durationMs) result += cursor to close
            day.add(java.util.Calendar.DAY_OF_MONTH, 1)
        }
        return result.take(limit)
    }
}
