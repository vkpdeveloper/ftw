package com.vkpdeveloper.ftw.assistant

import com.vkpdeveloper.ftw.actions.ActionTools
import com.vkpdeveloper.ftw.actions.ReminderTools
import com.vkpdeveloper.ftw.chatgpt.network.CodexStreamEvent
import org.json.JSONObject

/** One step of a plan: what it does in plain words and where ("Tasks", "WhatsApp, you send"). */
internal data class PlanStep(
    val index: Int,
    val name: String,
    val args: JSONObject,
    val label: String,
    val area: String,
)

/** A step after Do these ran it, with Undo while its receipt allows. */
internal data class PlanDone(val text: String, val area: String, val ok: Boolean, val receiptId: Long? = null)

/**
 * Several actions in one request (N63, A42). The model's calls become a plan
 * the user ticks before anything runs; no step runs that isn't on the sheet.
 * Steps inside FTW run in order; a step that opens another app goes last,
 * and only one per request, because opening it leaves the capsule.
 */
internal object AssistantPlan {
    const val MAX_STEPS = 4

    /** Open another app (the user sends, pays or calls there), so the capsule can't wait on it. */
    fun opensApp(name: String) = name in ActionTools.OPENING_TOOLS || name in setOf("open_app", "open_settings", "call_contact")

    /**
     * The calls as steps, or why they can't be one plan. Every call must be an
     * action the assistant may run, with readable arguments.
     */
    suspend fun steps(
        calls: List<CodexStreamEvent.ToolCall>,
        actions: Set<String>,
        describe: suspend (String, String) -> String,
    ): Result<List<PlanStep>> {
        if (calls.size > MAX_STEPS) return Result.failure(PlanRefused("That's a lot at once. Ask for up to $MAX_STEPS things."))
        if (calls.any { it.name !in actions }) return Result.failure(PlanRefused("Please ask for actions only, or one question at a time."))
        if (calls.count { opensApp(it.name) } > 1) {
            return Result.failure(PlanRefused("I can open one app per request. Ask for the others after."))
        }
        val steps = calls.mapIndexed { index, call ->
            val args = runCatching { JSONObject(call.arguments) }.getOrNull()
                ?: return Result.failure(PlanRefused("Please try saying that again."))
            PlanStep(index, call.name, args, describe(call.name, call.arguments), area(call.name, args))
        }
        return Result.success(steps.sortedBy { opensApp(it.name) })
    }

    fun area(name: String, args: JSONObject): String = when (name) {
        "set_alarm", "start_timer" -> "Clock"
        "add_tasks", "update_task", "finish_task", ReminderTools.SET_REMINDER -> "Tasks"
        "set_habit_done" -> "Habits"
        "set_deep_mode" -> "Deep mode"
        "append_log" -> "Logs"
        "log_spend" -> "Spending"
        "control_media" -> "Music"
        "set_flashlight" -> "Flashlight"
        "open_app" -> "Opens the app"
        "open_settings" -> "Settings"
        "call_contact" -> "Phone"
        ActionTools.DRAFT_MESSAGE -> when (args.optString("channel")) {
            "whatsapp" -> "WhatsApp, you send"
            "sms" -> "Messages, you send"
            else -> "You send"
        }
        ActionTools.COMPOSE_EMAIL -> "Email, you send"
        ActionTools.SHARE_TEXT -> "You share"
        ActionTools.PAY_UPI -> "UPI app, you pay"
        ActionTools.NAVIGATE -> "Maps"
        ActionTools.BOOK_RIDE -> "Ride app, you book"
        ActionTools.PLAY_MEDIA -> "Music"
        ActionTools.OPEN_WEB_SEARCH, ActionTools.OPEN_URL -> "Browser"
        ActionTools.OPEN_SHORTCUT -> "Opens the app"
        else -> "FTW"
    }

    /** One line per step for the day's conversation, so a follow-up knows what happened. */
    fun summary(done: List<PlanDone>): String = done.joinToString(" ") { (if (it.ok) "" else "Not done: ") + it.text.trimEnd('.') + "." }
}

internal class PlanRefused(message: String) : Exception(message)
