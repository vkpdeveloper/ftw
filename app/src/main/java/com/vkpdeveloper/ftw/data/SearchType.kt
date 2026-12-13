package com.vkpdeveloper.ftw.data

/**
 * A kind of drawer search result, or a thing search does on Enter, that can
 * be turned off in Settings > Search. Stored as the off set (see
 * [Prefs.searchTypesOff]) so a new type, and every type in an old config,
 * starts on. Apps are always searched; app shortcuts keep their own switch.
 */
enum class SearchType(val id: String, val label: String, val inResults: Boolean = true) {
    LINKS("links", "Saved links"),
    PINNED("pinned", "Pinned shortcuts"),
    PEOPLE("people", "Find people"),
    SETTINGS("settings", "Settings pages"),
    CONTROLS("controls", "Phone controls"),
    CALCULATOR("calculator", "Calculator"),
    CURRENCY("currency", "Currency"),
    TIME_ZONES("time_zones", "Time zones"),
    DATES("dates", "Dates"),
    QUICK_LOGS("quick_logs", "Quick logs"),
    SAVE_LINK("save_link", "Save link"),
    PHONE_NUMBERS("phone_numbers", "Phone numbers"),
    AI_CHATS("ai_chats", "Ponshi chats"),
    CLIPBOARD("clipboard", "Clipboard"),
    SUBSCRIPTIONS("subscriptions", "Subscriptions"),
    AUTO_OPEN("auto_open", "Open the only match", inResults = false),
    SPEND_ON_ENTER("spend_on_enter", "Enter logs a spend", inResults = false),
    WEB_ON_ENTER("web_on_enter", "Enter searches the web", inResults = false),
    ;

    companion object {
        fun from(id: String): SearchType? = entries.firstOrNull { it.id == id }
    }
}
