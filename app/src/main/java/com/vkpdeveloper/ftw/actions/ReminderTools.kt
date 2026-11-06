package com.vkpdeveloper.ftw.actions

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.text.format.DateFormat
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.chatgpt.tools.ToolInput
import com.vkpdeveloper.ftw.chatgpt.tools.ToolInputException
import com.vkpdeveloper.ftw.chatgpt.tools.ToolApprovalPolicy
import com.vkpdeveloper.ftw.chatgpt.tools.optionalString
import com.vkpdeveloper.ftw.chatgpt.tools.requiredString
import com.vkpdeveloper.ftw.reminders.Reminder
import com.vkpdeveloper.ftw.reminders.ReminderPlace
import com.vkpdeveloper.ftw.reminders.Reminders
import com.vkpdeveloper.ftw.tasks.TaskDay
import com.vkpdeveloper.ftw.tasks.TaskLineParser
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwToast
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import com.vkpdeveloper.ftw.tasks.TaskWhen
import com.vkpdeveloper.ftw.tasks.TasksRepository
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale

/** Reminders by time or place (N74, A44), as a task that carries its when. */
class ReminderTools(context: Context) {
    private val appContext = context.applicationContext

    suspend fun execute(name: String, args: JSONObject): JSONObject = when (name) {
        SET_REMINDER -> set(args)
        else -> throw ToolInputException("unknown_tool", "This tool is not available.")
    }

    private suspend fun set(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "text", "at", "place", "leaving")
        val text = args.requiredString("text", 200)
        val at = args.optionalString("at", 16)?.let(::parseLocal)
        val placeWord = args.optionalString("place", 40)
        if (at == null && placeWord == null) throw ToolInputException("missing_when", "Say a time or a place.")
        if (at != null && at < System.currentTimeMillis() - 60_000) throw ToolInputException("past_time", "That time has already passed.")
        val place = placeWord?.let { word ->
            val saved = Reminders.placeFor(appContext, word) ?: throw ToolInputException(
                "unknown_place",
                if (Reminders.places(appContext).isEmpty()) "Place reminders use places saved on a profile, with location on all the time. Add one in Settings, Profiles."
                else "No saved place called $word. Saved: ${Reminders.places(appContext).joinToString { it.label }}.",
            )
            ReminderPlace(saved.lat, saved.lng, saved.radius, saved.label, leaving = args.optBoolean("leaving", false))
        }
        val date = at?.let { SimpleDateFormat("yyyy-MM-dd", Locale.US).format(it) } ?: TaskDay.today()
        val time = at?.let { SimpleDateFormat("HH:mm", Locale.US).format(it) }
        val task = runCatching { TasksRepository(appContext).add(text, date, time) }.getOrNull()
        if (task != null) TasksRepository.notifyChanged()
        val reminder = Reminders.add(
            appContext,
            Reminder(title = text, at = at, place = place, taskId = task?.id, taskDate = date),
        )
        val whenText = place?.phrase?.replaceFirstChar { it.lowercase() }
            ?: "around " + whenPhrase(TaskWhen.label(date, time, DateFormat.is24HourFormat(appContext)))
        return JSONObject()
            .put("reminder_id", reminder.id)
            .put("task_id", task?.id ?: JSONObject.NULL)
            .put("date", date)
            .put("message", "Reminder set: $text, $whenText.")
            .put("notifications_allowed", notificationsAllowed())
    }

    private fun notificationsAllowed() = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun parseLocal(value: String): Long = runCatching {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US).apply { isLenient = false }.parse(value)!!.time
    }.getOrElse { throw ToolInputException("bad_time", "Use a local time like 2026-11-07T21:00.") }

    companion object {
        const val SET_REMINDER = "set_reminder"
        const val ACTION_DRAWER = "com.vkpdeveloper.ftw.actions.SET_REMINDER"
        const val EXTRA_ARGS = "args"

        /** "Tomorrow, 9 am" reads "tomorrow, 9 am" after "around"; day names keep their capital. */
        internal fun whenPhrase(label: String): String =
            if (label.startsWith("Today") || label.startsWith("Tomorrow") || label.startsWith("Tonight")) label.replaceFirstChar { it.lowercase() }
            else label

        /** set_reminder arguments for a typed "remind me", plus a "label" for the row; null when no when is found. */
        fun drawerArgs(context: Context, request: DrawerActionGrammar.Request.Remind): JSONObject? {
            if (request.place != null) {
                val saved = Reminders.placeFor(context, request.place) ?: return null
                val place = ReminderPlace(saved.lat, saved.lng, saved.radius, saved.label, request.leaving)
                return JSONObject().put("text", request.text.replaceFirstChar { it.uppercase() })
                    .put("at", JSONObject.NULL).put("place", saved.label).put("leaving", request.leaving)
                    .put("label", place.phrase)
            }
            val line = TaskLineParser.parse(request.text)
            if (line.date == null || line.time == null) return null
            return JSONObject().put("text", line.text.replaceFirstChar { it.uppercase() })
                .put("at", "${line.date}T${line.time}").put("place", JSONObject.NULL).put("leaving", false)
                .put("label", "Around " + whenPhrase(TaskWhen.label(line.date, line.time, DateFormat.is24HourFormat(context))))
        }

        /** The drawer row's tap: set it, then a toast with Undo. */
        fun fromDrawer(context: Context, intent: android.content.Intent): Boolean {
            val args = intent.getStringExtra(EXTRA_ARGS)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return false
            val app = context.applicationContext
            CoroutineScope(Dispatchers.IO).launch {
                val shown = runCatching { ReminderTools(app).execute(SET_REMINDER, args) }
                val toast = shown.fold(
                    onSuccess = { data ->
                        ToastMessage(data.getString("message"), action = "Undo", onAction = {
                            CoroutineScope(Dispatchers.IO).launch { undo(app, receipt(data).second) }
                        })
                    },
                    onFailure = { ToastMessage(it.message ?: "Couldn't set that reminder") },
                )
                FtwToast.show(app, toast)
            }
            return true
        }

        val specs = listOf(
            ToolSpecs.spec(
                SET_REMINDER,
                "Remind the user at a time or when they arrive at or leave a saved place (home, work). Adds a task that carries the reminder. Times are approximate, within about ten minutes; for an exact alarm, use the Clock app instead.",
                "text" to ToolSpecs.string("What to remind, as a short task, like 'Buy milk'.", 200),
                "at" to ToolSpecs.nullableString("Local date and time as YYYY-MM-DDTHH:mm, or null for a place reminder.", 16),
                "place" to ToolSpecs.nullableString("Saved place name such as home or work, or null for a time reminder.", 40),
                "leaving" to ToolSpecs.boolean("True for 'when I leave', false for 'when I get there'."),
                approval = ToolApprovalPolicy.AUTOMATIC,
            ),
        )

        /** Receipt line and undo for the AI activity log. */
        fun receipt(data: JSONObject): Pair<String, JSONObject> =
            data.optString("message") to JSONObject()
                .put("reminder_id", data.optString("reminder_id"))
                .put("task_id", data.optString("task_id"))
                .put("date", data.optString("date"))

        suspend fun undo(context: Context, args: JSONObject): Boolean {
            Reminders.remove(context, args.optString("reminder_id"))
            val taskId = args.optString("task_id").takeIf { it.isNotBlank() && it != "null" } ?: return true
            TasksRepository(context).delete(taskId, args.optString("date").ifBlank { TaskDay.today() })
            TasksRepository.notifyChanged()
            return true
        }
    }
}
