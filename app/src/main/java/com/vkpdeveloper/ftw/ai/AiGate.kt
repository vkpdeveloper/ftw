package com.vkpdeveloper.ftw.ai

import android.content.Context
import com.vkpdeveloper.ftw.data.Prefs
import org.json.JSONArray
import org.json.JSONObject

/**
 * Settings > AI, first card (N01).
 * - [OFF]: no AI anywhere: no chat, assistant, selection menu items or voice capture.
 * - [LOCAL]: only what runs on the phone: the assistant's timers, calls and
 *   apps, and voice capture. Nothing is sent to a model.
 * - [ON]: everything, including the cloud model.
 */
enum class AiMode(val id: String, val label: String, val hint: String) {
    OFF("off", "Off", "No chat, assistant or voice"),
    LOCAL("local", "This phone only", "Timers, calls, apps and voice. Nothing is sent out"),
    ON("on", "On", "Adds chat and the online model"),
    ;

    companion object {
        fun from(id: String?): AiMode? = entries.firstOrNull { it.id == id }
    }
}

/**
 * Kinds of personal data AI may read (Settings > AI > What AI can use, N13).
 * A scope that is off drops its tools from every request, so the model never
 * sees them, and the executors refuse them too. All on by default, which is
 * what AI could already use before the page existed.
 */
enum class AiScope(val id: String, val label: String, val tools: Set<String>) {
    MONEY(
        "money",
        "Money",
        setOf(
            "get_spend_summary", "list_transactions", "get_budget_overview", "list_subscriptions",
            "get_spend_breakdown", "get_monthly_report", "manage_subscription", "log_spend",
        ),
    ),
    TASKS(
        "tasks",
        "Tasks, habits and logs",
        setOf(
            "list_tasks", "add_tasks", "update_task", "list_habits", "get_habit_history", "mark_habit",
            "set_habit_done", "finish_task", "list_log_kinds", "read_logs", "parse_quick_log", "append_log",
        ),
    ),
    USAGE("usage", "Screen time", setOf("get_screen_time", "get_app_usage_patterns", "get_deep_work_history")),
    HEALTH("health", "Steps", setOf("get_steps")),
    CONTACTS("contacts", "Contacts", setOf("call_contact", "message_contact")),
    MEMORY("memory", "Memory", setOf("recall_memories", "remember_memory", "forget_memory", "suggest_memory")),
    // No tools: it decides whether the assistant reads what is on screen (N18).
    SCREEN("screen", "Screen", emptySet()),
    ;

    companion object {
        fun from(id: String): AiScope? = entries.firstOrNull { it.id == id }

        fun of(tool: String): AiScope? = entries.firstOrNull { tool in it.tools }
    }
}

/** The `ai` section of config.json. Null in AppConfig when the file predates it. */
data class AiConfig(val mode: AiMode, val scopesOff: Set<AiScope> = emptySet()) {
    fun toJson(): JSONObject = JSONObject()
        .put("mode", mode.id)
        .put("scopes", JSONObject().apply { AiScope.entries.forEach { put(it.id, it !in scopesOff) } })

    companion object {
        fun fromJson(json: JSONObject): AiConfig? {
            val mode = AiMode.from(json.optString("mode")) ?: return null
            val scopes = json.optJSONObject("scopes")
            return AiConfig(mode, AiScope.entries.filter { scopes?.optBoolean(it.id, true) == false }.toSet())
        }
    }
}

/** The one check every AI entry point makes before showing itself or sending anything. */
object AiGate {
    fun mode(context: Context): AiMode = Prefs(context).aiMode

    fun isOn(context: Context): Boolean = mode(context) != AiMode.OFF

    /** Whether anything may be sent to a cloud model. */
    fun cloudAllowed(context: Context): Boolean = mode(context) == AiMode.ON

    fun allows(context: Context, scope: AiScope): Boolean {
        val prefs = Prefs(context)
        return prefs.aiMode != AiMode.OFF && scope !in prefs.aiScopesOff
    }

    /** False only for a tool whose data is off in What AI can use; alarms and the like have none. */
    fun toolAllowed(context: Context, tool: String): Boolean =
        AiScope.of(tool)?.let { it !in Prefs(context).aiScopesOff } ?: true

    /** [definitions] minus every tool whose scope is off. */
    fun filterTools(context: Context, definitions: JSONArray): JSONArray {
        val off = Prefs(context).aiScopesOff.flatMap { it.tools }.toSet()
        if (off.isEmpty()) return definitions
        return JSONArray().apply {
            for (i in 0 until definitions.length()) {
                val definition = definitions.optJSONObject(i) ?: continue
                if (definition.optString("name") !in off) put(definition)
            }
        }
    }

    /** Switches the AI level. Chat follows On. */
    fun setMode(context: Context, mode: AiMode) {
        val prefs = Prefs(context)
        prefs.aiMode = mode
        prefs.chatGptEnabled = mode == AiMode.ON
    }
}
