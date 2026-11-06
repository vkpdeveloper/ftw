package com.vkpdeveloper.ftw.chatgpt.tools

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import android.text.format.DateFormat
import java.util.Calendar
import java.util.Locale
import org.json.JSONObject

internal sealed interface ClockRequest {
    val label: String?

    /** [days] are Calendar days (Sunday = 1) for a repeating alarm, empty for a one-off. */
    data class Alarm(
        val hour: Int,
        val minute: Int,
        override val label: String?,
        val days: List<Int> = emptyList(),
    ) : ClockRequest

    data class Timer(val seconds: Int, override val label: String?) : ClockRequest

    companion object {
        fun parse(
            name: String,
            args: JSONObject,
            now: Calendar = Calendar.getInstance(),
        ): ClockRequest =
            when (name) {
                "set_alarm" -> {
                    if (args.has("period")) {
                        // Only the assistant's own grammar sends days; chat's schema has none.
                        val keys = listOf("hour", "minute", "period", "label") + listOfNotNull("days".takeIf(args::has))
                        ToolInput.requireOnlyKeys(args, *keys.toTypedArray())
                    } else {
                        ToolInput.requireOnlyKeys(args, "hour", "minute", "label")
                    }
                    val days =
                        args.optJSONArray("days")?.let { array ->
                            (0 until array.length()).map { array.getInt(it) }
                        }.orEmpty()
                    if (days.any { it !in Calendar.SUNDAY..Calendar.SATURDAY })
                        throw ToolInputException("invalid_arguments", "Days run from 1 (Sunday) to 7.")
                    val hour = args.requiredInt("hour", 0, 23)
                    val minute = args.requiredInt("minute", 0, 59)
                    // Saved chat approvals from before period was added already contain 24-hour
                    // times.
                    val period =
                        if (args.has("period")) args.requiredString("period") else "24_hour"
                    Alarm(
                        resolveHour(hour, minute, period, now),
                        minute,
                        args.optionalString("label", 120),
                        days.distinct().sorted(),
                    )
                }
                "start_timer" -> {
                    ToolInput.requireOnlyKeys(args, "seconds", "label")
                    Timer(args.requiredInt("seconds", 1, 86400), args.optionalString("label", 120))
                }
                else -> throw ToolInputException("unknown_tool", "Unknown Clock action.")
            }

        private fun resolveHour(hour: Int, minute: Int, period: String, now: Calendar): Int {
            if (period == "24_hour") return hour
            if (period !in listOf("nearest", "am", "pm") || hour !in 1..12) {
                throw ToolInputException(
                    "invalid_arguments",
                    "Use a 1 to 12 hour with nearest, AM or PM.",
                )
            }
            val am = hour % 12
            if (period == "am") return am
            if (period == "pm") return am + 12
            fun nextOccurrence(candidate: Int): Long =
                (now.clone() as Calendar)
                    .apply {
                        set(Calendar.HOUR_OF_DAY, candidate)
                        set(Calendar.MINUTE, minute)
                        set(Calendar.SECOND, 0)
                        set(Calendar.MILLISECOND, 0)
                        if (!after(now)) add(Calendar.DAY_OF_MONTH, 1)
                    }
                    .timeInMillis
            return if (nextOccurrence(am) < nextOccurrence(am + 12)) am else am + 12
        }
    }
}

internal object ClockTools {
    fun execute(context: Context, name: String, args: JSONObject): JSONObject {
        val request = ClockRequest.parse(name, args)
        val intent =
            when (request) {
                is ClockRequest.Alarm ->
                    Intent(AlarmClock.ACTION_SET_ALARM)
                        .putExtra(AlarmClock.EXTRA_HOUR, request.hour)
                        .putExtra(AlarmClock.EXTRA_MINUTES, request.minute)
                        .apply {
                            if (request.days.isNotEmpty())
                                putExtra(AlarmClock.EXTRA_DAYS, ArrayList(request.days))
                        }
                is ClockRequest.Timer ->
                    Intent(AlarmClock.ACTION_SET_TIMER)
                        .putExtra(AlarmClock.EXTRA_LENGTH, request.seconds)
            }.apply {
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                request.label?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) }
                // Keep a Clock app's existing task in the background while its API handler runs.
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_MULTIPLE_TASK or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                )
            }
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            throw ToolInputException("clock_unavailable", "No Clock app can handle this request.")
        } catch (_: SecurityException) {
            throw ToolInputException("clock_denied", "Android did not allow this Clock request.")
        }
        // These intents have no portable completion callback; Clock confirms on its own screen.
        val message =
            when (request) {
                is ClockRequest.Alarm ->
                    "Alarm set for ${clockTime(request.hour, request.minute, DateFormat.is24HourFormat(context))}" +
                        "${alarmDay(request, Calendar.getInstance())}."
                is ClockRequest.Timer -> "Timer set for ${duration(request.seconds)}."
            }
        return JSONObject().put("status", "handed_off").put("message", message)
    }

    internal fun clockTime(hour: Int, minute: Int, twentyFour: Boolean): String =
        if (twentyFour) String.format(Locale.US, "%02d:%02d", hour, minute)
        else String.format(Locale.US, "%d:%02d %s", (hour + 11) % 12 + 1, minute, if (hour < 12) "AM" else "PM")

    /** " tomorrow", " on weekdays", " every day" or nothing for later today. */
    internal fun alarmDay(alarm: ClockRequest.Alarm, now: Calendar): String =
        when {
            alarm.days.size == 7 -> " every day"
            alarm.days == (Calendar.MONDAY..Calendar.FRIDAY).toList() -> " on weekdays"
            alarm.days.isNotEmpty() -> " on " + alarm.days.joinToString(", ") { DAY_NAMES[it - 1] }
            alarm.hour * 60 + alarm.minute <= now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE) -> " tomorrow"
            else -> ""
        }

    /** 300 is "5 minutes", 5400 is "1 hour 30 minutes"; zero parts are dropped. */
    internal fun duration(seconds: Int): String =
        listOf(seconds / 3600 to "hour", seconds % 3600 / 60 to "minute", seconds % 60 to "second")
            .filter { it.first > 0 }
            .joinToString(" ") { (n, unit) -> "$n $unit${if (n == 1) "" else "s"}" }

    private val DAY_NAMES = listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")
}
