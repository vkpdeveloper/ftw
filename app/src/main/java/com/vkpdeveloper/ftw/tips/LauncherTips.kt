package com.vkpdeveloper.ftw.tips

/**
 * A single tip surfaced once a day on the launcher home screen.
 *
 * Tips are intentionally short, action-oriented, and aligned with the
 * launcher's minimalist philosophy. The list is fixed in this order so
 * that "Next" walks tips in a predictable sequence and the daily rotation
 * picks up exactly where the user left off.
 */
data class LauncherTip(
    val id: String,
    val title: String,
    val body: String,
)

object LauncherTips {

    /**
     * Ordered catalogue of tips. Append new entries at the end so the
     * stored [com.vkpdeveloper.ftw.data.Prefs.tipIndex] keeps pointing at
     * the same tip across updates.
     */
    val ALL: List<LauncherTip> = listOf(
        LauncherTip(
            id = "drawer-swipe",
            title = "All apps, one swipe",
            body = "Swipe up anywhere on the home screen to open the app drawer. " +
                    "Tap an app to launch, long-press to rename or hide.",
        ),
        LauncherTip(
            id = "home-apps",
            title = "Pin what matters",
            body = "Long-press an empty home slot to pin an app. Long-press an existing " +
                    "one to rename or change it. Keep it to the few you actually open.",
        ),
        LauncherTip(
            id = "search-launches",
            title = "Type to find",
            body = "Open the drawer and start typing — the keyboard surfaces apps, " +
                    "contacts, and answers. The first result launches on Enter.",
        ),
        LauncherTip(
            id = "calculator",
            title = "Quick math",
            body = "Type a math expression in the drawer like 12*7+3 or 1280/16 — " +
                    "the answer appears at the top. Tap to copy.",
        ),
        LauncherTip(
            id = "convert",
            title = "Convert in place",
            body = "Type things like 12 usd in inr or 5 km in mi inside the drawer. " +
                    "Currency rates refresh in the background.",
        ),
        LauncherTip(
            id = "hide-apps",
            title = "Hide the noise",
            body = "Long-press an app in the drawer and pick Hide to remove it from " +
                    "the list. Manage hidden apps from Settings → Home.",
        ),
        LauncherTip(
            id = "habits",
            title = "Build a habit",
            body = "Open Settings → System → Habits to track one or two daily habits. " +
                    "They show up as a quiet line at the bottom of home.",
        ),
        LauncherTip(
            id = "workflows",
            title = "Automate routines",
            body = "Workflows run actions on a schedule or trigger — like setting Do Not " +
                    "Disturb at night. Build one in Settings → System → Workflows.",
        ),
        LauncherTip(
            id = "glance-bar",
            title = "Glance, don't doomscroll",
            body = "The bottom strip on home shows battery, alarm, today's spend, and " +
                    "steps. Toggle each one in Settings → Glance.",
        ),
        LauncherTip(
            id = "gestures",
            title = "Swipes you already know",
            body = "Swipe down for notifications (or search), single-tap the date for " +
                    "the calendar, single-tap the clock for the alarm app.",
        ),
        LauncherTip(
            id = "long-press-settings",
            title = "Settings, hidden in plain sight",
            body = "Long-press anywhere on the empty home screen to open Settings. " +
                    "No icon clutter, no widgets — just a gesture.",
        ),
        LauncherTip(
            id = "config-json",
            title = "One file, all your config",
            body = "Your settings live in config.json under the FTW root folder. " +
                    "Edit it to share setup across devices, then tap Refresh config.",
        ),
        LauncherTip(
            id = "screen-time",
            title = "See your screen time",
            body = "Grant usage access to see today's screen time on home. Tap it to " +
                    "open Digital Wellbeing and reflect on what's eating your day.",
        ),
        LauncherTip(
            id = "rename-app",
            title = "Rename anything",
            body = "Don't like an app's label? Long-press it in the drawer and pick " +
                    "Rename. Set it to anything — even an emoji.",
        ),
        LauncherTip(
            id = "minimal-home",
            title = "Less on screen, more in life",
            body = "Try keeping just three apps on home for a week. The friction of " +
                    "opening the drawer is exactly the point.",
        ),
        LauncherTip(
            id = "dock-mode",
            title = "A clock while you charge",
            body = "Turn on Dock mode in Settings → Personalization → Home screen. " +
                    "Put the phone on its side while charging and home clears to a big clock.",
        ),
        LauncherTip(
            id = "log-spend",
            title = "Log a spend in seconds",
            body = "Type something like coffee 220 in the drawer to record a 220 spend. " +
                    "See the day's total in the glance bar and the breakdown in Settings → Spents.",
        ),
        LauncherTip(
            id = "sms-spend",
            title = "Bank texts, sorted",
            body = "When a bank SMS arrives, FTW reads the amount and merchant and floats a " +
                    "money-log card so you categorise the spend in one tap.",
        ),
        LauncherTip(
            id = "budget",
            title = "Know what's left",
            body = "Set income, rent, and an investment target in Settings → Spents → Budget. " +
                    "FTW shows the money you have left for the month.",
        ),
        LauncherTip(
            id = "privacy-mode",
            title = "Blur the numbers",
            body = "Turn on Privacy in Settings → System to blur every amount on screen. " +
                    "Handy when someone's glancing over your shoulder.",
        ),
        LauncherTip(
            id = "double-tap-lock",
            title = "Double-tap to lock",
            body = "Enable it in Settings → Gestures, then double-tap an empty part of home " +
                    "to lock the phone — no power button needed.",
        ),
        LauncherTip(
            id = "system-commands",
            title = "Commands in the drawer",
            body = "Type torch, screenshot, dnd on, wifi, or lock in the drawer to run them " +
                    "instantly. No settings app, no digging.",
        ),
        LauncherTip(
            id = "timezone",
            title = "Time across the world",
            body = "Type things like 5pm tokyo to bengaluru or now in nyc in the drawer. " +
                    "Tap the result to copy it.",
        ),
        LauncherTip(
            id = "date-math",
            title = "Do the date math",
            body = "Type today + 3 weeks or 2026-01-15 + 90 days in the drawer to jump " +
                    "dates without a calendar. Tap to copy.",
        ),
        LauncherTip(
            id = "clipboard",
            title = "Your recent copies",
            body = "Type clipboard in the drawer to browse what you've copied lately. " +
                    "Tap any entry to copy it again.",
        ),
        LauncherTip(
            id = "deep-work",
            title = "Go deep, block the noise",
            body = "Type deep mode in the drawer to start a focus session — it turns on " +
                    "Do Not Disturb and blocks social apps until you end it.",
        ),
        LauncherTip(
            id = "themes",
            title = "Make it yours",
            body = "Pick light, dark, or follow-system in Settings → Appearance, and turn on " +
                    "a fresh wallpaper each day.",
        ),
    )
}
