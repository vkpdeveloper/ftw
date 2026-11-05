package com.vkpdeveloper.ftw.profiles

import com.vkpdeveloper.ftw.config.AppConfig
import com.vkpdeveloper.ftw.config.HomeApp

/**
 * The part of home a profile swaps in and out of the live Prefs keys: the
 * Essentials slots, how many count, and the ink. Everything else a profile
 * changes is read from the [Profile] itself while it is on.
 */
data class HomeLayer(val apps: List<HomeApp>, val appsNum: Int, val ink: String)

fun Profile.layer(fallback: HomeLayer): HomeLayer =
    HomeLayer(essentials ?: fallback.apps, appsNum ?: fallback.appsNum, ink ?: fallback.ink)

fun Profile.withLayer(layer: HomeLayer): Profile =
    if (isPersonal) this else copy(essentials = layer.apps, appsNum = layer.appsNum, ink = layer.ink)

/**
 * Keeps `config.json` in its documented shape while another profile is on.
 *
 * The live Prefs keys hold whichever profile is on, but the file's top-level
 * `home` and `appearance` always describe Personal. So when a profile other
 * than Personal is on, the snapshot taken from Prefs is folded: Personal's
 * parked values go back to the top level, and the live ones are written into
 * the active profile's entry.
 */
object ProfileFold {

    fun toConfig(config: AppConfig, activeId: String, parked: HomeLayer?, profiles: List<Profile>?): AppConfig {
        if (activeId == Profile.PERSONAL_ID || parked == null) return config.copy(profiles = profiles)
        val live = HomeLayer(config.home.apps, config.home.appsNum, config.appearance.ink)
        return config.copy(
            home = config.home.copy(apps = parked.apps, appsNum = parked.appsNum),
            appearance = config.appearance.copy(ink = parked.ink),
            profiles = profiles?.map { if (it.id == activeId) it.withLayer(live) else it },
        )
    }
}
