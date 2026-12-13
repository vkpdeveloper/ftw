package com.vkpdeveloper.ftw.data

/**
 * What Enter does in search, set in Settings > Search > Enter key. Stored in
 * Prefs and mirrored to `config.json`; an unknown or missing id reads as
 * [SMART], so old configs keep today's behaviour.
 */
enum class EnterKey(val id: String, val label: String) {
    SMART("smart", "Smart action"),
    FIRST("first", "Open first result"),
    NOTHING("nothing", "Nothing"),
    ;

    companion object {
        fun from(id: String?): EnterKey = entries.firstOrNull { it.id == id } ?: SMART
    }
}
