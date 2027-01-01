package com.vkpdeveloper.ftw.helper

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import com.vkpdeveloper.ftw.data.SettingsItem
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SettingsSearchIndex

object SettingsHelper {
    /**
     * Marks the "App lock" result. It is never started as an activity: the
     * drawer hands it to home, which opens Settings and asks for the
     * fingerprint before the page shows.
     */
    const val ACTION_OPEN_APP_LOCK = "com.vkpdeveloper.ftw.action.OPEN_APP_LOCK"

    @Volatile private var cachedSettings: List<SettingsItem>? = null
    @Volatile private var trie: SettingsTrie? = null

    /** A setting with its name and keywords normalized once, not per keystroke. */
    private class IndexedSetting(val item: SettingsItem) {
        val label = SearchMatcher.Prepared(item.label)
        val keywords = item.keywords.map { SearchMatcher.Prepared(it) }
    }

    private class SettingsTrie {
        private class Node {
            val children = HashMap<Char, Node>(4)
            val items = mutableSetOf<IndexedSetting>()
        }

        private val root = Node()

        fun insert(key: String, item: IndexedSetting) {
            var node = root
            for (ch in key) {
                node = node.children.getOrPut(ch) { Node() }
                node.items.add(item)
            }
        }

        fun search(prefix: String): Set<IndexedSetting> {
            var node = root
            for (ch in prefix) {
                node = node.children[ch] ?: return emptySet()
            }
            return node.items
        }
    }

    /**
     * Every name and keyword goes in from each of its word starts and
     * written together, so "data" finds "Mobile Data" and "wifi" "Wi-Fi",
     * not only text typed from the very first letter.
     */
    private fun buildTrie(settings: List<SettingsItem>): SettingsTrie {
        val t = SettingsTrie()
        for (item in settings.map(::IndexedSetting)) {
            for (text in listOf(item.label) + item.keywords) {
                val normalized = text.normalized
                t.insert(normalized, item)
                t.insert(text.compact, item)
                normalized.forEachIndexed { i, ch -> if (ch == ' ' && i + 1 < normalized.length) t.insert(normalized.substring(i + 1), item) }
            }
        }
        return t
    }

    private fun actionToIntent(action: String): Intent = Intent(action)

    /** Marks one of ftw's own settings pages; home opens Settings on [EXTRA_PANE]. */
    const val ACTION_OPEN_FTW_SETTINGS = "com.vkpdeveloper.ftw.action.OPEN_SETTINGS"
    const val EXTRA_PANE = "pane"

    /** FTW's own settings, found by search like the system ones and listed above them on an equal match. */
    private fun ftwSettings() = listOf(
        SettingsItem(
            label = "App lock",
            intent = Intent(ACTION_OPEN_APP_LOCK),
            keywords = listOf("app lock", "lock apps", "lock app", "applock", "fingerprint lock"),
            place = "Settings",
        ),
    ) + SettingsSearchIndex.ENTRIES.map { entry ->
        SettingsItem(
            label = entry.label,
            intent = Intent(ACTION_OPEN_FTW_SETTINGS).putExtra(EXTRA_PANE, entry.pane.name),
            keywords = entry.keywords,
            place = entry.place,
        )
    }

    private fun SettingsItem.isFtw(): Boolean = place != null

    private fun predefinedSettings(context: Context): List<SettingsItem> {
        val coreSettings = mutableListOf(
            SettingsItem(
                label = "Settings",
                intent = actionToIntent(Settings.ACTION_SETTINGS),
                keywords = listOf("settings", "config", "preferences")
            ),
            SettingsItem(
                label = "Wi-Fi",
                intent = actionToIntent("android.settings.WIFI_SETTINGS"),
                keywords = listOf("wifi", "wi fi", "wireless", "internet")
            ),
            SettingsItem(
                label = "Network & Internet",
                intent = actionToIntent("android.settings.WIRELESS_SETTINGS"),
                keywords = listOf("network", "internet", "hotspot", "tethering", "connection")
            ),
            SettingsItem(
                label = "Mobile Data",
                intent = actionToIntent("android.settings.DATA_ROAMING_SETTINGS"),
                keywords = listOf("mobile data", "cellular", "sim", "4g", "5g", "lte")
            ),
            SettingsItem(
                label = "Bluetooth",
                intent = actionToIntent("android.settings.BLUETOOTH_SETTINGS"),
                keywords = listOf("bluetooth", "bt", "pairing", "earbuds")
            ),
            SettingsItem(
                label = "Battery",
                intent = actionToIntent("android.settings.BATTERY_USAGE_SETTINGS"),
                keywords = listOf("battery", "power", "charge", "drain")
            ),
            SettingsItem(
                label = "Storage",
                intent = actionToIntent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS),
                keywords = listOf("storage", "space", "memory", "disk")
            ),
            SettingsItem(
                label = "Display",
                intent = actionToIntent(Settings.ACTION_DISPLAY_SETTINGS),
                keywords = listOf("display", "screen", "brightness", "theme")
            ),
            SettingsItem(
                label = "Sound",
                intent = actionToIntent(Settings.ACTION_SOUND_SETTINGS),
                keywords = listOf("sound", "volume", "audio", "ringtone")
            ),
            SettingsItem(
                label = "Location",
                intent = actionToIntent(Settings.ACTION_LOCATION_SOURCE_SETTINGS),
                keywords = listOf("location", "gps", "maps")
            ),
            SettingsItem(
                label = "Security",
                intent = actionToIntent(Settings.ACTION_SECURITY_SETTINGS),
                keywords = listOf("security", "lock", "pin", "password", "fingerprint")
            ),
            SettingsItem(
                label = "Privacy",
                intent = actionToIntent(Settings.ACTION_PRIVACY_SETTINGS),
                keywords = listOf("privacy", "permission", "permissions", "data")
            ),
            SettingsItem(
                label = "Accessibility",
                intent = actionToIntent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
                keywords = listOf("accessibility", "talkback", "magnification")
            ),
            SettingsItem(
                label = "VPN",
                intent = actionToIntent(Settings.ACTION_VPN_SETTINGS),
                keywords = listOf("vpn", "private network", "work profile vpn")
            ),
            SettingsItem(
                label = "About Phone",
                intent = actionToIntent(Settings.ACTION_DEVICE_INFO_SETTINGS),
                keywords = listOf("about", "phone", "device info", "model", "android version")
            ),
            SettingsItem(
                label = "Default apps",
                intent = actionToIntent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
                keywords = listOf("default apps", "default", "default browser", "default launcher", "default sms")
            ),
            SettingsItem(
                label = "App permissions",
                intent = actionToIntent("android.settings.MANAGE_APP_PERMISSIONS"),
                keywords = listOf("permissions", "app permissions", "permission")
            ),
            SettingsItem(
                label = "Notifications",
                intent = actionToIntent("android.settings.NOTIFICATION_SETTINGS"),
                keywords = listOf("notifications", "alerts", "channels", "notification settings")
            ),
            SettingsItem(
                label = "Do not disturb",
                intent = actionToIntent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS),
                keywords = listOf("dnd", "do not disturb", "silence", "focus mode")
            ),
            SettingsItem(
                label = "Date & time",
                intent = actionToIntent(Settings.ACTION_DATE_SETTINGS),
                keywords = listOf("date", "time", "clock", "timezone")
            ),
            SettingsItem(
                label = "Language & input",
                intent = actionToIntent(Settings.ACTION_LOCALE_SETTINGS),
                keywords = listOf("language", "locale", "input", "keyboard", "ime")
            ),
            SettingsItem(
                label = "Default keyboard",
                intent = actionToIntent(Settings.ACTION_INPUT_METHOD_SETTINGS),
                keywords = listOf("keyboard", "ime", "input method")
            ),
            SettingsItem(
                label = "NFC",
                intent = actionToIntent(Settings.ACTION_NFC_SETTINGS),
                keywords = listOf("nfc", "tap to pay", "near field")
            ),
            SettingsItem(
                label = "Hotspot & tethering",
                intent = actionToIntent("android.settings.TETHER_SETTINGS"),
                keywords = listOf("hotspot", "tether", "tethering", "share connection")
            ),
            SettingsItem(
                label = "Battery saver",
                intent = actionToIntent("android.settings.BATTERY_SAVER_SETTINGS"),
                keywords = listOf("battery saver", "low power", "power saver")
            ),
            SettingsItem(
                label = "Data usage",
                intent = actionToIntent(Settings.ACTION_DATA_USAGE_SETTINGS),
                keywords = listOf("data usage", "data limit", "mobile data usage")
            ),
            SettingsItem(
                label = "Manage apps",
                intent = actionToIntent(Settings.ACTION_APPLICATION_SETTINGS),
                keywords = listOf("apps", "manage apps", "applications", "uninstall")
            ),
            SettingsItem(
                label = "Lock screen",
                intent = actionToIntent("android.settings.LOCK_SCREEN_SETTINGS"),
                keywords = listOf("lock screen", "screen lock", "always on display")
            ),
            SettingsItem(
                label = "Home settings",
                intent = actionToIntent(Settings.ACTION_HOME_SETTINGS),
                keywords = listOf("default launcher", "home app", "launcher")
            ),
            SettingsItem(
                label = "Cast",
                intent = actionToIntent("android.settings.CAST_SETTINGS"),
                keywords = listOf("cast", "screen mirror", "wireless display")
            ),
            SettingsItem(
                label = "Print",
                intent = actionToIntent("android.settings.ACTION_PRINT_SETTINGS"),
                keywords = listOf("print", "printer")
            ),
            SettingsItem(
                label = "Sync accounts",
                intent = actionToIntent(Settings.ACTION_SYNC_SETTINGS),
                keywords = listOf("sync", "accounts", "google account")
            ),
            SettingsItem(
                label = "Manage storage",
                intent = actionToIntent("android.settings.MANAGE_APPLICATIONS_SETTINGS"),
                keywords = listOf("manage applications", "running apps")
            ),
            SettingsItem(
                label = "Display zoom",
                intent = actionToIntent("android.settings.DISPLAY_SETTINGS"),
                keywords = listOf("font size", "text size", "zoom", "magnification")
            ),
            SettingsItem(
                label = "Usage access",
                intent = actionToIntent(Settings.ACTION_USAGE_ACCESS_SETTINGS),
                keywords = listOf("usage access", "screen time access", "digital wellbeing")
            ),
            SettingsItem(
                label = "Notification listener access",
                intent = actionToIntent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
                keywords = listOf("notification listener", "notification access", "notification permission")
            )
        )

        if (isDeveloperOptionsEnabled(context)) {
            coreSettings.add(
                SettingsItem(
                    label = "Developer Options",
                    intent = actionToIntent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
                    keywords = listOf("developer", "development", "debug", "usb debugging", "adb")
                )
            )
        }

        return coreSettings
    }

    /**
     * Resolving ~40 settings intents is one binder call each, so the drawer
     * runs this on IO when it opens rather than on the first keystroke.
     */
    fun prewarm(context: Context) {
        val all = getSettings(context)
        trieFor(all)
    }

    fun getSettings(context: Context): List<SettingsItem> {
        cachedSettings?.let { return it }
        return synchronized(this) {
            cachedSettings ?: (ftwSettings() + predefinedSettings(context).filter { isIntentResolvable(context, it.intent) }
                .distinctBy { SearchMatcher.normalize(it.label) })
                .also { cachedSettings = it }
        }
    }

    private fun trieFor(settings: List<SettingsItem>): SettingsTrie =
        trie ?: synchronized(this) { trie ?: buildTrie(settings).also { trie = it } }

    fun searchSettings(context: Context, query: String): List<SettingsItem> {
        if (query.isBlank()) return getSettings(context).take(10)
        return searchSettingsScored(context, query).map { it.first }
    }

    /**
     * Settings matching [query], best match first and CalmOS's own first
     * among equals (a loose match of ours never pushes out an exact system
     * one, since the drawer keeps only three), each with the score
     * drawer search ranks it by: a keyword ("hotspot" for Network &
     * Internet) counts no higher than a word start of a name.
     */
    fun searchSettingsScored(context: Context, query: String): List<Pair<SettingsItem, Int>> {
        if (query.isBlank()) return emptyList()
        val allSettings = getSettings(context)
        val trie = trieFor(allSettings)

        val prepared = SearchMatcher.Prepared(query)
        val trieHits = trie.search(prepared.normalized) + trie.search(prepared.compact)
        if (trieHits.isEmpty()) return emptyList()

        return trieHits.map { it to SearchMatcher.scoreWithKeywords(prepared, it.label, it.keywords) }
            .filter { it.second > 0 }
            .sortedWith(
                compareByDescending<Pair<IndexedSetting, Int>> { it.second }
                    .thenByDescending { it.first.item.isFtw() }
                    .thenBy { it.first.label.normalized }
            )
            .map { (setting, score) -> setting.item to score }
    }

    private fun isIntentResolvable(context: Context, intent: Intent): Boolean {
        return try {
            val resolveInfo = context.packageManager.resolveActivity(
                intent,
                PackageManager.MATCH_DEFAULT_ONLY
            )
            resolveInfo != null
        } catch (e: Exception) {
            false
        }
    }

    fun clearCache() = synchronized(this) {
        cachedSettings = null
        trie = null
    }

    private fun isDeveloperOptionsEnabled(context: Context): Boolean {
        return runCatching {
            Settings.Global.getInt(
                context.contentResolver,
                Settings.Global.DEVELOPMENT_SETTINGS_ENABLED,
                0
            ) == 1
        }.getOrDefault(false)
    }
}
