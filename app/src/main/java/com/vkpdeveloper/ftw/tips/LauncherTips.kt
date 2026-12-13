package com.vkpdeveloper.ftw.tips

import com.vkpdeveloper.ftw.BuildConfig

/**
 * A single tip surfaced once a day on the launcher home screen.
 *
 * Tips are intentionally short, action-oriented, and aligned with the
 * launcher's minimalist philosophy. The list is fixed in this order so
 * that "Next" walks tips in a predictable sequence and the daily rotation
 * picks up exactly where the user left off.
 *
 * [fullOnly] marks a tip about something only the full build has (sending
 * texts, call history, phone files); the Play build never shows it.
 */
data class LauncherTip(
    val id: String,
    val title: String,
    val body: String,
    val fullOnly: Boolean = false,
)

object LauncherTips {

    /**
     * Ordered catalogue of tips. Append new entries at the end so the
     * stored [com.vkpdeveloper.ftw.data.Prefs.tipIndex] keeps pointing at
     * the same tip across updates. A tip that names a Settings page writes
     * it as search shows it ("Settings › Finance › Budget"), and
     * LauncherTipsTest checks it against [com.vkpdeveloper.ftw.ui.compose.screens.settings.SettingsSearchIndex].
     */
    val ALL: List<LauncherTip> = listOf(
        LauncherTip(
            id = "drawer-swipe",
            title = "All apps, one swipe",
            body = "Swipe up anywhere on home to open search. " +
                    "Tap an app to open it, or long-press it to rename it, give it an alias and more.",
        ),
        LauncherTip(
            id = "home-apps",
            title = "Pin what matters",
            body = "Long-press an app in search and tap Add to Essentials. " +
                    "Keep it to the few you actually open.",
        ),
        LauncherTip(
            id = "search-launches",
            title = "Type to find",
            body = "Open search and start typing. Results show apps, people and quick answers. " +
                    "When only one app matches, it opens on its own.",
        ),
        LauncherTip(
            id = "calculator",
            title = "Quick math",
            body = "Type a sum in search like 12*7+3 or 1280/16. " +
                    "The answer shows in the results. Tap it to copy.",
        ),
        LauncherTip(
            id = "convert",
            title = "Convert money in place",
            body = "Type things like 12 usd in inr or 50 eur to gbp in search. " +
                    "Currency rates refresh in the background.",
        ),
        LauncherTip(
            id = "habits",
            title = "Build a habit",
            body = "Add one or two daily habits in Settings › Habits. " +
                    "They show at the top of your Tasks view. Tap one to mark it done.",
        ),
        LauncherTip(
            id = "gestures",
            title = "Swipes you already know",
            body = "Swipe up on home to search and swipe down for your notifications. " +
                    "With two or more profiles, swipe sideways to switch between them.",
        ),
        LauncherTip(
            id = "long-press-settings",
            title = "Make home yours",
            body = "Long-press an empty spot on home and tap Edit home page. " +
                    "Then drag your apps into the order you want.",
        ),
        LauncherTip(
            id = "config-json",
            title = "One file, all your config",
            body = "Your settings live in config.json in your CalmOS folder, shown in Settings › System. " +
                    "Edit it to share your setup across phones, then tap Load from files there.",
        ),
        LauncherTip(
            id = "rename-app",
            title = "Rename anything",
            body = "Don't like an app's label? Long-press it in search and pick " +
                    "Rename. Set it to anything, even an emoji.",
        ),
        LauncherTip(
            id = "minimal-home",
            title = "Less on screen, more in life",
            body = "Try keeping just three apps on home for a week. The friction of " +
                    "opening search is exactly the point.",
        ),
        LauncherTip(
            id = "log-spend",
            title = "Log a spend in seconds",
            body = "Type an amount and what it was for in search, like 220 coffee, and press Enter to log it. " +
                    "See where your money went in Settings › Finance › Spending.",
        ),
        LauncherTip(
            id = "sms-spend",
            title = "Bank texts, sorted",
            body = "When a bank SMS arrives, CalmOS reads the amount and merchant and floats a " +
                    "money-log card so you categorise the spend in one tap.",
        ),
        LauncherTip(
            id = "budget",
            title = "Know what's left",
            body = "Set your income, rent and investment in Settings › Finance › Budget. " +
                    "CalmOS shows what's free to spend each month.",
        ),
        LauncherTip(
            id = "privacy-mode",
            title = "Blur the numbers",
            body = "Turn on Hide amounts in Settings › Finance to blur money on screen until you tap it. " +
                    "Handy when someone's glancing over your shoulder.",
        ),
        LauncherTip(
            id = "double-tap-lock",
            title = "Double-tap to lock",
            body = "Turn on Double-tap to lock in Settings, then double-tap an empty part of home " +
                    "to lock the phone. No power button needed.",
        ),
        LauncherTip(
            id = "system-commands",
            title = "Commands in search",
            body = "Type torch, screenshot, dnd on, wifi or lock in search and tap the result " +
                    "to run it. No digging through settings.",
        ),
        LauncherTip(
            id = "timezone",
            title = "Time across the world",
            body = "Type things like 17:00 tokyo to mumbai or 9:30 in dubai in search. " +
                    "Tap the result to copy it.",
        ),
        LauncherTip(
            id = "date-math",
            title = "Do the date math",
            body = "Type today + 3 weeks or 90 days from friday in search to work out " +
                    "dates without a calendar. Tap to copy.",
        ),
        LauncherTip(
            id = "clipboard",
            title = "Your recent copies",
            body = "Type clipboard in search and tap Clipboard history to see what you've copied lately. " +
                    "Tap any entry to copy it again.",
        ),
        LauncherTip(
            id = "deep-work",
            title = "Go deep, block the noise",
            body = "Type deep mode in search to start a focus session. It turns on " +
                    "Do Not Disturb and blocks social apps until the time you pick.",
        ),
        LauncherTip(
            id = "themes",
            title = "Make it yours",
            body = "Pick Light, Dark or System in Settings › Appearance, plus your " +
                    "own font and ink color.",
        ),
    )

    /** The tips one build may show: the Play build leaves out [LauncherTip.fullOnly] ones. */
    fun forBuild(tips: List<LauncherTip>, full: Boolean): List<LauncherTip> =
        if (full) tips else tips.filterNot { it.fullOnly }

    /** What this build's daily tip walks through. */
    val SHOWN: List<LauncherTip> = forBuild(ALL, BuildConfig.PHONE_SYNC_FULL)
}
