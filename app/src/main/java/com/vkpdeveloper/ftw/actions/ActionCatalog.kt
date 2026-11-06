package com.vkpdeveloper.ftw.actions

import android.content.Context
import com.vkpdeveloper.ftw.ai.AiRisk
import com.vkpdeveloper.ftw.ai.AiScope
import com.vkpdeveloper.ftw.ai.AiToolInfo
import com.vkpdeveloper.ftw.ai.AiTools
import com.vkpdeveloper.ftw.ai.AiUndo
import com.vkpdeveloper.ftw.chatgpt.tools.ChatGptToolSpec
import com.vkpdeveloper.ftw.chatgpt.tools.ToolApprovalPolicy
import org.json.JSONObject

/**
 * Every tool from the actions area, so the shared catalog and executor each
 * carry one line for all of them.
 */
object ActionCatalog {
    val specs: List<ChatGptToolSpec> = ActionTools.specs + NotificationTools.specs + ReminderTools.specs + ScheduledAsks.specs + Errands.specs

    val names: Set<String> = specs.map { it.name }.toSet()

    /** Data scope each tool reads; tools not listed touch none. */
    private val scopes = mapOf(
        ActionTools.DRAFT_MESSAGE to setOf(AiScope.CONTACTS),
        NotificationTools.SEARCH_NOTIFICATIONS to setOf(AiScope.NOTIFICATIONS),
    )

    init {
        // Opening an app with details filled in changes nothing by itself;
        // anything that sends, pays or shares is confirmed first.
        specs.forEach { spec ->
            val risk = when {
                spec.name in setOf(ReminderTools.SET_REMINDER, ScheduledAsks.SCHEDULE_ASK, Errands.START_ERRAND) -> AiRisk.REVERSIBLE
                spec.approvalPolicy == ToolApprovalPolicy.AUTOMATIC -> AiRisk.READ
                else -> AiRisk.CONFIRM
            }
            AiTools.register(spec.name, AiToolInfo(risk, scopes[spec.name].orEmpty()))
        }
    }

    /** Receipt and undo for this area's tools that change something. */
    fun receiptFor(name: String, data: JSONObject): Pair<String, AiUndo?>? = when (name) {
        ReminderTools.SET_REMINDER -> ReminderTools.receipt(data).let { (text, args) -> text to AiUndo(UNDO_REMINDER, args) }
        ScheduledAsks.SCHEDULE_ASK -> ScheduledAsks.receipt(data).let { (text, args) -> text to AiUndo(UNDO_SCHEDULED, args) }
        Errands.START_ERRAND -> Errands.receipt(data).let { (text, args) -> text to AiUndo(UNDO_ERRAND, args) }
        else -> null
    }

    const val UNDO_REMINDER = "reminder"
    const val UNDO_SCHEDULED = "scheduled_ask"
    const val UNDO_ERRAND = "errand"

    class Executor(context: Context, canRun: () -> Boolean) {
        private val appContext = context.applicationContext
        private val actions = ActionTools(context, canRun)
        private val notifications = NotificationTools(context)
        private val reminders = ReminderTools(context)

        suspend fun execute(name: String, args: JSONObject): JSONObject = when (name) {
            in NotificationTools.specs.map { it.name } -> notifications.execute(name, args)
            ReminderTools.SET_REMINDER -> reminders.execute(name, args)
            ScheduledAsks.SCHEDULE_ASK -> ScheduledAsks.execute(appContext, args)
            Errands.START_ERRAND -> Errands.execute(appContext, args)
            else -> actions.execute(name, args)
        }
    }
}
