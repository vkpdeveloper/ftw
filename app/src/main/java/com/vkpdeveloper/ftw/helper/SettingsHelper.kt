package com.vkpdeveloper.ftw.helper

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import com.vkpdeveloper.ftw.data.SettingsItem

object SettingsHelper {
    private var cachedSettings: List<SettingsItem>? = null

    private fun actionToIntent(action: String): Intent = Intent(action)

    private val predefinedSettings = listOf(
        SettingsItem(
            label = "Settings",
            intent = actionToIntent(Settings.ACTION_SETTINGS),
            keywords = listOf("settings", "config", "preferences")
        ),
        SettingsItem(
            label = "Wi-Fi",
            intent = actionToIntent("android.settings.WIFI_SETTINGS"),
            keywords = listOf("wifi", "wlan", "wireless", "internet")
        ),
        SettingsItem(
            label = "Bluetooth",
            intent = actionToIntent("android.settings.BLUETOOTH_SETTINGS"),
            keywords = listOf("bluetooth", "bt", "pairing", "wireless")
        ),
        SettingsItem(
            label = "Mobile Data",
            intent = actionToIntent("android.settings.DATA_ROAMING_SETTINGS"),
            keywords = listOf("mobile", "data", "cellular", "4g", "5g", "lte", "internet")
        ),
        SettingsItem(
            label = "Network & Internet",
            intent = actionToIntent("android.settings.WIRELESS_SETTINGS"),
            keywords = listOf("network", "internet", "hotspot", "tethering")
        ),
        SettingsItem(
            label = "Airplane Mode",
            intent = actionToIntent(Settings.ACTION_AIRPLANE_MODE_SETTINGS),
            keywords = listOf("airplane", "flight", "mode", "fly")
        ),
        SettingsItem(
            label = "Battery",
            intent = actionToIntent("android.settings.BATTERY_USAGE_SETTINGS"),
            keywords = listOf("battery", "power", "drain", "usage", "charge")
        ),
        SettingsItem(
            label = "Battery Saver",
            intent = actionToIntent(Settings.ACTION_BATTERY_SAVER_SETTINGS),
            keywords = listOf("battery", "saver", "power", "optimization", "save")
        ),
        SettingsItem(
            label = "Apps",
            intent = actionToIntent("android.settings.MANAGE_ALL_APPLICATIONS_SETTINGS"),
            keywords = listOf("apps", "applications", "installed", "manage")
        ),
        SettingsItem(
            label = "Notifications",
            intent = actionToIntent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
            keywords = listOf("notifications", "notify", "alerts", "permission")
        ),
        SettingsItem(
            label = "Storage",
            intent = actionToIntent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS),
            keywords = listOf("storage", "memory", "space", "sd card", "internal")
        ),
        SettingsItem(
            label = "Display",
            intent = actionToIntent(Settings.ACTION_DISPLAY_SETTINGS),
            keywords = listOf("display", "screen", "brightness", "resolution", "theme")
        ),
        SettingsItem(
            label = "Sound",
            intent = actionToIntent(Settings.ACTION_SOUND_SETTINGS),
            keywords = listOf("sound", "audio", "volume", "ringtones", "vibration")
        ),
        SettingsItem(
            label = "Location",
            intent = actionToIntent(Settings.ACTION_LOCATION_SOURCE_SETTINGS),
            keywords = listOf("location", "gps", "maps", "position", "privacy")
        ),
        SettingsItem(
            label = "Security",
            intent = actionToIntent(Settings.ACTION_SECURITY_SETTINGS),
            keywords = listOf("security", "lock", "pin", "password", "fingerprint", "face")
        ),
        SettingsItem(
            label = "Privacy",
            intent = actionToIntent(Settings.ACTION_PRIVACY_SETTINGS),
            keywords = listOf("privacy", "permissions", "data", "location")
        ),
        SettingsItem(
            label = "Accessibility",
            intent = actionToIntent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
            keywords = listOf("accessibility", "access", "talkback", "magnification")
        ),
        SettingsItem(
            label = "Developer Options",
            intent = actionToIntent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
            keywords = listOf("developer", "development", "debug", "usb debugging", "adb")
        ),
        SettingsItem(
            label = "About Phone",
            intent = actionToIntent(Settings.ACTION_DEVICE_INFO_SETTINGS),
            keywords = listOf("about", "phone", "device", "info", "model", "imei")
        ),
        SettingsItem(
            label = "Device Info",
            intent = actionToIntent(Settings.ACTION_DEVICE_INFO_SETTINGS),
            keywords = listOf("device", "info", "model", "imei", "serial")
        ),
        SettingsItem(
            label = "Date & Time",
            intent = actionToIntent(Settings.ACTION_DATE_SETTINGS),
            keywords = listOf("date", "time", "timezone", "clock", "auto")
        ),
        SettingsItem(
            label = "Language",
            intent = actionToIntent(Settings.ACTION_LOCALE_SETTINGS),
            keywords = listOf("language", "locale", "keyboard", "input")
        ),
        SettingsItem(
            label = "Input Method",
            intent = actionToIntent(Settings.ACTION_INPUT_METHOD_SETTINGS),
            keywords = listOf("input", "keyboard", "method", "typing", "gboard")
        ),
        SettingsItem(
            label = "Accounts",
            intent = actionToIntent(Settings.ACTION_ADD_ACCOUNT),
            keywords = listOf("accounts", "google", "sync", "email", "add account")
        ),
        SettingsItem(
            label = "Data Usage",
            intent = actionToIntent(Settings.ACTION_DATA_USAGE_SETTINGS),
            keywords = listOf("data", "usage", "mobile", "wifi", "limit")
        ),
        SettingsItem(
            label = "VPN",
            intent = actionToIntent(Settings.ACTION_VPN_SETTINGS),
            keywords = listOf("vpn", "virtual", "private", "network")
        ),
        SettingsItem(
            label = "NFC",
            intent = actionToIntent("android.settings.NFC_SETTINGS"),
            keywords = listOf("nfc", "near field", "payment", "android beam")
        ),
        SettingsItem(
            label = "Cast",
            intent = actionToIntent(Settings.ACTION_CAST_SETTINGS),
            keywords = listOf("cast", "screen", "mirror", "chromecast", "display")
        ),
        SettingsItem(
            label = "Printing",
            intent = actionToIntent(Settings.ACTION_PRINT_SETTINGS),
            keywords = listOf("print", "printing", "printer")
        ),
        SettingsItem(
            label = "Apps with usage access",
            intent = actionToIntent(Settings.ACTION_USAGE_ACCESS_SETTINGS),
            keywords = listOf("usage", "access", "stats", "monitor", "screen time")
        ),
        SettingsItem(
            label = "Default Apps",
            intent = actionToIntent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
            keywords = listOf("default", "apps", "browser", "home", "assistant")
        ),
        SettingsItem(
            label = "Notification settings",
            intent = actionToIntent("android.settings.APP_NOTIFICATION_SETTINGS"),
            keywords = listOf("notification", "channels", "importance")
        ),
        SettingsItem(
            label = "Install unknown apps",
            intent = actionToIntent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES),
            keywords = listOf("unknown", "apps", "install", "sources", "apk")
        )
    )

    fun getSettings(context: Context): List<SettingsItem> {
        cachedSettings?.let { return it }

        val resolvedSettings = predefinedSettings.filter { settingsItem ->
            isIntentResolvable(context, settingsItem.intent)
        }

        cachedSettings = resolvedSettings
        return resolvedSettings
    }

    fun searchSettings(context: Context, query: String): List<SettingsItem> {
        val allSettings = getSettings(context)
        
        if (query.isBlank()) {
            return allSettings.take(10)
        }

        return allSettings.filter { settingsItem ->
            val labelMatch = settingsItem.label.contains(query, ignoreCase = true)
            val keywordMatch = settingsItem.keywords.any { keyword ->
                keyword.contains(query, ignoreCase = true)
            }
            labelMatch || keywordMatch
        }.sortedByDescending { settingsItem ->
            val labelMatch = settingsItem.label.startsWith(query, ignoreCase = true)
            val keywordMatch = settingsItem.keywords.any { it.startsWith(query, ignoreCase = true) }
            if (labelMatch) 2 else if (keywordMatch) 1 else 0
        }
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
}
