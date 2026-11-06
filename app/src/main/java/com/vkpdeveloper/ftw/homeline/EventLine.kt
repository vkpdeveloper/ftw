package com.vkpdeveloper.ftw.homeline

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** A calendar event as the home line and briefs need it. */
data class CalEvent(
    val id: Long,
    val title: String,
    val begin: Long,
    val end: Long,
    val location: String?,
    val description: String?,
)

/** Calendar instances, read only when the user turned on the event line and allowed calendar access. */
object CalendarReader {
    fun granted(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun between(context: Context, from: Long, to: Long): List<CalEvent> {
        if (!granted(context)) return emptyList()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, from)
            ContentUris.appendId(it, to)
        }.build()
        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.SELF_ATTENDEE_STATUS,
        )
        val events = mutableListOf<CalEvent>()
        runCatching {
            context.contentResolver.query(uri, projection, null, null, "${CalendarContract.Instances.BEGIN} ASC")?.use { c ->
                while (c.moveToNext()) {
                    if (c.getInt(6) == 1) continue
                    if (c.getInt(7) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue
                    val title = c.getString(1)?.trim().orEmpty().ifBlank { "Event" }
                    events += CalEvent(c.getLong(0), title, c.getLong(2), c.getLong(3), c.getString(4)?.trim()?.ifBlank { null }, c.getString(5))
                }
            }
        }
        return events
    }

    fun today(context: Context, now: Long): List<CalEvent> {
        val end = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 23)
            set(Calendar.MINUTE, 59)
        }.timeInMillis
        return between(context, now, end).filter { it.begin >= now }
    }
}

object EventRules {
    private const val MINUTE = 60_000L
    const val AHEAD_MIN = 60
    private const val STARTED_GRACE_MIN = 10
    private val MEETING = Regex("""https://(?:[\w-]+\.)?(?:meet\.google\.com|zoom\.us|teams\.microsoft\.com|teams\.live\.com|webex\.com|whereby\.com)/\S+""")

    /** The next event worth a line: starting within the hour, or started a few minutes ago. */
    fun item(events: List<CalEvent>, now: Long): HomeLineItem? {
        val next = events
            .filter { it.begin <= now + AHEAD_MIN * MINUTE && it.begin >= now - STARTED_GRACE_MIN * MINUTE && it.end > now }
            .minByOrNull { it.begin } ?: return null
        val minutes = ((next.begin - now + MINUTE - 1) / MINUTE).toInt()
        val link = meetingLink(next)
        val place = next.location?.takeUnless { link != null && it.startsWith("http") }
        val text = buildString {
            append(next.title)
            append(if (minutes <= 0) " now" else " in ${minutes} min")
            place?.let { append(", ").append(it) }
        }
        val tap = when {
            link != null -> HomeLineTap.Uri(link)
            place != null -> HomeLineTap.Uri("geo:0,0?q=" + Uri.encode(place))
            else -> HomeLineTap.Uri(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, next.id).toString())
        }
        return HomeLineItem(
            id = "event:${next.id}:${next.begin}",
            kind = HomeLineKind.EVENT,
            text = text,
            priority = if (minutes <= 15) 75 else 55,
            expiresAt = next.begin + STARTED_GRACE_MIN * MINUTE,
            tap = tap,
        )
    }

    fun meetingLink(event: CalEvent): String? =
        listOfNotNull(event.location, event.description).firstNotNullOfOrNull { MEETING.find(it)?.value?.trimEnd('.', ',', ')', '>') }

    /** "10:30 Standup, 2 pm Dentist" for the morning brief. */
    fun dayLine(events: List<CalEvent>): String? {
        if (events.isEmpty()) return null
        val shown = events.take(3).joinToString(", ") { "${clock(it.begin)} ${it.title}" }
        val more = events.size - 3
        return "Today: $shown" + if (more > 0) " and $more more" else ""
    }

    fun clock(at: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = at }
        val pattern = if (c.get(Calendar.MINUTE) == 0) "h a" else "h:mm a"
        return SimpleDateFormat(pattern, Locale.US).format(Date(at)).lowercase(Locale.US)
    }
}

object EventLine : KindSource {
    override val kind = HomeLineKind.EVENT

    override suspend fun items(context: Context, now: Long): List<HomeLineItem> =
        listOfNotNull(EventRules.item(CalendarReader.between(context, now - 15 * 60_000L, now + EventRules.AHEAD_MIN * 60_000L), now))
}
