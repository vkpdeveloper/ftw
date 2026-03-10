package com.vkpdeveloper.ftw.helper

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import com.vkpdeveloper.ftw.data.SettingsItem

object SettingsHelper {
    private var cachedSettings: List<SettingsItem>? = null

    private fun actionToIntent(action: String): Intent = Intent(action)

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
                label = "Default Apps",
                intent = actionToIntent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
                keywords = listOf("default apps", "browser", "home app", "assistant")
            ),
            SettingsItem(
                label = "About Phone",
                intent = actionToIntent(Settings.ACTION_DEVICE_INFO_SETTINGS),
                keywords = listOf("about", "phone", "device info", "model", "android version")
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

    fun getSettings(context: Context): List<SettingsItem> {
        cachedSettings?.let { return it }

        val resolvedSettings = predefinedSettings(context)
            .filter { settingsItem ->
            isIntentResolvable(context, settingsItem.intent)
        }
            .distinctBy { SearchMatcher.normalize(it.label) }

        cachedSettings = resolvedSettings
        return resolvedSettings
    }

    fun searchSettings(context: Context, query: String): List<SettingsItem> {
        val allSettings = getSettings(context)

        if (query.isBlank()) {
            return allSettings.take(10)
        }

        return allSettings.mapNotNull { settingsItem ->
            val labelScore = SearchMatcher.matchScore(query, settingsItem.label)
            val keywordScore = settingsItem.keywords.maxOfOrNull { keyword ->
                SearchMatcher.matchScore(query, keyword)
            } ?: 0
            val score = maxOf(labelScore, keywordScore)

            if (score == 0) {
                null
            } else {
                settingsItem to score
            }
        }.sortedWith(
            compareByDescending<Pair<SettingsItem, Int>> { it.second }
                .thenBy { SearchMatcher.normalize(it.first.label) }
        ).map { it.first }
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

    fun clearCache() {
        cachedSettings = null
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
