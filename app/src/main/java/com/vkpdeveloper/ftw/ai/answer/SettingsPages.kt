package com.vkpdeveloper.ftw.ai.answer

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject

/**
 * The settings concierge (N30): system pages the answer row can open directly,
 * each with a plain description the model matches "how do I..." questions to.
 * Only public Settings actions, so they open on every phone; anything missing
 * falls back to the main Settings page.
 */
object SettingsPages {
    const val TOOL_NAME = "open_settings_page"

    data class Page(val id: String, val label: String, val description: String, val action: String, val withPackage: Boolean = false)

    val pages = listOf(
        Page("wifi", "Wi-Fi settings", "Wi-Fi networks, saved networks, Wi-Fi on or off", Settings.ACTION_WIFI_SETTINGS),
        Page("bluetooth", "Bluetooth settings", "pair devices, earbuds, Bluetooth on or off", Settings.ACTION_BLUETOOTH_SETTINGS),
        Page("mobile_data", "Mobile network settings", "mobile data, roaming, SIM, preferred network type", Settings.ACTION_DATA_ROAMING_SETTINGS),
        Page("data_usage", "Data usage", "how much data apps use, data saver", Settings.ACTION_DATA_USAGE_SETTINGS),
        Page("hotspot", "Hotspot and tethering", "share internet, mobile hotspot", Settings.ACTION_WIRELESS_SETTINGS),
        Page("airplane", "Airplane mode", "flight mode", Settings.ACTION_AIRPLANE_MODE_SETTINGS),
        Page("display", "Display settings", "brightness, dark theme, screen timeout, font size, night light, refresh rate", Settings.ACTION_DISPLAY_SETTINGS),
        Page("night_light", "Night light", "warmer screen at night, blue light filter", "android.settings.NIGHT_DISPLAY_SETTINGS"),
        Page("sound", "Sound settings", "ringtone, volume, vibration, notification sound", Settings.ACTION_SOUND_SETTINGS),
        Page("dnd", "Do not disturb", "silence notifications, schedules, priority people", "android.settings.ZEN_MODE_SETTINGS"),
        Page("notifications", "Notification settings", "app notifications, lock screen notifications, notification history", "android.settings.NOTIFICATION_SETTINGS"),
        Page("app_notifications", "This app's notifications", "turn off notifications for FTW", Settings.ACTION_APP_NOTIFICATION_SETTINGS, withPackage = true),
        Page("battery", "Battery settings", "battery saver, battery usage, percentage", Intent.ACTION_POWER_USAGE_SUMMARY),
        Page("battery_saver", "Battery saver", "power saving mode", Settings.ACTION_BATTERY_SAVER_SETTINGS),
        Page("storage", "Storage", "free up space, files, storage used", Settings.ACTION_INTERNAL_STORAGE_SETTINGS),
        Page("location", "Location settings", "GPS, location access, location history", Settings.ACTION_LOCATION_SOURCE_SETTINGS),
        Page("security", "Security settings", "screen lock, fingerprint, face unlock, PIN, find my device", Settings.ACTION_SECURITY_SETTINGS),
        Page("biometric", "Fingerprint and face unlock", "add a fingerprint, biometrics", "android.settings.BIOMETRIC_ENROLL"),
        Page("privacy", "Privacy settings", "permission manager, camera and microphone access, ads", Settings.ACTION_PRIVACY_SETTINGS),
        Page("accessibility", "Accessibility settings", "TalkBack, magnification, captions, larger text, color correction", Settings.ACTION_ACCESSIBILITY_SETTINGS),
        Page("captions", "Captions", "subtitles, live caption", Settings.ACTION_CAPTIONING_SETTINGS),
        Page("keyboard", "Keyboard settings", "on-screen keyboard, autocorrect, spell check, keyboard languages, Gboard", Settings.ACTION_INPUT_METHOD_SETTINGS),
        Page("language", "Language settings", "phone language, add a language", Settings.ACTION_LOCALE_SETTINGS),
        Page("date_time", "Date and time", "time zone, 24-hour clock, automatic time", Settings.ACTION_DATE_SETTINGS),
        Page("apps", "Apps", "all apps, uninstall, app info, force stop, clear cache", Settings.ACTION_APPLICATION_SETTINGS),
        Page("default_apps", "Default apps", "default browser, phone, SMS, home app, digital assistant", Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
        Page("assistant", "Digital assistant", "default assistant app, voice input, hold power button for assistant", Settings.ACTION_VOICE_INPUT_SETTINGS),
        Page("vpn", "VPN", "add or connect a VPN, private DNS", Settings.ACTION_VPN_SETTINGS),
        Page("nfc", "NFC", "tap to pay, contactless", Settings.ACTION_NFC_SETTINGS),
        Page("cast", "Cast", "screen cast, mirror to TV", Settings.ACTION_CAST_SETTINGS),
        Page("sync", "Accounts and sync", "Google account, add an account, sync", Settings.ACTION_SYNC_SETTINGS),
        Page("about", "About phone", "phone model, Android version, IMEI, build number", Settings.ACTION_DEVICE_INFO_SETTINGS),
        Page("developer", "Developer options", "USB debugging, animation scale", Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
        Page("usage_access", "Usage access", "which apps can see app usage", Settings.ACTION_USAGE_ACCESS_SETTINGS),
        Page("overlay", "Display over other apps", "apps that can draw over other apps", Settings.ACTION_MANAGE_OVERLAY_PERMISSION),
        Page("wallpaper", "Wallpaper", "change wallpaper", Intent.ACTION_SET_WALLPAPER),
    )

    fun find(id: String?): Page? = pages.firstOrNull { it.id == id }

    fun intent(context: Context, page: Page): Intent {
        val intent = Intent(page.action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (page.withPackage) intent.putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        if (page.action == Settings.ACTION_MANAGE_OVERLAY_PERMISSION) intent.data = Uri.parse("package:${context.packageName}")
        return if (intent.resolveActivity(context.packageManager) != null) intent
        else Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun definition(): JSONObject = JSONObject()
        .put("type", "function")
        .put("name", TOOL_NAME)
        .put(
            "description",
            "Show an Open button for the phone settings page that answers the user's question. It only offers the page; the user taps to open it. Pages: " +
                pages.joinToString("; ") { "${it.id} (${it.description})" },
        )
        .put(
            "parameters",
            JSONObject()
                .put("type", "object")
                .put("properties", JSONObject().put("id", JSONObject().put("type", "string").put("enum", JSONArray(pages.map { it.id }))))
                .put("required", JSONArray().put("id"))
                .put("additionalProperties", false),
        )
        .put("strict", true)
}
