package com.vkpdeveloper.ftw.calendar

import android.content.Context
import com.vkpdeveloper.ftw.ai.AiPermissionAsk
import com.vkpdeveloper.ftw.chatgpt.tools.ToolInputException
import com.vkpdeveloper.ftw.chatgpt.tools.optionalString
import com.vkpdeveloper.ftw.chatgpt.tools.requiredBoolean
import com.vkpdeveloper.ftw.chatgpt.tools.requiredInt
import com.vkpdeveloper.ftw.chatgpt.tools.requiredString
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/** Calendar tools for chat and the assistant (N06). Risk levels live in AiTools. */
class CalendarTools(context: Context) {
    private val appContext = context.applicationContext
    private val events = CalendarEvents(appContext)

    suspend fun execute(name: String, args: JSONObject): JSONObject = when (name) {
        "list_events" -> listEvents(args)
        "find_free_time" -> findFreeTime(args)
        "create_event" -> createEvent(args)
        else -> throw ToolInputException("unknown_tool", "This tool is not available.")
    }

    private fun listEvents(args: JSONObject): JSONObject {
        requireAccess()
        val (from, to) = range(args)
        return JSONObject().put("events", JSONArray().apply {
            events.list(from, to).forEach { put(it.toJson()) }
        })
    }

    private fun findFreeTime(args: JSONObject): JSONObject {
        requireAccess()
        val (from, to) = range(args)
        val minutes = args.requiredInt("duration_minutes", 5, 12 * 60)
        val slots = FreeTime.slots(events.list(from, to, limit = 500), from, to, minutes * 60_000L)
        return JSONObject()
            .put("waking_hours", "08:00-21:00")
            .put("free", JSONArray().apply {
                slots.forEach { (start, end) -> put(JSONObject().put("start", format(start)).put("end", format(end))) }
            })
    }

    private suspend fun createEvent(args: JSONObject): JSONObject {
        val title = args.requiredString("title", MAX_TITLE)
        val allDay = args.requiredBoolean("all_day")
        val start = parse(args.requiredString("start", 16), endOfDay = false)
        val end = args.optionalString("end", 16)?.let { parse(it, endOfDay = allDay) }
            ?: if (allDay) start + DAY else start + HOUR
        if (end <= start) throw ToolInputException("invalid_date_range", "The end must be after the start.")
        val intent = CalendarEvents.insertIntent(title, start, end, allDay, args.optionalString("location", 120))
        withContext(Dispatchers.Main) {
            runCatching { appContext.startActivity(intent) }
                .getOrElse { throw ToolInputException("no_calendar_app", "There's no calendar app on this phone.") }
        }
        return JSONObject()
            .put("opened", "calendar app")
            .put("note", "The calendar app shows the event filled in; it's added once the person saves it there.")
    }

    // Reading the calendar is asked for the first time a calendar tool runs.
    private fun requireAccess() {
        if (events.hasAccess()) return
        AiPermissionAsk.ask(PermissionStatus.Capability.CALENDAR, WHY)
        throw ToolInputException(
            "calendar_access_needed",
            "Calendar access isn't allowed yet. FTW is asking the person now; ask them to try again after allowing it.",
        )
    }

    private fun range(args: JSONObject): Pair<Long, Long> {
        val from = parse(args.requiredString("from", 16), endOfDay = false)
        val to = parse(args.requiredString("to", 16), endOfDay = true)
        if (to <= from) throw ToolInputException("invalid_date_range", "to must be after from.")
        if (to - from > MAX_RANGE_DAYS * DAY) throw ToolInputException("date_range_too_large", "Ranges are limited to $MAX_RANGE_DAYS days.")
        return from to to
    }

    private fun CalendarEvent.toJson() = JSONObject()
        .put("title", title.take(MAX_TITLE))
        .put("start", if (allDay) day(begin) else format(begin))
        .put("end", if (allDay) day(end - 1) else format(end))
        .put("all_day", allDay)
        .put("busy", !free)
        .apply {
            if (location.isNotBlank()) put("location", location.take(120))
            if (calendar.isNotBlank()) put("calendar", calendar.take(60))
        }

    companion object {
        const val WHY = "FTW reads your calendar to plan your day. Nothing leaves the phone unless you ask AI about it."
        val NAMES = setOf("list_events", "find_free_time", "create_event")
        private const val MAX_TITLE = 120
        private const val MAX_RANGE_DAYS = 31
        private const val HOUR = 60 * 60_000L
        private const val DAY = 24 * HOUR

        private val dateTime = Regex("""^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}$""")
        private val dateOnly = Regex("""^\d{4}-\d{2}-\d{2}$""")

        /**
         * "YYYY-MM-DD" or "YYYY-MM-DDTHH:MM", local time. A bare date as an end
         * means the end of that day.
         */
        fun parse(value: String, endOfDay: Boolean): Long {
            val pattern = when {
                dateTime.matches(value) -> "yyyy-MM-dd'T'HH:mm"
                dateOnly.matches(value) -> "yyyy-MM-dd"
                else -> throw ToolInputException("invalid_date", "Use YYYY-MM-DD or YYYY-MM-DDTHH:MM.")
            }
            val parsed = runCatching { SimpleDateFormat(pattern, Locale.US).apply { isLenient = false }.parse(value) }
                .getOrNull() ?: throw ToolInputException("invalid_date", "Invalid date: $value")
            return Calendar.getInstance().apply {
                time = parsed
                if (endOfDay && pattern == "yyyy-MM-dd") add(Calendar.DAY_OF_MONTH, 1)
            }.timeInMillis
        }

        fun format(millis: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US).format(millis)

        private fun day(millis: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(millis)
    }
}
