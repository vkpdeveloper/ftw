package com.vkpdeveloper.ftw.actions

import com.vkpdeveloper.ftw.assistant.VoiceMatcher

/** An app that can take an intent. [names] are its label plus FTW aliases. */
data class AppOption(val packageName: String, val label: String, val names: List<String> = listOf(label))

/** Which app gets a job: never Android's chooser, FTW resolves it (N61, A47). */
sealed interface AppPick {
    data class One(val app: AppOption) : AppPick

    /** Several fit and nothing names one: the user is asked "Which app?". */
    data class Several(val apps: List<AppOption>) : AppPick

    /** No installed app can do it at all. */
    data object None : AppPick

    /** The user named an app, but no app that can do this is called that. */
    data class NotFound(val named: String) : AppPick
}

internal object AppPicker {
    /** At most this many apps are offered, best first. */
    const val MAX_CHOICES = 4

    /**
     * One app opens without a question; a named one is used as named. [ranked]
     * puts the apps people use most first when several are offered.
     */
    fun pick(options: List<AppOption>, named: String?, ranked: (AppOption) -> Int = { 0 }): AppPick {
        val apps = options.distinctBy { it.packageName }
        if (apps.isEmpty()) return AppPick.None
        val wanted = named?.trim()?.takeIf { it.isNotEmpty() }
        if (wanted == null) {
            return if (apps.size == 1) AppPick.One(apps.single())
            else AppPick.Several(apps.sortedByDescending(ranked).take(MAX_CHOICES))
        }
        val query = SHORT_NAMES[VoiceMatcher.normalize(wanted)] ?: wanted
        val shortlist = VoiceMatcher.shortlist(apps.map { app -> app to app.names.maxOf { VoiceMatcher.score(query, it) } })
        VoiceMatcher.confident(shortlist)?.let { return AppPick.One(it) }
        if (shortlist.isEmpty()) return AppPick.NotFound(wanted)
        return AppPick.Several(shortlist.map { it.first })
    }

    /** What people call apps out loud, mapped to their store names. */
    private val SHORT_NAMES = mapOf(
        "gpay" to "Google Pay",
        "g pay" to "Google Pay",
        "gmaps" to "Maps",
        "google maps" to "Maps",
        "yt music" to "YouTube Music",
        "wa" to "WhatsApp",
        "insta" to "Instagram",
    )
}
