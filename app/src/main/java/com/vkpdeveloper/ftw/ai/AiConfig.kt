package com.vkpdeveloper.ftw.ai

import org.json.JSONObject

/** Settings > AI, first row. Off means no AI anywhere; [LOCAL] keeps every request on the phone. */
enum class AiMode(val id: String, val label: String) {
    OFF("off", "Off"),
    LOCAL("local", "This phone only"),
    ON("on", "On"),
    ;

    companion object {
        fun from(id: String?): AiMode? = entries.firstOrNull { it.id == id }
    }
}

/**
 * Kinds of personal data AI may read (Settings > AI > What AI can use).
 * Every tool and context builder declares the scopes it touches; a scope that
 * is off removes those tools and that context from the request, so the model
 * never sees them. [defaultOn] keeps today's behaviour for data AI already used.
 */
enum class AiScope(val id: String, val label: String, val defaultOn: Boolean) {
    SCREEN("screen", "Screen (when you ask)", true),
    NOTIFICATIONS("notifications", "Notifications", false),
    MONEY("money", "Money", true),
    TASKS("tasks", "Tasks and habits", true),
    CALENDAR("calendar", "Calendar", true),
    CONTACTS("contacts", "Contacts", true),
    LOCATION("location", "Location", false),
    HEALTH("health", "Health", false),
    CLIPBOARD("clipboard", "Clipboard", false),
    MEMORY("memory", "Memory", true),
    ;

    companion object {
        fun from(id: String): AiScope? = entries.firstOrNull { it.id == id }
        val defaults: Set<AiScope> = entries.filter { it.defaultOn }.toSet()
    }
}

/** Where a model answer comes from. Keys for the key-based ones live in [AiKeyStore], never here. */
enum class AiProviderId(val id: String, val label: String, val cloud: Boolean) {
    CHATGPT("chatgpt", "ChatGPT account", true),
    OPENAI("openai", "OpenAI key", true),
    ANTHROPIC("anthropic", "Anthropic key", true),
    GOOGLE("google", "Google key", true),
    OPENROUTER("openrouter", "OpenRouter key", true),
    CUSTOM("custom", "Home server", true),
    ON_DEVICE("device", "On this phone", false),
    ;

    companion object {
        fun from(id: String?): AiProviderId? = entries.firstOrNull { it.id == id }
    }
}

/** Which provider and model one tier ([AiTier.QUICK] or [AiTier.THINKING]) uses. Blank model = provider default. */
data class AiRoute(val provider: AiProviderId, val model: String = "") {
    fun encode(): String = if (model.isBlank()) provider.id else "${provider.id}:$model"

    companion object {
        fun decode(value: String?): AiRoute? {
            val text = value?.trim().orEmpty()
            if (text.isEmpty()) return null
            val provider = AiProviderId.from(text.substringBefore(':')) ?: return null
            return AiRoute(provider, text.substringAfter(':', "").trim())
        }
    }
}

/** Job size a surface asks for. Drawer, assistant and notification jobs are quick; chats and plans think. */
enum class AiTier { QUICK, THINKING }

/**
 * The `ai` section of config.json. Mirrored from the same SharedPreferences
 * file as [com.vkpdeveloper.ftw.data.Prefs] by [AiSettings]. Null in
 * [com.vkpdeveloper.ftw.config.AppConfig] when the file predates it, so an old
 * file never switches AI off.
 */
data class AiConfig(
    val mode: AiMode = AiMode.OFF,
    val scopes: Set<AiScope> = AiScope.defaults,
    val hideNumbers: Boolean = true,
    /** Asks per day; 0 means no limit. */
    val dailyLimit: Int = 0,
    val quick: AiRoute? = null,
    val thinking: AiRoute? = null,
    /** What the on-device model is used for: "quick", "notifications", "rewrite", "everything". */
    val onDeviceUse: Set<String> = setOf("quick"),
    val activityDays: Int = 7,
    /** Home server address (OpenAI-compatible, ends in /v1). Its optional key lives in AiKeyStore. */
    val customUrl: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("mode", mode.id)
        .put("scopes", JSONObject().apply { AiScope.entries.forEach { put(it.id, it in scopes) } })
        .put("hideNumbers", hideNumbers)
        .put("dailyLimit", dailyLimit)
        .put("quick", quick?.encode() ?: "")
        .put("thinking", thinking?.encode() ?: "")
        .put("onDeviceUse", org.json.JSONArray(onDeviceUse.sorted()))
        .put("activityDays", activityDays)
        .put("customUrl", customUrl)

    companion object {
        val ON_DEVICE_USES = listOf("quick", "notifications", "rewrite", "everything")

        fun fromJson(json: JSONObject): AiConfig {
            val scopeJson = json.optJSONObject("scopes")
            val scopes = AiScope.entries.filter { scopeJson?.optBoolean(it.id, it.defaultOn) ?: it.defaultOn }.toSet()
            val uses = json.optJSONArray("onDeviceUse")?.let { array ->
                List(array.length()) { array.optString(it) }.filter { it in ON_DEVICE_USES }.toSet()
            } ?: setOf("quick")
            return AiConfig(
                mode = AiMode.from(json.optString("mode")) ?: AiMode.OFF,
                scopes = scopes,
                hideNumbers = json.optBoolean("hideNumbers", true),
                dailyLimit = json.optInt("dailyLimit", 0).coerceIn(0, 10_000),
                quick = AiRoute.decode(json.optString("quick")),
                thinking = AiRoute.decode(json.optString("thinking")),
                onDeviceUse = uses,
                activityDays = json.optInt("activityDays", 7).coerceIn(1, 90),
                customUrl = json.optString("customUrl").trim(),
            )
        }
    }
}
