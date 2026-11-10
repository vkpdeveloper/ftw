package com.vkpdeveloper.ftw.homeline

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Instances
import android.text.format.DateFormat
import java.util.Date

/**
 * The next timed event from the phone's calendars. There is no honest way to
 * know travel time without a maps service, so the line never says "Leave by":
 * it says when ("at 6:00", "in 40 min", "now").
 */
object NextEvent {
    /** How far ahead an event shows, and how long after it starts it stays. */
    const val AHEAD_MS = 6 * 60 * 60_000L
    const val AFTER_START_MS = 10 * 60_000L

    data class Candidate(
        val eventId: Long,
        val title: String,
        val begin: Long,
        val end: Long,
        val allDay: Boolean,
        val declined: Boolean,
        val canceled: Boolean,
        val location: String,
    )

    /** The event home shows at [now], or null. */
    fun pick(candidates: List<Candidate>, now: Long): EventLine? = candidates
        .filter {
            !it.allDay && !it.declined && !it.canceled && it.title.isNotBlank() &&
                it.end > now && it.begin >= now - AFTER_START_MS && it.begin <= now + AHEAD_MS
        }
        .minByOrNull { it.begin }
        ?.let { EventLine(it.eventId, it.title.trim(), it.begin, it.end, it.location.trim()) }

    /** How often home reads the calendar while it is in front; an event added elsewhere shows within this. */
    const val REQUERY_MS = 5 * 60_000L

    /** Whether [line], picked earlier, still belongs on home at [now]: [pick]'s window, kept between reads. */
    fun stillShown(line: EventLine, now: Long): Boolean =
        line.end > now && line.begin >= now - AFTER_START_MS

    /** When to read the calendar again: after [REQUERY_MS], or as soon as [shown] leaves home. */
    fun requeryIn(shown: EventLine?, now: Long): Long {
        shown ?: return REQUERY_MS
        val leaves = minOf(shown.end, shown.begin + AFTER_START_MS) - now
        return leaves.coerceIn(1_000L, REQUERY_MS)
    }

    /** "now", "in 40 min" or "at 6:00", from [time] which formats a clock time the phone's way. */
    fun whenText(begin: Long, now: Long, time: (Long) -> String): String {
        val minutes = (begin - now + 59_999) / 60_000
        return when {
            minutes <= 0 -> "now"
            minutes < 60 -> "in $minutes min"
            else -> "at ${time(begin)}"
        }
    }

    fun whenText(context: Context, begin: Long, now: Long): String =
        whenText(begin, now) { DateFormat.getTimeFormat(context).format(Date(it)) }

    fun query(context: Context, now: Long): EventLine? {
        if (context.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) return null
        val uri = Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, now - AFTER_START_MS)
            ContentUris.appendId(it, now + AHEAD_MS)
        }.build()
        val projection = arrayOf(
            Instances.EVENT_ID,
            Instances.TITLE,
            Instances.BEGIN,
            Instances.END,
            Instances.ALL_DAY,
            Instances.SELF_ATTENDEE_STATUS,
            Instances.STATUS,
            Instances.EVENT_LOCATION,
        )
        val candidates = runCatching {
            context.contentResolver.query(uri, projection, "${Instances.VISIBLE} = 1", null, "${Instances.BEGIN} ASC")?.use { c ->
                buildList {
                    while (c.moveToNext()) {
                        add(
                            Candidate(
                                eventId = c.getLong(0),
                                title = c.getString(1).orEmpty(),
                                begin = c.getLong(2),
                                end = c.getLong(3),
                                allDay = c.getInt(4) != 0,
                                declined = c.getInt(5) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED,
                                canceled = c.getInt(6) == CalendarContract.Events.STATUS_CANCELED,
                                location = c.getString(7).orEmpty(),
                            ),
                        )
                    }
                }
            }
        }.getOrNull().orEmpty()
        return pick(candidates, now)
    }

    fun openIntent(line: EventLine): Intent =
        Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, line.eventId))
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, line.begin)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, line.end)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun directionsIntent(line: EventLine): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(line.location)))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
