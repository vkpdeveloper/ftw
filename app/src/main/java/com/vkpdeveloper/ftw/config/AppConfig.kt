package com.vkpdeveloper.ftw.config

import com.vkpdeveloper.ftw.links.LinkController
import com.vkpdeveloper.ftw.links.SavedLink
import com.vkpdeveloper.ftw.offers.OfferCorrection

import android.view.Gravity
import androidx.appcompat.app.AppCompatDelegate
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.EnterKey
import com.vkpdeveloper.ftw.data.SearchType
import com.vkpdeveloper.ftw.habits.HabitsConfig
import org.json.JSONArray
import org.json.JSONObject

/**
 * Canonical user-facing configuration, persisted at
 * `<root>/finance/config.json`.
 *
 * The running app continues to read/write through [com.vkpdeveloper.ftw.data.Prefs];
 * [AppConfigStore] mirrors changes both ways. Anything the user can edit
 * (categories, toggles, choices, list-shaped data) belongs here.
 *
 * Pure app state (caches, counters, onboarding flags, transaction hashes)
 * stays in `Prefs` only and must NOT be added to this schema.
 */
data class AppConfig(
    val version: Int = CURRENT_VERSION,
    val categories: List<String> = DEFAULT_CATEGORIES,
    val merchantCategories: Map<String, String> = emptyMap(),
    val renamedApps: Map<String, String> = emptyMap(),
    val appAliases: Map<String, List<String>> = emptyMap(),
    /** Null when the file predates links, so loading it leaves saved links alone. */
    val links: List<SavedLink>? = null,
    val home: HomeConfig = HomeConfig(),
    val appearance: AppearanceConfig = AppearanceConfig(),
    val gestures: GesturesConfig = GesturesConfig(),
    val search: SearchConfig = SearchConfig(),
    val glanceBar: GlanceBarConfig = GlanceBarConfig(),
    val tips: TipsConfig = TipsConfig(),
    val notifications: NotificationsConfig = NotificationsConfig(),
    val offers: OffersConfig = OffersConfig(),
    /** Null when the file predates app lock, so loading it never turns app lock off. */
    val appLock: AppLockConfig? = null,
    val chatGpt: ChatGptConfig = ChatGptConfig(),
    val habits: HabitsConfig = HabitsConfig(),
    /** Null when no profile was ever made, so the file reads as it did before profiles. */
    val profiles: List<com.vkpdeveloper.ftw.profiles.Profile>? = null,
    /** Null when the file predates the AI switch, so loading it never changes the AI level. */
    val ai: com.vkpdeveloper.ftw.ai.AiConfig? = null,
    /** Null when the file predates the usage switch, so loading it never turns sharing back on. */
    val privacy: PrivacyConfig? = null,
    /** Null when the file predates Labs, so loading it never removes placed widgets. */
    val labs: LabsConfig? = null,
    /** Null when the file predates Computers, so loading it never turns the link on or off. */
    val companion: CompanionConfig? = null,
    /** Null when the file predates Updates, so loading it never turns automatic checks off. */
    val updates: UpdatesConfig? = null,
    /** Null when the file predates Focus, so loading it never changes which apps deep mode blocks. */
    val focus: FocusConfig? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("version", version)
        .put("categories", JSONArray().apply { categories.forEach { put(it) } })
        .put("merchantCategories", JSONObject().apply { merchantCategories.forEach { (k, v) -> put(k, v) } })
        .put("renamedApps", JSONObject().apply { renamedApps.forEach { (k, v) -> put(k, v) } })
        .put("appAliases", JSONObject().apply { appAliases.forEach { (k, v) -> put(k, JSONArray(v)) } })
        .apply { links?.let { put("links", LinkController.toJson(it)) } }
        .put("home", home.toJson())
        .put("appearance", appearance.toJson())
        .put("gestures", gestures.toJson())
        .put("search", search.toJson())
        .put("glanceBar", glanceBar.toJson())
        .put("tips", tips.toJson())
        .put("notifications", notifications.toJson())
        .put("offers", offers.toJson())
        .apply { appLock?.let { put("appLock", it.toJson()) } }
        .put("chatGpt", chatGpt.toJson())
        .put("habits", habits.toJson())
        .apply { profiles?.let { put("profiles", com.vkpdeveloper.ftw.profiles.Profile.listToJson(it)) } }
        .apply { ai?.let { put("ai", it.toJson()) } }
        .apply { privacy?.let { put("privacy", it.toJson()) } }
        .apply { labs?.let { put("labs", it.toJson()) } }
        .apply { companion?.let { put("companion", it.toJson()) } }
        .apply { updates?.let { put("updates", it.toJson()) } }
        .apply { focus?.let { put("focus", it.toJson()) } }

    companion object {
        const val CURRENT_VERSION = 1

        val DEFAULT_CATEGORIES: List<String> = listOf(
            "Food",
            "Shopping",
            "Travel",
            "Bills",
            "Health",
            "Home",
            "Subscriptions",
            "Cash",
            "Investment",
            "Savings",
            "Self",
            "Other",
        )

        fun fromJson(json: JSONObject): AppConfig {
            val cats = json.optJSONArray("categories")?.let { array ->
                List(array.length()) { array.optString(it) }
                    .filter { it.isNotBlank() }
                    .distinctBy { it.trim().lowercase() }
            } ?: DEFAULT_CATEGORIES
            val merchantCats = json.optJSONObject("merchantCategories")?.let { obj ->
                obj.keys().asSequence().associateWith { obj.optString(it) }.filterValues { it.isNotBlank() }
            } ?: emptyMap()
            val renames = json.optJSONObject("renamedApps")?.let { obj ->
                obj.keys().asSequence().associateWith { obj.optString(it) }.filterValues { it.isNotBlank() }
            } ?: emptyMap()
            val aliases = json.optJSONObject("appAliases")?.let { obj ->
                obj.keys().asSequence().associateWith { key ->
                    obj.optJSONArray(key)?.let { arr ->
                        List(arr.length()) { arr.optString(it) }.filter { it.isNotBlank() }
                    } ?: emptyList()
                }.filterValues { it.isNotEmpty() }
            } ?: emptyMap()
            return AppConfig(
                version = json.optInt("version", CURRENT_VERSION),
                categories = cats.ifEmpty { DEFAULT_CATEGORIES },
                merchantCategories = merchantCats,
                renamedApps = renames,
                appAliases = aliases,
                links = json.optJSONArray("links")?.let(LinkController::fromJson),
                home = HomeConfig.fromJson(json.optJSONObject("home")),
                appearance = AppearanceConfig.fromJson(json.optJSONObject("appearance")),
                gestures = GesturesConfig.fromJson(json.optJSONObject("gestures")),
                search = SearchConfig.fromJson(json.optJSONObject("search")),
                glanceBar = GlanceBarConfig.fromJson(json.optJSONObject("glanceBar")),
                tips = TipsConfig.fromJson(json.optJSONObject("tips")),
                notifications = NotificationsConfig.fromJson(json.optJSONObject("notifications")),
                offers = OffersConfig.fromJson(json.optJSONObject("offers")),
                appLock = json.optJSONObject("appLock")?.let(AppLockConfig::fromJson),
                chatGpt = ChatGptConfig.fromJson(json.optJSONObject("chatGpt")),
                habits = HabitsConfig.fromJson(json.optJSONArray("habits")),
                profiles = json.optJSONArray("profiles")?.let(com.vkpdeveloper.ftw.profiles.Profile::listFromJson),
                ai = json.optJSONObject("ai")?.let(com.vkpdeveloper.ftw.ai.AiConfig::fromJson),
                privacy = json.optJSONObject("privacy")?.let(PrivacyConfig::fromJson),
                labs = json.optJSONObject("labs")?.let(LabsConfig::fromJson),
                companion = json.optJSONObject("companion")?.let(CompanionConfig::fromJson),
                updates = json.optJSONObject("updates")?.let(UpdatesConfig::fromJson),
                focus = json.optJSONObject("focus")?.let(FocusConfig::fromJson),
            )
        }
    }
}

data class ChatGptConfig(
    val enabled: Boolean = false,
    /** "fast" (default) or "chat": which model answers the assistant. */
    val assistantModel: String = "fast",
    /** The assistant reads its answers aloud. */
    val speakAnswers: Boolean = true,
    val model: String = "gpt-5.6-terra",
    val reasoningEffort: String = "medium",
    val botName: String = "Ponshi",
    val personaPreset: String = "ponshi",
    val customPersona: String = "",
    val userName: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("enabled", enabled)
        .put("assistantModel", assistantModel)
        .put("speakAnswers", speakAnswers)
        .put("model", model)
        .put("reasoningEffort", reasoningEffort)
        .put("botName", botName)
        .put("personaPreset", personaPreset)
        .put("customPersona", customPersona)
        .put("userName", userName)

    companion object {
        fun fromJson(json: JSONObject?): ChatGptConfig {
            if (json == null) return ChatGptConfig()
            return ChatGptConfig(
                enabled = json.optBoolean("enabled", false),
                assistantModel = json.optString("assistantModel", "fast").takeIf { it in setOf("fast", "chat") } ?: "fast",
                speakAnswers = json.optBoolean("speakAnswers", true),
                model = json.optString("model", "gpt-5.6-terra").ifBlank { "gpt-5.6-terra" },
                reasoningEffort = when (json.optString("reasoningEffort", "medium").lowercase()) {
                    "none" -> "none"
                    "minimal" -> "minimal"
                    "low" -> "low"
                    "high" -> "high"
                    "xhigh" -> "xhigh"
                    "max" -> "max"
                    "ultra" -> "ultra"
                    else -> "medium"
                },
                botName = json.optString("botName", "Ponshi").trim().take(40).ifBlank { "Ponshi" },
                personaPreset = json.optString("personaPreset", "ponshi").lowercase()
                    .takeIf {
                        it in setOf(
                            "ponshi", "bestie", "deadpan", "warm", "pragmatic",
                            "unhinged", "professional", "custom",
                        )
                    }
                    ?: "ponshi",
                customPersona = json.optString("customPersona").trim().take(500),
                userName = json.optString("userName").trim().take(60),
            )
        }
    }
}

data class HomeApp(
    val slot: Int,
    val label: String,
    val pkg: String,
    val className: String = "",
    val user: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("slot", slot)
        .put("label", label)
        .put("package", pkg)
        .put("className", className)
        .put("user", user)

    companion object {
        fun fromJson(json: JSONObject): HomeApp? {
            val slot = json.optInt("slot", 0)
            val pkg = json.optString("package", "")
            if (slot !in 1..8 || pkg.isBlank()) return null
            return HomeApp(
                slot = slot,
                label = json.optString("label", ""),
                pkg = pkg,
                className = json.optString("className", ""),
                user = json.optString("user", ""),
            )
        }
    }
}

data class HomeConfig(
    val appsNum: Int = 4,
    /** "start", "center", "end" — mapped to [Gravity]. */
    val alignment: String = "end",
    val bottomAlignment: Boolean = true,
    /** "on", "off", "date_only". */
    val dateTimeVisibility: String = "on",
    val showStatusBar: Boolean = false,
    /** "apps", "habits", "tasks", "off". Replaces the legacy hideHomeApps boolean. */
    val homeContent: String = "apps",
    /** Aesthetic dock clock when charging + physically landscape. */
    val dockMode: Boolean = false,
    val screenTimeEnabled: Boolean = true,
    /** The time, date and battery line at the top of home. */
    val timeLine: Boolean = !showStatusBar,
    val apps: List<HomeApp> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("appsNum", appsNum)
        .put("alignment", alignment)
        .put("bottomAlignment", bottomAlignment)
        .put("dateTimeVisibility", dateTimeVisibility)
        .put("showStatusBar", showStatusBar)
        .put("homeContent", homeContent)
        .put("dockMode", dockMode)
        .put("screenTimeEnabled", screenTimeEnabled)
        .put("timeLine", timeLine)
        .put("apps", JSONArray().apply { apps.forEach { put(it.toJson()) } })

    companion object {
        fun fromJson(json: JSONObject?): HomeConfig {
            if (json == null) return HomeConfig()
            val apps = json.optJSONArray("apps")?.let { array ->
                (0 until array.length()).mapNotNull { i ->
                    array.optJSONObject(i)?.let { HomeApp.fromJson(it) }
                }
            } ?: emptyList()
            val legacyHide = json.optBoolean("hideHomeApps", false)
            val showStatusBar = json.optBoolean("showStatusBar", false)
            return HomeConfig(
                appsNum = json.optInt("appsNum", 4).coerceIn(0, 8),
                alignment = json.optString("alignment", "end"),
                bottomAlignment = json.optBoolean("bottomAlignment", true),
                dateTimeVisibility = json.optString("dateTimeVisibility", "on"),
                showStatusBar = showStatusBar,
                // Prefer the new key; fall back to legacy hideHomeApps when absent.
                homeContent = json.optString(
                    "homeContent",
                    if (legacyHide) "off" else "apps",
                ),
                dockMode = json.optBoolean("dockMode", false),
                screenTimeEnabled = json.optBoolean("screenTimeEnabled", true),
                // Files from before the line had it on wherever the status bar was off.
                timeLine = json.optBoolean("timeLine", !showStatusBar),
                apps = apps,
            )
        }

        fun gravityToString(value: Int): String = when (value) {
            Gravity.START -> "start"
            Gravity.CENTER -> "center"
            else -> "end"
        }

        fun stringToGravity(value: String): Int = when (value.lowercase()) {
            "start" -> Gravity.START
            "center" -> Gravity.CENTER
            else -> Gravity.END
        }

        fun dateTimeToString(value: Int): String = when (value) {
            Constants.DateTime.OFF -> "off"
            Constants.DateTime.DATE_ONLY -> "date_only"
            else -> "on"
        }

        fun stringToDateTime(value: String): Int = when (value.lowercase()) {
            "off" -> Constants.DateTime.OFF
            "date_only" -> Constants.DateTime.DATE_ONLY
            else -> Constants.DateTime.ON
        }

        fun homeContentToString(value: Int): String = when (value) {
            Constants.HomeContent.HABITS -> "habits"
            Constants.HomeContent.TASKS -> "tasks"
            Constants.HomeContent.OFF -> "off"
            else -> "apps"
        }

        fun stringToHomeContent(value: String): Int = when (value.lowercase()) {
            "habits" -> Constants.HomeContent.HABITS
            "tasks" -> Constants.HomeContent.TASKS
            "off" -> Constants.HomeContent.OFF
            else -> Constants.HomeContent.APPS
        }
    }
}

data class AppearanceConfig(
    /** "system", "light", "dark". */
    val theme: String = "dark",
    val textSizeScale: Float = Constants.TextSize.FOUR,
    val autoShowKeyboard: Boolean = true,
    /** Launcher-wide typeface id, e.g. "system", "inter", "jetbrains_mono". */
    val font: String = "system",
    /** Launcher-wide text color ("ink") id, e.g. "paper", "rose", "matrix". */
    val ink: String = "paper",
    /** Launcher look id: "paper" (flat) or "glass". */
    val style: String = "paper",
    /** Glass blur: "off", "low", "medium" or "high". Only Glass uses it. */
    val blur: String = "medium",
    /** The music line above home's dock. Off until turned on in Appearance. */
    val nowPlaying: Boolean = false,
    /** Home lines above the dock. On by default; each still needs its access granted. */
    val nextEvent: Boolean = true,
    val ordersAndRides: Boolean = true,
    val liveUpdates: Boolean = true,
    /** Display currency (code + symbol + name). Blank code = detect from locale. */
    val currency: CurrencyConfig = CurrencyConfig(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("theme", theme)
        .put("textSizeScale", textSizeScale.toDouble())
        .put("autoShowKeyboard", autoShowKeyboard)
        .put("font", font)
        .put("ink", ink)
        .put("style", style)
        .put("blur", blur)
        .put("nowPlaying", nowPlaying)
        .put("nextEvent", nextEvent)
        .put("ordersAndRides", ordersAndRides)
        .put("liveUpdates", liveUpdates)
        .put("currency", currency.toJson())

    companion object {
        fun fromJson(json: JSONObject?): AppearanceConfig {
            if (json == null) return AppearanceConfig()
            return AppearanceConfig(
                theme = json.optString("theme", "dark"),
                textSizeScale = json.optDouble("textSizeScale", Constants.TextSize.FOUR.toDouble()).toFloat(),
                autoShowKeyboard = json.optBoolean("autoShowKeyboard", true),
                font = json.optString("font", "system").ifBlank { "system" },
                ink = json.optString("ink", "paper").ifBlank { "paper" },
                style = json.optString("style", "paper").ifBlank { "paper" },
                blur = json.optString("blur", "medium").ifBlank { "medium" },
                nowPlaying = json.optBoolean("nowPlaying", false),
                nextEvent = json.optBoolean("nextEvent", true),
                ordersAndRides = json.optBoolean("ordersAndRides", true),
                liveUpdates = json.optBoolean("liveUpdates", true),
                currency = CurrencyConfig.fromJson(json.opt("currency")),
            )
        }

        fun themeToString(value: Int): String = when (value) {
            AppCompatDelegate.MODE_NIGHT_NO -> "light"
            AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM -> "system"
            else -> "dark"
        }

        fun stringToTheme(value: String): Int = when (value.lowercase()) {
            "light" -> AppCompatDelegate.MODE_NIGHT_NO
            "system" -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            else -> AppCompatDelegate.MODE_NIGHT_YES
        }
    }
}

/**
 * Display currency persisted in config.json. The [code] drives behaviour; [symbol]
 * and [name] are stored alongside so the config is self-describing and survives
 * even if the app's built-in currency table changes. Blank [code] = detect from
 * device locale on first run.
 */
data class CurrencyConfig(
    val code: String = "",
    val symbol: String = "",
    val name: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("code", code)
        .put("symbol", symbol)
        .put("name", name)

    companion object {
        fun fromJson(value: Any?): CurrencyConfig = when (value) {
            is JSONObject -> CurrencyConfig(
                code = value.optString("code", ""),
                symbol = value.optString("symbol", ""),
                name = value.optString("name", ""),
            )
            // Backward-compat: older configs stored the bare ISO code as a string.
            is String -> CurrencyConfig(code = value)
            else -> CurrencyConfig()
        }
    }
}

data class GlanceBarConfig(
    val showBattery: Boolean = true,
    val showSpend: Boolean = true,
    val showAlarm: Boolean = true,
    val showSteps: Boolean = false,
    /** One-time codes from SMS, shown for 10 minutes. On by default; does nothing without SMS access. */
    val showCodes: Boolean = true,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val itemOrder: List<String> = listOf("battery", "spend", "alarm", "steps"),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("showBattery", showBattery)
        .put("showSpend", showSpend)
        .put("showAlarm", showAlarm)
        .put("showSteps", showSteps)
        .put("showCodes", showCodes)
        .put("offsetX", offsetX.toDouble())
        .put("offsetY", offsetY.toDouble())
        .put("itemOrder", JSONArray(itemOrder))

    companion object {
        private val DEFAULT_ORDER = listOf("battery", "spend", "alarm", "steps")

        fun fromJson(json: JSONObject?): GlanceBarConfig {
            if (json == null) return GlanceBarConfig()
            val orderArray = json.optJSONArray("itemOrder")
            val itemOrder = if (orderArray != null) {
                (0 until orderArray.length()).map { orderArray.getString(it) }
            } else {
                DEFAULT_ORDER
            }
            return GlanceBarConfig(
                showBattery = json.optBoolean("showBattery", true),
                showSpend = json.optBoolean("showSpend", true),
                showAlarm = json.optBoolean("showAlarm", true),
                showSteps = json.optBoolean("showSteps", false),
                showCodes = json.optBoolean("showCodes", true),
                offsetX = json.optDouble("offsetX", 0.0).toFloat(),
                offsetY = json.optDouble("offsetY", 0.0).toFloat(),
                itemOrder = itemOrder,
            )
        }
    }
}

data class GesturesConfig(
    /** "search", "notifications". */
    val swipeDownAction: String = "notifications",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("swipeDownAction", swipeDownAction)

    companion object {
        fun fromJson(json: JSONObject?): GesturesConfig {
            if (json == null) return GesturesConfig()
            return GesturesConfig(
                swipeDownAction = json.optString("swipeDownAction", "notifications"),
            )
        }

        fun swipeDownActionToString(value: Int): String = when (value) {
            Constants.SwipeDownAction.SEARCH -> "search"
            else -> "notifications"
        }

        fun stringToSwipeDownAction(value: String): Int = when (value.lowercase()) {
            "search" -> Constants.SwipeDownAction.SEARCH
            else -> Constants.SwipeDownAction.NOTIFICATIONS
        }
    }
}

data class SearchConfig(
    val shortcutsEnabled: Boolean = true,
    val shortcutScope: String = SHORTCUT_SCOPE_ALL,
    val disabledShortcutPackages: List<String> = emptyList(),
    val enabledShortcutPackages: List<String> = emptyList(),
    /** Search types turned off. A file from before this field has none: everything on. */
    val typesOff: Set<SearchType> = emptySet(),
    /** Order results by what you open. The counts themselves are app state, never in this file. */
    val learn: Boolean = true,
    /** The empty drawer shows a few likely next picks instead of everything. */
    val suggest: Boolean = false,
    /** Count apps opened outside FTW, when usage access is granted. */
    val countAllOpens: Boolean = false,
    /** Result ids listed first whenever they match. */
    val pinned: List<String> = emptyList(),
    /** Result ids that never rise by usage or show as suggestions. */
    val neverSuggest: List<String> = emptyList(),
    /** What Enter does. A file from before this field reads as the smart action. */
    val enterKey: EnterKey = EnterKey.SMART,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("shortcutsEnabled", shortcutsEnabled)
        .put("shortcutScope", shortcutScope)
        .put("disabledShortcutPackages", JSONArray().apply { disabledShortcutPackages.forEach { put(it) } })
        .put("enabledShortcutPackages", JSONArray().apply { enabledShortcutPackages.forEach { put(it) } })
        .put("typesOff", JSONArray(typesOff.map { it.id }.sorted()))
        .put("learn", learn)
        .put("suggest", suggest)
        .put("countAllOpens", countAllOpens)
        .put("pinned", JSONArray().apply { pinned.forEach { put(it) } })
        .put("neverSuggest", JSONArray().apply { neverSuggest.forEach { put(it) } })
        .put("enterKey", enterKey.id)

    companion object {
        const val SHORTCUT_SCOPE_ALL = "all"
        const val SHORTCUT_SCOPE_SELECTED = "selected"

        private fun strings(json: JSONObject, key: String): List<String> =
            json.optJSONArray(key)?.let { array ->
                List(array.length()) { index -> array.optString(index) }
                    .filter { it.isNotBlank() }
                    .distinct()
                    .sorted()
            } ?: emptyList()

        fun fromJson(json: JSONObject?): SearchConfig {
            if (json == null) return SearchConfig()
            val disabled = strings(json, "disabledShortcutPackages")
            val enabled = strings(json, "enabledShortcutPackages")
            val scope = when (json.optString("shortcutScope", SHORTCUT_SCOPE_ALL)) {
                SHORTCUT_SCOPE_SELECTED -> SHORTCUT_SCOPE_SELECTED
                else -> SHORTCUT_SCOPE_ALL
            }
            return SearchConfig(
                shortcutsEnabled = json.optBoolean("shortcutsEnabled", true),
                shortcutScope = scope,
                disabledShortcutPackages = disabled,
                enabledShortcutPackages = enabled,
                typesOff = json.optJSONArray("typesOff")?.let { array ->
                    List(array.length()) { index -> SearchType.from(array.optString(index)) }.filterNotNull().toSet()
                } ?: emptySet(),
                learn = json.optBoolean("learn", true),
                suggest = json.optBoolean("suggest", false),
                countAllOpens = json.optBoolean("countAllOpens", false),
                pinned = strings(json, "pinned"),
                neverSuggest = strings(json, "neverSuggest"),
                enterKey = EnterKey.from(json.optString("enterKey", EnterKey.SMART.id)),
            )
        }
    }
}

/**
 * User-facing toggle for the daily launcher tip dialog. Lives under
 * `tips` in `config.json` so it can be edited or shared across devices.
 */
data class TipsConfig(
    val enabled: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("enabled", enabled)

    companion object {
        fun fromJson(json: JSONObject?): TipsConfig {
            if (json == null) return TipsConfig()
            return TipsConfig(
                enabled = json.optBoolean("enabled", true),
            )
        }
    }
}

/**
 * Settings > Computers: the master switch and what paired computers may see.
 * Paired computers and keys are app state and never land here.
 */
data class CompanionConfig(
    val enabled: Boolean = false,
    val notifications: Boolean = false,
    /** Packages whose notifications stay on the phone. Empty means every app. */
    val notificationsOff: List<String> = emptyList(),
    val calls: Boolean = false,
    val photos: Boolean = false,
    val screenTime: Boolean = false,
    /** Nearby: the Bluetooth beacon for paired computers. */
    val nearby: Boolean = false,
    val files: Boolean = false,
    val clipboard: Boolean = true,
    /** Computers go quiet while the phone is on Do Not Disturb. */
    val dndSync: Boolean = true,
    /** Computers still show what Do Not Disturb silences; only while [dndSync] is off. */
    val notifyDuringDnd: Boolean = false,
    val camera: Boolean = true,
    /** Text messages and picture texts. Full build only. */
    val texts: Boolean = false,
    /** Call history. Full build only. */
    val callLog: Boolean = false,
    /** Show agent activity: the status bar chip while an AI agent uses the phone. Full build only. */
    val agentActivity: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("enabled", enabled)
        .put("notifications", notifications)
        .put("notificationsOff", JSONArray(notificationsOff))
        .put("calls", calls)
        .put("photos", photos)
        .put("screenTime", screenTime)
        .put("nearby", nearby)
        .put("files", files)
        .put("clipboard", clipboard)
        .put("dndSync", dndSync)
        .put("notifyDuringDnd", notifyDuringDnd)
        .put("camera", camera)
        .put("texts", texts)
        .put("callLog", callLog)
        .put("agentActivity", agentActivity)

    companion object {
        fun fromJson(json: JSONObject): CompanionConfig = CompanionConfig(
            enabled = json.optBoolean("enabled", false),
            notifications = json.optBoolean("notifications", false),
            notificationsOff = json.optJSONArray("notificationsOff")?.let { array ->
                List(array.length()) { array.optString(it) }
            }.orEmpty().filter { it.isNotBlank() }.distinct().sorted(),
            calls = json.optBoolean("calls", false),
            photos = json.optBoolean("photos", false),
            screenTime = json.optBoolean("screenTime", false),
            nearby = json.optBoolean("nearby", false),
            files = json.optBoolean("files", false),
            // Missing in configs from before the switch: copies were always shared then.
            clipboard = json.optBoolean("clipboard", true),
            // Missing in configs from before the switches: computers always went quiet then.
            dndSync = json.optBoolean("dndSync", true),
            notifyDuringDnd = json.optBoolean("notifyDuringDnd", false),
            // Missing in configs from before the switch: the camera was always offered then.
            camera = json.optBoolean("camera", true),
            texts = json.optBoolean("texts", false),
            callLog = json.optBoolean("callLog", false),
            // Missing in configs from before the switch: on is the default.
            agentActivity = json.optBoolean("agentActivity", true),
        )
    }
}

/** Settings > Labs: experiments that are off until turned on. */
data class LabsConfig(
    val widgets: Boolean = false,
    /** Show pointer: a pointer where an AI agent taps, swipes and types. Full build only. */
    val agentPointer: Boolean = false,
    /** Dev Mode: agents install, test and read crashes of apps they build. Full build only. */
    val devMode: Boolean = false,
    /** Dev Mode's test apps, by package. */
    val devApps: List<String> = emptyList(),
    /** Dev Mode's debugging lane (Wireless debugging, Android 12+). */
    val devShell: Boolean = false,
    /** Dev Mode's test display: runs on a screen of their own, off the phone's (Android 11+). */
    val devDisplay: Boolean = false,
    /** Multi test display: each agent's run gets its own test display, up to five at once, instead of one in all. */
    val devMultiDisplay: Boolean = false,
    /** Background runs: an agent told to work in the background uses a hidden display of its own, in any app but payment apps. Full build only. */
    val backgroundRuns: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("widgets", widgets)
        .put("agentPointer", agentPointer)
        .put("devMode", devMode)
        .put("devApps", JSONArray(devApps.sorted()))
        .put("devShell", devShell)
        .put("devDisplay", devDisplay)
        .put("devMultiDisplay", devMultiDisplay)
        .put("backgroundRuns", backgroundRuns)

    companion object {
        fun fromJson(json: JSONObject): LabsConfig = LabsConfig(
            widgets = json.optBoolean("widgets", false),
            agentPointer = json.optBoolean("agentPointer", false),
            devMode = json.optBoolean("devMode", false),
            devApps = json.optJSONArray("devApps")?.let { list ->
                (0 until list.length()).mapNotNull { list.optString(it).trim().takeIf { name -> DEV_PACKAGE.matches(name) } }.distinct()
            }.orEmpty(),
            devShell = json.optBoolean("devShell", false),
            devDisplay = json.optBoolean("devDisplay", false),
            devMultiDisplay = json.optBoolean("devMultiDisplay", false),
            backgroundRuns = json.optBoolean("backgroundRuns", false),
        )

        /** A package name, as config.json may hold one. */
        private val DEV_PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
    }
}

/** Settings > Updates (full build): look for a new version on its own. */
data class UpdatesConfig(
    val checkAutomatically: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("checkAutomatically", checkAutomatically)

    companion object {
        fun fromJson(json: JSONObject): UpdatesConfig = UpdatesConfig(
            checkAutomatically = json.optBoolean("checkAutomatically", true),
        )
    }
}

/** Settings > Focus: which apps deep mode blocks, and the length it starts with. */
data class FocusConfig(
    val blockedApps: List<String> = com.vkpdeveloper.ftw.helper.DeepModeApps.clean(com.vkpdeveloper.ftw.helper.DeepModeApps.DEFAULT),
    val defaultMinutes: Int = com.vkpdeveloper.ftw.helper.DeepModeTime.DEFAULT_MINUTES,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("blockedApps", JSONArray(blockedApps))
        .put("defaultMinutes", defaultMinutes)

    companion object {
        fun fromJson(json: JSONObject): FocusConfig {
            val apps = json.optJSONArray("blockedApps")?.let { array ->
                com.vkpdeveloper.ftw.helper.DeepModeApps.clean(List(array.length()) { array.optString(it) })
            }
            return FocusConfig(
                blockedApps = apps ?: FocusConfig().blockedApps,
                defaultMinutes = com.vkpdeveloper.ftw.helper.DeepModeTime.defaultLength(
                    json.optInt("defaultMinutes", com.vkpdeveloper.ftw.helper.DeepModeTime.DEFAULT_MINUTES),
                ),
            )
        }
    }
}

/** Settings > System > Share anonymous usage. */
data class PrivacyConfig(
    val shareUsage: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("shareUsage", shareUsage)

    companion object {
        fun fromJson(json: JSONObject): PrivacyConfig = PrivacyConfig(
            shareUsage = json.optBoolean("shareUsage", true),
        )
    }
}

data class NotificationsConfig(
    /** Hide notifications Do Not Disturb silences until it ends. Off by default. */
    val hideDuringDnd: Boolean = false,
    /** Keep notifications hidden until the shade is pulled down. Off by default. */
    val onlyInShade: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("hideDuringDnd", hideDuringDnd)
        .put("onlyInShade", onlyInShade)

    companion object {
        fun fromJson(json: JSONObject?): NotificationsConfig {
            if (json == null) return NotificationsConfig()
            return NotificationsConfig(
                hideDuringDnd = json.optBoolean("hideDuringDnd", false),
                onlyInShade = json.optBoolean("onlyInShade", false),
            )
        }
    }
}

/**
 * Settings > Offers: whether ads from shopping and food apps are held, and
 * what the user taught from the Today list. Corrections carry a package and a
 * channel id or a title with its numbers removed, never a whole notification.
 */
data class OffersConfig(
    val enabled: Boolean = false,
    val corrections: List<OfferCorrection> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("enabled", enabled)
        .put("corrections", OfferCorrection.listToJson(corrections))

    companion object {
        fun fromJson(json: JSONObject?): OffersConfig {
            if (json == null) return OffersConfig()
            return OffersConfig(
                enabled = json.optBoolean("enabled", false),
                corrections = OfferCorrection.listFromJson(json.optJSONArray("corrections")),
            )
        }
    }
}

/** Settings > System > App lock: the master switch and the apps that ask for a fingerprint. */
data class AppLockConfig(
    val enabled: Boolean = false,
    val packages: List<String> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("enabled", enabled)
        .put("packages", JSONArray(packages))

    companion object {
        fun fromJson(json: JSONObject): AppLockConfig = AppLockConfig(
            enabled = json.optBoolean("enabled", false),
            packages = json.optJSONArray("packages")?.let { array ->
                List(array.length()) { array.optString(it) }
            }.orEmpty().filter { it.isNotBlank() }.distinct().sorted(),
        )
    }
}
