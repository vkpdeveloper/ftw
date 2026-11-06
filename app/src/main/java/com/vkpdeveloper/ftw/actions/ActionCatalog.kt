package com.vkpdeveloper.ftw.actions

import android.content.Context
import com.vkpdeveloper.ftw.ai.AiRisk
import com.vkpdeveloper.ftw.ai.AiScope
import com.vkpdeveloper.ftw.ai.AiToolInfo
import com.vkpdeveloper.ftw.ai.AiTools
import com.vkpdeveloper.ftw.chatgpt.tools.ChatGptToolSpec
import com.vkpdeveloper.ftw.chatgpt.tools.ToolApprovalPolicy
import org.json.JSONObject

/**
 * Every tool from the actions area, so the shared catalog and executor each
 * carry one line for all of them.
 */
object ActionCatalog {
    val specs: List<ChatGptToolSpec> = ActionTools.specs + NotificationTools.specs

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
            val risk = if (spec.approvalPolicy == ToolApprovalPolicy.AUTOMATIC) AiRisk.READ else AiRisk.CONFIRM
            AiTools.register(spec.name, AiToolInfo(risk, scopes[spec.name].orEmpty()))
        }
    }

    class Executor(context: Context, canRun: () -> Boolean) {
        private val actions = ActionTools(context, canRun)
        private val notifications = NotificationTools(context)

        suspend fun execute(name: String, args: JSONObject): JSONObject = when (name) {
            in NotificationTools.specs.map { it.name } -> notifications.execute(name, args)
            else -> actions.execute(name, args)
        }
    }
}
