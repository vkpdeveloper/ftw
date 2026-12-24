package com.vkpdeveloper.ftw.chatgpt.tools

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import android.text.format.DateFormat
import com.vkpdeveloper.ftw.link.LinkSystem
import java.util.Calendar
import org.json.JSONObject

internal sealed interface ClockRequest {
    val label: String?

    data class Alarm(val hour: Int, val minute: Int, override val label: String?) : ClockRequest

    data class Timer(val seconds: Int, override val label: String?) : ClockRequest

    companion object {
        const val MAX_ALARM_MINUTES = 24 * 60

        fun parse(
            name: String,
            args: JSONObject,
            now: Calendar = Calendar.getInstance(),
        ): ClockRequest =
            when (name) {
                "set_alarm" -> {
                    when {
                        args.has("in_minutes") ->
                            ToolInput.requireOnlyKeys(args, "hour", "minute", "period", "in_minutes", "label")
                        args.has("period") -> ToolInput.requireOnlyKeys(args, "hour", "minute", "period", "label")
                        else -> ToolInput.requireOnlyKeys(args, "hour", "minute", "label")
                    }
                    val label = args.optionalString("label", 120)
                    val inMinutes = args.optionalInt("in_minutes", 1, MAX_ALARM_MINUTES)
                    if (inMinutes != null) {
                        // "Alarm in 45 minutes": the phone adds the minutes, the model does no clock math.
                        val at = (now.clone() as Calendar).apply { add(Calendar.MINUTE, inMinutes) }
                        Alarm(at.get(Calendar.HOUR_OF_DAY), at.get(Calendar.MINUTE), label)
                    } else {
                        val hour = args.requiredInt("hour", 0, 23)
                        val minute = args.requiredInt("minute", 0, 59)
                        // Saved chat approvals from before period was added already contain 24-hour
                        // times.
                        val period =
                            if (args.has("period")) args.requiredString("period") else "24_hour"
                        Alarm(resolveHour(hour, minute, period, now), minute, label)
                    }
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
    fun execute(context: Context, name: String, args: JSONObject): JSONObject =
        handOff(context, ClockRequest.parse(name, args))

    /** Hands [request] to the Clock app without showing it. A computer's `clock.set` uses it too. */
    fun handOff(context: Context, request: ClockRequest): JSONObject {
        val intent =
            when (request) {
                is ClockRequest.Alarm ->
                    Intent(AlarmClock.ACTION_SET_ALARM)
                        .putExtra(AlarmClock.EXTRA_HOUR, request.hour)
                        .putExtra(AlarmClock.EXTRA_MINUTES, request.minute)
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
            throw ToolInputException("clock_unavailable", "There's no clock app here that can do that.")
        } catch (_: SecurityException) {
            throw ToolInputException("clock_denied", "Your clock app didn't let me do that.")
        }
        return JSONObject().put("status", "handed_off").put("message", words(context, request))
    }

    /** These intents have no portable completion callback, so this never says it is done. */
    fun words(context: Context, request: ClockRequest): String =
        when (request) {
            is ClockRequest.Alarm ->
                "Setting an alarm for ${LinkSystem.alarmText(request.hour, request.minute, DateFormat.is24HourFormat(context))}."
            is ClockRequest.Timer -> "Starting a timer for ${LinkSystem.durationText(request.seconds)}."
        }
}
