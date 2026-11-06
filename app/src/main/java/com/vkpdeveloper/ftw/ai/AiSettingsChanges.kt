package com.vkpdeveloper.ftw.ai

import com.vkpdeveloper.ftw.config.AppConfig
import org.json.JSONArray
import org.json.JSONObject

/**
 * Change settings by asking (N75). The model reads [readable] and proposes
 * `{path, value}` pairs against config.json; [plan] checks every pair, and the
 * person sees [Plan.lines] before anything is applied. [Plan.undo] holds the
 * old values so a receipt can put them back.
 *
 * Only [SECTIONS] can change. App lock, AI's own settings, the account and
 * profiles never do: AI must not widen its own reach or skip a lock prompt.
 */
object AiSettingsChanges {
    private val SECTIONS = linkedMapOf(
        "appearance" to "Appearance",
        "gestures" to "Gestures",
        "search" to "Search",
        "glanceBar" to "Glance bar",
        "tips" to "Tips",
        "notifications" to "Notifications",
        "offers" to "Offers",
        "renamedApps" to "Renamed apps",
        "appAliases" to "App aliases",
    )

    // Maps keyed by package name, where a change may add a new key.
    private val OPEN_SECTIONS = setOf("renamedApps", "appAliases")

    const val APP_LOCK_MESSAGE = "App lock changes happen in Settings, where your lock is asked each time."

    class Rejected(message: String) : IllegalArgumentException(message)

    data class Plan(val next: JSONObject, val lines: List<String>, val undo: JSONArray)

    /** The settings AI may read and change, from the live config. */
    fun readable(config: AppConfig): JSONObject {
        val json = config.toJson()
        return JSONObject().apply { SECTIONS.keys.forEach { key -> json.opt(key)?.let { put(key, it) } } }
    }

    /** Checks [changes] against [current] and returns the new config, or throws [Rejected]. */
    fun plan(current: AppConfig, changes: JSONArray): Plan {
        if (changes.length() == 0) throw Rejected("No changes.")
        val next = current.toJson()
        val lines = mutableListOf<String>()
        val undo = JSONArray()
        for (i in 0 until changes.length()) {
            val change = changes.optJSONObject(i) ?: throw Rejected("Each change needs a path and a value.")
            val path = change.optString("path").split('.').filter { it.isNotBlank() }
            val section = path.firstOrNull().orEmpty()
            when {
                section == "appLock" || "lock" in section.lowercase() -> throw Rejected(APP_LOCK_MESSAGE)
                section !in SECTIONS -> throw Rejected("AI can't change ${section.ifBlank { "that" }}.")
                path.size < 2 -> throw Rejected("Name one setting inside ${SECTIONS[section]}.")
            }
            val value = parseValue(change.opt("value"))
            val parent = path.dropLast(1).fold(next) { node, key ->
                node.optJSONObject(key) ?: throw Rejected("There is no setting ${path.joinToString(".")}.")
            }
            val key = path.last()
            val old = parent.opt(key)
            if (old == null && section !in OPEN_SECTIONS) throw Rejected("There is no setting ${path.joinToString(".")}.")
            if (old != null && value != JSONObject.NULL && !sameKind(old, value)) {
                throw Rejected("${label(path)} takes ${kindName(old)}.")
            }
            if (old != null && same(old, value)) continue
            parent.put(key, value)
            undo.put(JSONObject().put("path", path.joinToString(".")).put("value", old ?: JSONObject.NULL))
            lines += "${label(path)}: ${show(old)} → ${show(value)}"
        }
        if (lines.isEmpty()) throw Rejected("Those settings are already set that way.")
        // A value the config can't hold (a theme that doesn't exist, say) falls
        // back to a default on the way through; refuse instead of guessing.
        val roundTrip = AppConfig.fromJson(JSONObject(next.toString())).toJson()
        for (i in 0 until undo.length()) {
            val path = undo.getJSONObject(i).getString("path").split('.')
            val wanted = path.fold<String, Any?>(next) { node, k -> (node as? JSONObject)?.opt(k) }
            val kept = path.fold<String, Any?>(roundTrip) { node, k -> (node as? JSONObject)?.opt(k) }
            if (wanted != null && kept != null && !same(wanted, kept)) throw Rejected("${label(path)} can't be ${show(wanted)}.")
        }
        return Plan(next, lines, undo)
    }

    /**
     * Why [args] can't apply, or null when it can. A refused change is answered
     * straight away instead of asking the person to approve something that won't run.
     */
    fun refusal(current: AppConfig, args: JSONObject?): String? = try {
        plan(current, args?.optJSONArray("changes") ?: JSONArray())
        null
    } catch (e: Rejected) {
        e.message ?: "That setting can't change here."
    }

    /** "Change 1 setting" or "Change 3 settings", the approval title. */
    fun title(lines: List<String>) = "Change ${lines.size} ${if (lines.size == 1) "setting" else "settings"}"

    // The model sends values as JSON text so the tool schema stays strict.
    private fun parseValue(raw: Any?): Any = when (raw) {
        is String -> runCatching { JSONObject("{\"v\":$raw}").get("v") }.getOrDefault(raw)
        null -> JSONObject.NULL
        else -> raw
    }

    private fun sameKind(a: Any, b: Any) = when (a) {
        is Boolean -> b is Boolean
        is Number -> b is Number
        is String -> b is String
        is JSONObject -> b is JSONObject
        is JSONArray -> b is JSONArray
        else -> true
    }

    private fun kindName(value: Any) = when (value) {
        is Boolean -> "on or off"
        is Number -> "a number"
        is String -> "text"
        is JSONArray -> "a list"
        else -> "a group of settings"
    }

    private fun same(a: Any, b: Any): Boolean = when {
        a is Number && b is Number -> a.toDouble() == b.toDouble()
        else -> a.toString() == b.toString()
    }

    private fun label(path: List<String>): String {
        val words = path.drop(1).joinToString(", ") { key ->
            key.replace(Regex("([a-z])([A-Z])"), "$1 $2").lowercase()
        }
        return "${SECTIONS[path.first()] ?: path.first()}, $words"
    }

    private fun show(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "not set"
        true -> "on"
        false -> "off"
        is String -> value
        else -> value.toString().take(60)
    }
}
