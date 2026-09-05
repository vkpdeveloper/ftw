package com.vkpdeveloper.ftw.chatgpt.tools

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import java.util.Locale
import org.json.JSONObject

internal sealed interface ClockRequest {
    val label: String?

    data class Alarm(val hour: Int, val minute: Int, override val label: String?) : ClockRequest

    data class Timer(val seconds: Int, override val label: String?) : ClockRequest

    companion object {
        fun parse(name: String, args: JSONObject): ClockRequest =
            when (name) {
                "set_alarm" -> {
                    ToolInput.requireOnlyKeys(args, "hour", "minute", "label")
                    Alarm(
                        args.requiredInt("hour", 0, 23),
                        args.requiredInt("minute", 0, 59),
                        args.optionalString("label", 120),
                    )
                }
                "start_timer" -> {
                    ToolInput.requireOnlyKeys(args, "seconds", "label")
                    Timer(args.requiredInt("seconds", 1, 86400), args.optionalString("label", 120))
                }
                else -> throw ToolInputException("unknown_tool", "Unknown Clock action.")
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
                is ClockRequest.Timer ->
                    Intent(AlarmClock.ACTION_SET_TIMER)
                        .putExtra(AlarmClock.EXTRA_LENGTH, request.seconds)
            }.apply {
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                request.label?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            throw ToolInputException("clock_unavailable", "No Clock app can handle this request.")
        } catch (_: SecurityException) {
            throw ToolInputException("clock_denied", "Android did not allow this Clock request.")
        }
        // These intents have no portable completion callback. Dispatch is not proof of creation.
        val message =
            when (request) {
                is ClockRequest.Alarm ->
                    "Sent ${String.format(Locale.getDefault(), "%02d:%02d", request.hour, request.minute)} alarm to Clock."
                is ClockRequest.Timer -> "Sent ${request.seconds}-second timer to Clock."
            }
        return JSONObject().put("status", "handed_off").put("message", message)
    }
}
