package com.vkpdeveloper.ftw.ai

import org.json.JSONArray
import org.json.JSONObject

/**
 * How much a tool call can change, which decides how every surface treats it:
 * - [READ] runs silently.
 * - [REVERSIBLE] runs, then shows a receipt with Undo ([AiReceipts]).
 * - [CONFIRM] leaves the phone, can't be undone or is destructive: the person
 *   confirms first, with the same words in chat, assistant and search.
 */
enum class AiRisk { READ, REVERSIBLE, CONFIRM }

/** One tool's risk and the data it touches. */
data class AiToolInfo(
    val risk: AiRisk,
    val scopes: Set<AiScope> = emptySet(),
    /** Per-call risk for tools whose arguments decide it (delete vs rename). */
    val riskFor: ((JSONObject?) -> AiRisk)? = null,
)

/**
 * The one table of tool risk levels and data scopes (N03, N13). Chat's
 * `ChatGptToolCatalog` and the assistant's `AssistantToolDefinitions` keep the
 * JSON schemas and executors; this decides approval, receipts and which tools
 * a request may carry. A new tool adds one line here.
 */
object AiTools {
    private val money = setOf(AiScope.MONEY)
    private val tasks = setOf(AiScope.TASKS)
    private val memory = setOf(AiScope.MEMORY)

    private val table: Map<String, AiToolInfo> = mapOf(
        // Money
        "get_spend_summary" to AiToolInfo(AiRisk.READ, money),
        "list_transactions" to AiToolInfo(AiRisk.READ, money),
        "get_budget_overview" to AiToolInfo(AiRisk.READ, money),
        "list_subscriptions" to AiToolInfo(AiRisk.READ, money),
        "get_spend_breakdown" to AiToolInfo(AiRisk.READ, money),
        "get_monthly_report" to AiToolInfo(AiRisk.READ, money),
        "manage_subscription" to AiToolInfo(AiRisk.CONFIRM, money),
        // Tasks, habits and logs
        "list_log_kinds" to AiToolInfo(AiRisk.READ, tasks),
        "read_logs" to AiToolInfo(AiRisk.READ, tasks),
        "parse_quick_log" to AiToolInfo(AiRisk.READ, tasks),
        "append_log" to AiToolInfo(AiRisk.CONFIRM, tasks),
        "list_habits" to AiToolInfo(AiRisk.READ, tasks),
        "get_habit_history" to AiToolInfo(AiRisk.READ, tasks),
        "mark_habit" to AiToolInfo(AiRisk.REVERSIBLE, tasks),
        "set_habit_done" to AiToolInfo(AiRisk.REVERSIBLE, tasks),
        "list_tasks" to AiToolInfo(AiRisk.READ, tasks),
        "add_tasks" to AiToolInfo(AiRisk.REVERSIBLE, tasks),
        "update_task" to AiToolInfo(AiRisk.REVERSIBLE, tasks) { args ->
            if (args?.optString("action") == "delete") AiRisk.CONFIRM else AiRisk.REVERSIBLE
        },
        // Memory
        "recall_memories" to AiToolInfo(AiRisk.READ, memory),
        "remember_memory" to AiToolInfo(AiRisk.REVERSIBLE, memory),
        "forget_memory" to AiToolInfo(AiRisk.REVERSIBLE, memory),
        "suggest_memory" to AiToolInfo(AiRisk.READ, memory),
        // Health
        "get_steps" to AiToolInfo(AiRisk.READ, setOf(AiScope.HEALTH)),
        // Phone and launcher
        "get_screen_time" to AiToolInfo(AiRisk.READ),
        "get_app_usage_patterns" to AiToolInfo(AiRisk.READ),
        "list_installed_apps" to AiToolInfo(AiRisk.READ),
        "get_deep_work_history" to AiToolInfo(AiRisk.READ),
        "get_device_glance" to AiToolInfo(AiRisk.READ),
        "run_system_command" to AiToolInfo(AiRisk.READ) { args ->
            if (args?.optString("command") in setOf("lock", "screenshot") || args?.optString("command").isNullOrBlank()) {
                AiRisk.CONFIRM
            } else {
                AiRisk.READ
            }
        },
        "set_deep_mode" to AiToolInfo(AiRisk.CONFIRM),
        "set_alarm" to AiToolInfo(AiRisk.CONFIRM),
        "start_timer" to AiToolInfo(AiRisk.CONFIRM),
        "open_app" to AiToolInfo(AiRisk.CONFIRM),
        "control_media" to AiToolInfo(AiRisk.READ),
        "set_flashlight" to AiToolInfo(AiRisk.REVERSIBLE),
        "open_settings" to AiToolInfo(AiRisk.READ),
        "call_contact" to AiToolInfo(AiRisk.CONFIRM, setOf(AiScope.CONTACTS)),
        "reply_to_message" to AiToolInfo(AiRisk.CONFIRM, setOf(AiScope.NOTIFICATIONS)),
        // Settings by asking (N75): always shows the change first.
        "propose_config_change" to AiToolInfo(AiRisk.CONFIRM),
        "get_settings" to AiToolInfo(AiRisk.READ),
        // Calendar (N06)
        "list_events" to AiToolInfo(AiRisk.READ, setOf(AiScope.CALENDAR)),
        "find_free_time" to AiToolInfo(AiRisk.READ, setOf(AiScope.CALENDAR)),
        "create_event" to AiToolInfo(AiRisk.CONFIRM, setOf(AiScope.CALENDAR)),
    )

    private val extra = java.util.concurrent.ConcurrentHashMap<String, AiToolInfo>()

    /** For tools added outside this file. A tool in neither place is treated as [AiRisk.CONFIRM]. */
    fun register(name: String, info: AiToolInfo) {
        extra[name] = info
    }

    fun info(name: String): AiToolInfo? = table[name] ?: extra[name]

    fun risk(name: String, args: JSONObject?): AiRisk {
        val info = info(name) ?: return AiRisk.CONFIRM
        return info.riskFor?.invoke(args) ?: info.risk
    }

    fun needsConfirm(name: String, args: JSONObject?): Boolean = risk(name, args) == AiRisk.CONFIRM

    fun scopes(name: String): Set<AiScope> = info(name)?.scopes.orEmpty()

    /** Whether a tool may be offered when only [allowed] scopes are on. */
    fun allowed(name: String, allowed: Set<AiScope>): Boolean = scopes(name).all { it in allowed }

    /** [definitions] minus every tool that touches a scope that is off. */
    fun filter(definitions: JSONArray, allowed: Set<AiScope>): JSONArray = JSONArray().apply {
        for (i in 0 until definitions.length()) {
            val definition = definitions.optJSONObject(i) ?: continue
            if (allowed(definition.optString("name"), allowed)) put(definition)
        }
    }
}
