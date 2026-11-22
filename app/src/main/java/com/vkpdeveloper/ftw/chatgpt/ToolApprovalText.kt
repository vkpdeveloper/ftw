package com.vkpdeveloper.ftw.chatgpt

import android.content.Context
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.CurrencyController
import com.vkpdeveloper.ftw.finance.SubscriptionStore
import com.vkpdeveloper.ftw.habits.HabitsRegistry
import com.vkpdeveloper.ftw.helper.DeepModeTime
import com.vkpdeveloper.ftw.chatgpt.tools.ClockRequest
import com.vkpdeveloper.ftw.chatgpt.tools.deepModeRequest
import com.vkpdeveloper.ftw.tasks.TaskDay
import com.vkpdeveloper.ftw.tasks.TasksRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * What an approval card says (C03): the change in bold ("Delete subscription")
 * and the thing it changes, dim ("Netflix, ₹649/month"). People can only
 * approve what they can see, so ids are looked up to names.
 */
data class ApprovalText(val action: String, val detail: String? = null)

/**
 * Builds [ApprovalText] for a tool call. Lookups run on IO; an id that no
 * longer resolves reads "Unknown habit" (and so on) and can still be denied.
 * A tool added elsewhere gets a readable default: its name, plus the first
 * title, name or text argument.
 */
internal class ToolApprovalText(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = Prefs(appContext)

    suspend fun describe(name: String, arguments: String): ApprovalText {
        val args = runCatching { JSONObject(arguments) }.getOrNull()
            ?: return ApprovalText(humanToolName(name))
        return when (name) {
            "append_log" -> ApprovalText("Add a ${args.text("kind") ?: "quick"} log", args.text("note")?.take(120))
            "add_tasks" -> addTasks(args)
            "update_task" -> updateTask(args)
            "mark_habit" -> ApprovalText(
                if (args.text("action") == "unmark") "Unmark for today" else "Mark done",
                habitName(args.text("habit_id")),
            )
            "manage_subscription" -> subscription(args)
            "set_deep_mode" -> if (args.optBoolean("active")) {
                val request = runCatching { deepModeRequest(args) }.getOrNull()
                ApprovalText(
                    "Start deep mode for ${request?.minutes ?: DeepModeTime.DEFAULT_MINUTES} min",
                    request?.goal?.takeIf { it.isNotBlank() } ?: "Do Not Disturb on, social apps blocked",
                )
            } else {
                ApprovalText("End deep mode", args.text("description"))
            }
            "set_alarm" -> ApprovalText("Set an alarm for ${alarmTime(args)}", args.text("label"))
            "start_timer" -> ApprovalText("Start a ${durationLabel(args.optLong("seconds"))} timer", args.text("label"))
            "open_app" -> ApprovalText(
                "Open ${args.text("query") ?: "an app"}",
                args.text("profile")?.takeIf { it == "personal" || it == "work" }?.let { "${it.replaceFirstChar(Char::uppercase)} profile" },
            )
            "message_contact" -> ApprovalText(
                "Message ${args.text("contact") ?: "a contact"}" + (args.text("app")?.let { " on $it" } ?: ""),
                "\"${args.text("text")?.take(120).orEmpty()}\". You tap Send.",
            )
            "pay_upi" -> ApprovalText(
                "Open UPI to pay ${args.text("payee") ?: args.text("upi_id") ?: "someone"}" +
                    (args.optDouble("amount").takeIf { !it.isNaN() }?.let { " " + money(it) } ?: ""),
                "You enter the PIN there.",
            )
            "compose_email" -> ApprovalText(
                "Draft an email" + (args.text("to")?.let { " to $it" } ?: ""),
                args.text("subject")?.take(120) ?: "You tap Send.",
            )
            "run_system_command" -> when (args.text("command")) {
                "lock" -> ApprovalText("Lock the screen")
                "screenshot" -> ApprovalText("Take a screenshot")
                else -> ApprovalText(humanToolName(name), args.text("command")?.let(::humanToolName))
            }
            else -> ApprovalText(
                humanToolName(name),
                listOf("title", "name", "text", "query").firstNotNullOfOrNull { args.text(it) }?.take(120),
            )
        }
    }

    private fun addTasks(args: JSONObject): ApprovalText {
        val tasks = args.optJSONArray("tasks")
        val texts = (0 until (tasks?.length() ?: 0)).mapNotNull { tasks?.optString(it)?.trim()?.takeIf(String::isNotBlank) }
        if (texts.isEmpty()) return ApprovalText("Add tasks")
        val shown = texts.take(PREVIEW_COUNT).joinToString(", ") { it.take(60) }
        val overflow = texts.size - PREVIEW_COUNT
        return ApprovalText(
            if (texts.size == 1) "Add task" else "Add ${texts.size} tasks",
            if (overflow > 0) "$shown +$overflow more" else shown,
        )
    }

    private suspend fun updateTask(args: JSONObject): ApprovalText {
        val current = taskText(args.text("task_id"), args.text("date")) ?: "Unknown task"
        return when (args.text("action")) {
            "complete" -> ApprovalText("Mark done", current)
            "reopen" -> ApprovalText("Reopen task", current)
            "delete" -> ApprovalText("Delete task", current)
            "rename" -> ApprovalText("Rename task", args.text("text")?.let { "$current, to: ${it.take(60)}" } ?: current)
            else -> ApprovalText("Change task", current)
        }
    }

    private suspend fun subscription(args: JSONObject): ApprovalText {
        val action = args.text("action")
        if (action == "add") {
            val amount = args.optDouble("amount", 0.0)
            val name = args.text("name")?.take(60) ?: return ApprovalText("Add subscription")
            return ApprovalText("Add subscription", if (amount > 0.0) "$name, ${money(amount)}/month" else name)
        }
        val id = args.text("subscription_id")?.toLongOrNull()
        val found = id?.let { wanted ->
            withContext(Dispatchers.IO) { runCatching { SubscriptionStore.read(appContext) }.getOrDefault(emptyList()) }
                .firstOrNull { it.id == wanted && !it.deleted }
        }
        val detail = found?.let { "${it.name}, ${money(it.amount)}/month" } ?: "Unknown subscription"
        return when (action) {
            "delete" -> ApprovalText("Delete subscription", detail)
            "record_debit" -> ApprovalText(
                "Record a payment",
                found?.let { sub -> "${sub.name}, ${money(args.optDouble("amount", sub.amount).takeIf { it > 0.0 } ?: sub.amount)}" } ?: detail,
            )
            else -> ApprovalText("Change subscription", detail)
        }
    }

    private suspend fun habitName(id: String?): String {
        if (id == null) return "Unknown habit"
        HabitsRegistry.byId(id)?.let { return it.name }
        withContext(Dispatchers.IO) { runCatching { HabitsRegistry.reload(appContext) } }
        return HabitsRegistry.byId(id)?.name ?: "Unknown habit"
    }

    private suspend fun taskText(id: String?, date: String?): String? {
        if (id == null) return null
        val repo = TasksRepository(appContext)
        val day = date ?: TaskDay.today()
        val tasks = runCatching { if (day == TaskDay.today()) repo.todayTasks() else repo.tasksOn(day) }.getOrDefault(emptyList())
        return tasks.firstOrNull { it.id == id }?.text?.take(80)
    }

    private fun money(amount: Double): String =
        CurrencyController.format(prefs, amount, decimals = if (amount % 1.0 == 0.0) 0 else 2)

    private companion object {
        const val PREVIEW_COUNT = 3
    }
}

/** "25 min", "1 h 30 min", "45 sec": how people say a timer length. */
internal fun durationLabel(seconds: Long): String {
    if (seconds < 60) return "$seconds sec"
    val hours = seconds / 3600
    val minutes = (seconds % 3600) / 60
    val rest = seconds % 60
    return buildList {
        if (hours > 0) add("$hours h")
        if (minutes > 0) add("$minutes min")
        if (rest > 0 && hours == 0L) add("$rest sec")
    }.joinToString(" ")
}

/** "7:30 AM", "7:30 PM", "19:30", or "7:30" when the half of the day is left open. */
internal fun alarmTime(args: JSONObject): String {
    // "1:45 AM, in 45 min": the time as it would be set if approved now.
    if (args.has("in_minutes") && !args.isNull("in_minutes")) {
        val after = "in ${durationLabel(args.optLong("in_minutes") * 60)}"
        val alarm = runCatching { ClockRequest.parse("set_alarm", args) as ClockRequest.Alarm }.getOrNull()
            ?: return after
        val clock = "${(alarm.hour + 11) % 12 + 1}:${alarm.minute.toString().padStart(2, '0')}"
        return "$clock ${if (alarm.hour < 12) "AM" else "PM"}, $after"
    }
    val clock = "${args.optInt("hour")}:${args.optInt("minute").toString().padStart(2, '0')}"
    return when (args.optString("period")) {
        "am" -> "$clock AM"
        "pm" -> "$clock PM"
        else -> clock
    }
}

private fun humanToolName(name: String): String = name.replace('_', ' ').replaceFirstChar(Char::uppercase)

private fun JSONObject.text(key: String): String? =
    if (isNull(key)) null else optString(key).trim().takeIf(String::isNotEmpty)
