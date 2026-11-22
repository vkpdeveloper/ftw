package com.vkpdeveloper.ftw.profiles

import android.os.Build

/** Ready-made profiles offered by "New profile". Every one copies the current Essentials. */
enum class ProfileStarter(val label: String) {
    WORK("Work"),
    SLEEP("Sleep"),
    FOCUS("Focus"),
    BLANK("Blank");

    fun build(id: String, name: String, layer: HomeLayer): Profile {
        val base = Profile(id = id, name = name, essentials = layer.apps, appsNum = layer.appsNum, ink = layer.ink)
        return when (this) {
            WORK -> base.copy(
                ink = "ice",
                workApps = true,
                switchWhen = listOf(ProfileRule.Time(days = (1..5).toSet(), from = "09:00", to = "18:00")),
            )
            SLEEP -> base.copy(
                dnd = Dnd(),
                ringer = "silent",
                grayscale = Build.VERSION.SDK_INT >= ProfileEffects.GRAYSCALE_SDK,
                views = listOf(Profile.VIEW_TASKS),
                switchWhen = listOf(ProfileRule.Time(days = (1..7).toSet(), from = "22:30", to = "07:00")),
            )
            FOCUS -> base.copy(dnd = Dnd(), notifications = Profile.NOTIFICATIONS_ESSENTIALS)
            BLANK -> base
        }
    }
}
