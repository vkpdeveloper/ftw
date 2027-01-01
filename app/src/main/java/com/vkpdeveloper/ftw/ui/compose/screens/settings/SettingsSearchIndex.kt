package com.vkpdeveloper.ftw.ui.compose.screens.settings

import com.vkpdeveloper.ftw.helper.SearchMatcher

/**
 * ftw's own settings, as drawer search and the Settings view's dock pill find
 * them: every page and its main rows, each opening the page it lives on. Keep
 * in step with the pages when a row is added, renamed or moved.
 */
object SettingsSearchIndex {
    class Entry(val label: String, val pane: SettingsPane, val keywords: List<String> = emptyList()) {
        /** Where the row lives, shown under it: "Settings › Appearance". */
        val place: String get() = trail(pane)

        /** The name and keywords, normalized once instead of on every letter typed. */
        internal val texts: List<SearchMatcher.Prepared> by lazy(LazyThreadSafetyMode.PUBLICATION) {
            (listOf(label) + keywords).map { SearchMatcher.Prepared(it) }
        }
    }

    private fun trail(pane: SettingsPane): String =
        generateSequence(pane) { it.parent }.toList().asReversed().joinToString(" › ") { TITLES[it] ?: "" }

    /** Each page's title as its page shows it. Pages titled by what they show (a habit, a profile, a computer) have none. */
    private val TITLES = mapOf(
        SettingsPane.MAIN to "Settings",
        SettingsPane.PROFILES to "Profiles",
        SettingsPane.APPEARANCE to "Appearance",
        SettingsPane.SEARCH to "Search",
        SettingsPane.SEARCH_TYPES to "More result types",
        SettingsPane.SEARCH_SHORTCUTS to "Shortcuts from",
        SettingsPane.HABITS to "Habits",
        SettingsPane.NEW_HABIT to "New habit",
        SettingsPane.FINANCE to "Finance",
        SettingsPane.SPENDING to "Spending",
        SettingsPane.BUDGET to "Budget",
        SettingsPane.SUBSCRIPTIONS to "Subscriptions",
        SettingsPane.CURRENCY to "Currency",
        SettingsPane.AI to "Ponshi",
        SettingsPane.AI_SCOPES to "What Ponshi can use",
        SettingsPane.AI_ADVANCED to "Advanced",
        SettingsPane.FOCUS to "Focus",
        SettingsPane.FOCUS_APPS to "Blocked apps",
        SettingsPane.SETUP to "Permissions",
        SettingsPane.SPEND_WIZARD to "Spending tracker",
        SettingsPane.BACKUP to "Backup",
        SettingsPane.NOTIFICATIONS to "Notifications",
        SettingsPane.OFFERS to "Quiet promotions",
        SettingsPane.COMPUTERS to "Computers",
        SettingsPane.PAIR_COMPUTER to "Pair a computer",
        SettingsPane.COMPUTER_NOTIFICATIONS to "Notifications",
        SettingsPane.PHONE_CONTROL to "Control from computers",
        SettingsPane.SYSTEM to "Advanced",
        SettingsPane.PAUSED_APPS to "Paused apps",
        SettingsPane.APP_LOCK to "App lock",
        SettingsPane.UPDATES to "Updates",
        SettingsPane.LABS to "Labs",
        SettingsPane.ABOUT to "About CalmOS",
        SettingsPane.PRIVACY to "Privacy",
    )

    val ENTRIES = listOf(
        // Pages, found from Settings itself.
        Entry("Profiles", SettingsPane.PROFILES, listOf("profile", "work", "focus")),
        Entry("Appearance", SettingsPane.APPEARANCE, listOf("look", "style")),
        Entry("Search settings", SettingsPane.SEARCH),
        Entry("Double-tap to lock", SettingsPane.MAIN, listOf("double tap", "lock screen", "gesture")),
        Entry("Habits", SettingsPane.HABITS, listOf("habit", "routine", "streak")),
        Entry("Finance", SettingsPane.FINANCE, listOf("money", "expenses")),
        Entry("Ponshi", SettingsPane.AI, listOf("ai", "chatgpt", "assistant", "bot")),
        Entry("Permissions", SettingsPane.SETUP, listOf("setup", "access", "grants")),
        Entry("Backup", SettingsPane.BACKUP, listOf("google drive", "restore", "back up")),
        Entry("Notifications", SettingsPane.NOTIFICATIONS, listOf("alerts", "notification rules")),
        Entry("Quiet promotions", SettingsPane.OFFERS, listOf("offers", "ads", "sales", "promotions")),
        Entry("Computers", SettingsPane.COMPUTERS, listOf("desktop", "laptop", "mac", "pc", "pair")),
        Entry("Advanced", SettingsPane.SYSTEM, listOf("system", "repair")),
        Entry("Labs", SettingsPane.LABS, listOf("experiments", "experimental", "beta", "try out")),
        // Labs: the switch moved there from Settings' first page.
        Entry("Widgets", SettingsPane.LABS, listOf("labs", "widget", "home screen widgets")),
        Entry("About CalmOS", SettingsPane.ABOUT, listOf("about", "version", "help")),
        // Appearance
        Entry("Font", SettingsPane.APPEARANCE, listOf("typeface", "letters")),
        Entry("Style", SettingsPane.APPEARANCE, listOf("solid", "glass", "paper", "wallpaper")),
        Entry("Ink", SettingsPane.APPEARANCE, listOf("text color", "text colour", "color", "colour", "white")),
        Entry("Text size", SettingsPane.APPEARANCE, listOf("font size", "bigger text", "smaller text")),
        Entry("Time and battery on home", SettingsPane.APPEARANCE, listOf("clock", "date", "battery")),
        Entry("Status bar", SettingsPane.APPEARANCE, listOf("clock", "battery icon")),
        Entry("Bedside clock", SettingsPane.APPEARANCE, listOf("dock mode", "charging", "nightstand", "night clock")),
        Entry("Now playing", SettingsPane.APPEARANCE, listOf("music", "song")),
        Entry("Next event", SettingsPane.APPEARANCE, listOf("calendar", "meeting")),
        Entry("Orders and rides", SettingsPane.APPEARANCE, listOf("delivery", "cab", "uber")),
        Entry("Live updates", SettingsPane.APPEARANCE, listOf("download", "progress")),
        // Notifications
        Entry("Sign-in codes", SettingsPane.NOTIFICATIONS, listOf("otp", "code", "verification")),
        Entry("Hide notifications during Do Not Disturb", SettingsPane.NOTIFICATIONS, listOf("dnd", "do not disturb")),
        Entry("Show notifications only in the shade", SettingsPane.NOTIFICATIONS, listOf("shade", "quiet home")),
        // Search
        Entry("Keyboard opens with search", SettingsPane.SEARCH, listOf("keyboard", "auto keyboard")),
        Entry("Find people", SettingsPane.SEARCH, listOf("contacts", "people")),
        Entry("App shortcuts", SettingsPane.SEARCH, listOf("shortcuts")),
        Entry("Shortcuts from", SettingsPane.SEARCH_SHORTCUTS, listOf("app shortcuts", "shortcut apps")),
        Entry("Search results", SettingsPane.SEARCH, listOf("search in", "search types", "phone controls", "calculator")),
        Entry("More result types", SettingsPane.SEARCH_TYPES, listOf("quick logs", "time zones", "clipboard", "subscriptions", "phone numbers")),
        Entry("Enter does", SettingsPane.SEARCH, listOf("enter key", "return key", "smart action")),
        Entry("Open the only match", SettingsPane.SEARCH, listOf("auto open", "auto launch")),
        Entry("Enter logs a spend", SettingsPane.SEARCH, listOf("spend on enter")),
        Entry("Enter searches the web", SettingsPane.SEARCH, listOf("web search", "google")),
        // Habits
        Entry("New habit", SettingsPane.NEW_HABIT, listOf("add habit")),
        // Finance
        Entry("Spending", SettingsPane.SPENDING, listOf("spends", "expenses", "spent")),
        Entry("Last month's report", SettingsPane.SPENDING, listOf("monthly report")),
        Entry("Spending tracker", SettingsPane.SPEND_WIZARD, listOf("bank sms", "track spends")),
        Entry("Budget", SettingsPane.BUDGET, listOf("monthly plan", "income", "rent", "savings goal")),
        Entry("Investment reminder", SettingsPane.BUDGET, listOf("invest", "sip")),
        Entry("Subscriptions", SettingsPane.SUBSCRIPTIONS, listOf("netflix", "renewals")),
        Entry("Currency", SettingsPane.CURRENCY, listOf("rupee", "dollar", "euro", "money symbol")),
        Entry("Hide amounts", SettingsPane.FINANCE, listOf("privacy", "blur")),
        // AI
        Entry("Phone assistant", SettingsPane.AI, listOf("assistant", "voice")),
        Entry("Speak answers", SettingsPane.AI, listOf("voice", "talk", "read aloud", "assistant")),
        Entry("Answers", SettingsPane.AI, listOf("thinking", "quick", "thorough")),
        Entry("Model", SettingsPane.AI_ADVANCED, listOf("ai model", "reasoning")),
        Entry("Assistant model", SettingsPane.AI_ADVANCED),
        Entry("What Ponshi can use", SettingsPane.AI_SCOPES, listOf("ai access", "ai permissions", "what ai can use")),
        Entry("Rename Ponshi", SettingsPane.AI, listOf("bot name", "meet your bot", "meet ponshi")),
        Entry("Ponshi's personality", SettingsPane.AI, listOf("voice", "persona", "your bot")),
        // Permissions
        Entry("Home app", SettingsPane.SETUP, listOf("default launcher", "launcher")),
        Entry("Bank SMS", SettingsPane.SETUP, listOf("sms", "bank texts")),
        Entry("Show over apps", SettingsPane.SETUP, listOf("overlay", "pop-up")),
        Entry("Run in background", SettingsPane.SETUP, listOf("battery optimization")),
        Entry("Accessibility access", SettingsPane.SETUP, listOf("accessibility")),
        // About
        Entry("Show the tour again", SettingsPane.ABOUT, listOf("tour", "tips", "help")),
        Entry("Daily tip", SettingsPane.ABOUT, listOf("tips")),
        Entry("Source code", SettingsPane.ABOUT, listOf("github", "open source")),
        Entry("Privacy", SettingsPane.PRIVACY, listOf("data", "what leaves the phone")),
        Entry("Share anonymous usage", SettingsPane.PRIVACY, listOf("analytics", "usage data", "privacy", "telemetry")),
        // Backup
        Entry("Back up now", SettingsPane.BACKUP),
        Entry("Daily backup", SettingsPane.BACKUP),
        // Computers
        Entry("Remote", SettingsPane.COMPUTERS, listOf("remote", "slides", "presenter", "media")),
        Entry("Camera", SettingsPane.COMPUTERS, listOf("webcam", "scan", "document scanner", "phone camera")),
        Entry("Pair a computer", SettingsPane.PAIR_COMPUTER, listOf("pair", "qr code", "add computer")),
        Entry("Notifications on computers", SettingsPane.COMPUTER_NOTIFICATIONS, listOf("computer notifications")),
        Entry("Control from computers", SettingsPane.PHONE_CONTROL, listOf("screen sharing", "mirror", "control phone")),
        // Focus
        Entry("Focus", SettingsPane.FOCUS, listOf("deep mode", "deep mode length", "focus history", "default length", "allow messaging")),
        Entry("Deep mode blocked apps", SettingsPane.FOCUS_APPS, listOf("blocked apps", "distracting apps")),
        Entry("Paused apps", SettingsPane.PAUSED_APPS, listOf("pause", "block apps")),
        // Advanced
        Entry("Storage folder", SettingsPane.SYSTEM, listOf("folder", "files", "storage", "config")),
        Entry("Reload settings file", SettingsPane.SYSTEM, listOf("load from files", "reload config", "config.json", "import")),
        Entry("Rebuild money history", SettingsPane.SYSTEM, listOf("rebuild from files", "rebuild money", "repair spends")),
    ) + listOfNotNull(
        // Only the full build updates itself.
        Entry("Updates", SettingsPane.UPDATES, listOf("update", "new version", "upgrade", "check for updates"))
            .takeIf { com.vkpdeveloper.ftw.update.Updates.SUPPORTED },
        // Only the full build lets AI agents use the phone; each computer's page has the switch.
        Entry("AI agents", SettingsPane.PHONE_CONTROL, listOf("agent", "mcp", "ai control", "automation"))
            .takeIf { com.vkpdeveloper.ftw.BuildConfig.PHONE_SYNC_FULL },
        Entry("Show pointer", SettingsPane.LABS, listOf("pointer", "cursor", "agent pointer", "show taps", "where the agent taps"))
            .takeIf { com.vkpdeveloper.ftw.BuildConfig.PHONE_SYNC_FULL },
        Entry("Background runs", SettingsPane.LABS, listOf("background", "hidden display", "agent in background", "hidden screen", "work in background"))
            .takeIf { com.vkpdeveloper.ftw.BuildConfig.PHONE_SYNC_FULL },
        Entry("Dev Mode", SettingsPane.LABS, listOf("developer", "app testing", "test my app", "install apk", "adb", "wireless debugging", "debugging lane"))
            .takeIf { com.vkpdeveloper.ftw.BuildConfig.PHONE_SYNC_FULL },
        Entry("Inspect test apps", SettingsPane.LABS, listOf("inspect", "layout inspector", "accessibility check", "view ids", "element ids", "tap target", "content description", "test tags"))
            .takeIf { com.vkpdeveloper.ftw.BuildConfig.PHONE_SYNC_FULL },
        Entry("Recordings", SettingsPane.LABS, listOf("screen recording", "record screen", "record while testing", "test video", "screen recorder"))
            .takeIf { com.vkpdeveloper.ftw.BuildConfig.PHONE_SYNC_FULL },
        Entry("Test switches", SettingsPane.LABS, listOf("dark mode test", "font scale", "display size", "density", "app language", "animation scale", "pointer location", "don't keep activities", "layout bounds"))
            .takeIf { com.vkpdeveloper.ftw.BuildConfig.PHONE_SYNC_FULL },
        Entry("Show agent activity", SettingsPane.PHONE_CONTROL, listOf("live update", "status bar", "chip", "agent indicator", "agent notification"))
            .takeIf { com.vkpdeveloper.ftw.BuildConfig.PHONE_SYNC_FULL },
    )

    /**
     * Works out every entry's texts ahead of the first letter typed: [find]
     * runs on the main thread. Their parts too, which two letters ask for.
     */
    fun prewarm() {
        for (entry in ENTRIES) entry.texts.forEach { it.partsAcronym }
    }

    /**
     * [entries] matching [query] by name or keyword, best match first; ties
     * keep the index order. Nothing for a blank query.
     */
    fun find(query: String, entries: List<Entry> = ENTRIES): List<Entry> {
        val prepared = SearchMatcher.Prepared(query)
        if (prepared.normalized.isEmpty()) return emptyList()
        return entries
            .map { entry -> entry to entry.texts.maxOf { SearchMatcher.matchScore(prepared, it) } }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }
            .map { it.first }
    }
}
