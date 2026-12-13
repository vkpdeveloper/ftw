package com.vkpdeveloper.ftw.helper

/**
 * Which apps deep mode blocks. People pick them in Settings > Focus; until
 * they do, [DEFAULT] is used. Kept free of Android so it can be tested.
 */
object DeepModeApps {

    /** Social, video and messaging apps: what deep mode always blocked before the list could be edited. */
    val DEFAULT: Set<String> = setOf(
        "com.instagram.android",
        "com.twitter.android",
        "com.twitter.android.lite",
        "com.facebook.katana",
        "com.facebook.lite",
        "com.facebook.orca",
        "com.snapchat.android",
        "com.zhiliaoapp.musically",
        "com.reddit.frontpage",
        "com.linkedin.android",
        "org.telegram.messenger",
        "com.discord",
        "com.pinterest",
        "com.tumblr",
        "com.vkontakte.android",
        "com.whatsapp",
        "com.whatsapp.w4b",
        "com.google.android.youtube",
        "tv.twitch.android.app",
    )

    /** The messaging apps in [DEFAULT], which "Allow messaging apps" keeps open. */
    val MESSAGING: Set<String> = setOf(
        "com.facebook.orca",
        "org.telegram.messenger",
        "com.discord",
        "com.whatsapp",
        "com.whatsapp.w4b",
    )

    /** The list in use: the one picked, or [DEFAULT] when none was ever picked. */
    fun chosen(stored: Set<String>?): Set<String> = stored ?: DEFAULT

    /** True when no messaging app is blocked. */
    fun allowsMessaging(blocked: Set<String>): Boolean = blocked.none { it in MESSAGING }

    /** The list with the messaging apps taken out, or put back. */
    fun withMessaging(blocked: Set<String>, allow: Boolean): Set<String> =
        if (allow) blocked - MESSAGING else blocked + MESSAGING

    /** Picks or unpicks one app. */
    fun toggle(blocked: Set<String>, packageName: String): Set<String> =
        if (packageName in blocked) blocked - packageName else blocked + packageName

    /** Clean package names for the file: no blanks, no repeats, sorted. */
    fun clean(packages: Collection<String>): List<String> =
        packages.map { it.trim() }.filter { it.isNotEmpty() }.distinct().sorted()
}
