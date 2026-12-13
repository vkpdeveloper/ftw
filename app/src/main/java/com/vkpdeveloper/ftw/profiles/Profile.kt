package com.vkpdeveloper.ftw.profiles

import com.vkpdeveloper.ftw.config.HomeApp
import org.json.JSONArray
import org.json.JSONObject

/**
 * One FTW profile: a layer over the shared app that changes what home shows
 * and how the phone behaves while it is on.
 *
 * Personal ([PERSONAL_ID]) is today's top-level config. Its Essentials and ink
 * stay in the top-level `home` and `appearance` sections of `config.json`, so
 * its entry here only carries what has no top-level home: its name and the
 * options below. Every other profile carries its own [essentials],
 * [appsNum] and [ink].
 *
 * The list order is priority: when two profiles' rules match, the earlier one
 * wins. Personal is always last.
 */
data class Profile(
    val id: String,
    val name: String,
    val ink: String? = null,
    val essentials: List<HomeApp>? = null,
    val appsNum: Int? = null,
    /** Dock views besides Essentials and Settings, which are always there. */
    val views: List<String> = ALL_VIEWS,
    /** Habit ids shown on home. Null shows the habits marked Show on home. */
    val habits: List<String>? = null,
    /** Paused in this profile. Personal uses the Paused apps list in Settings instead. */
    val pausedApps: List<String> = emptyList(),
    /** [NOTIFICATIONS_ALL] or [NOTIFICATIONS_ESSENTIALS]. */
    val notifications: String = NOTIFICATIONS_ALL,
    /** Null leaves Do Not Disturb alone. */
    val dnd: Dnd? = null,
    /** Null leaves the ringer alone; otherwise "ring", "vibrate" or "silent". */
    val ringer: String? = null,
    val grayscale: Boolean = false,
    /** Null leaves work apps alone. */
    val workApps: Boolean? = null,
    val switchWhen: List<ProfileRule> = emptyList(),
) {
    val isPersonal: Boolean get() = id == PERSONAL_ID

    /** True when switching to or from this profile changes the phone, not just FTW. */
    val hasPhoneRules: Boolean get() = dnd != null || ringer != null || grayscale || workApps != null

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .apply {
            ink?.let { put("ink", it) }
            essentials?.let { apps -> put("essentials", JSONArray().apply { apps.forEach { put(it.toJson()) } }) }
            appsNum?.let { put("appsNum", it) }
            put("views", JSONArray(views))
            habits?.let { put("habits", JSONArray(it)) }
            put("pausedApps", JSONArray(pausedApps))
            put("notifications", notifications)
            dnd?.let { put("dnd", it.toJson()) }
            ringer?.let { put("ringer", it) }
            put("grayscale", grayscale)
            workApps?.let { put("workApps", it) }
            put("switchWhen", JSONArray().apply { switchWhen.forEach { put(it.toJson()) } })
        }

    companion object {
        const val PERSONAL_ID = "personal"
        const val PERSONAL_NAME = "Personal"

        const val VIEW_NOTIFICATIONS = "notifications"
        const val VIEW_TASKS = "tasks"
        val ALL_VIEWS = listOf(VIEW_NOTIFICATIONS, VIEW_TASKS)

        const val NOTIFICATIONS_ALL = "all"
        const val NOTIFICATIONS_ESSENTIALS = "essentials"

        val RINGERS = listOf("ring", "vibrate", "silent")

        val PERSONAL = Profile(id = PERSONAL_ID, name = PERSONAL_NAME)

        fun fromJson(json: JSONObject): Profile? {
            val id = json.optString("id").trim().takeIf { it.isNotEmpty() } ?: return null
            val name = json.optString("name").trim().take(MAX_NAME)
                .ifEmpty { if (id == PERSONAL_ID) PERSONAL_NAME else return null }
            val personal = id == PERSONAL_ID
            return Profile(
                id = id,
                name = name,
                ink = json.optString("ink").takeIf { !personal && it.isNotBlank() },
                essentials = if (personal) null else json.optJSONArray("essentials")?.let { array ->
                    (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.let(HomeApp::fromJson) }
                },
                appsNum = if (personal || !json.has("appsNum")) null else json.optInt("appsNum").coerceIn(0, 8),
                views = json.optJSONArray("views")?.strings()?.filter { it in ALL_VIEWS } ?: ALL_VIEWS,
                habits = json.optJSONArray("habits")?.strings(),
                pausedApps = json.optJSONArray("pausedApps")?.strings().orEmpty(),
                notifications = json.optString("notifications").takeIf { it == NOTIFICATIONS_ESSENTIALS } ?: NOTIFICATIONS_ALL,
                dnd = json.optJSONObject("dnd")?.let(Dnd::fromJson),
                ringer = json.optString("ringer").takeIf { it in RINGERS },
                grayscale = json.optBoolean("grayscale", false),
                workApps = if (json.has("workApps") && !json.isNull("workApps")) json.optBoolean("workApps") else null,
                switchWhen = if (personal) emptyList() else json.optJSONArray("switchWhen")?.let { array ->
                    (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.let(ProfileRule::fromJson) }
                }.orEmpty(),
            )
        }

        /** Parses a stored list, dropping bad and duplicate entries. */
        fun listFromJson(array: JSONArray): List<Profile> =
            (0 until array.length())
                .mapNotNull { i -> array.optJSONObject(i)?.let(::fromJson) }
                .distinctBy { it.id }

        fun listToJson(profiles: List<Profile>): JSONArray = JSONArray().apply { profiles.forEach { put(it.toJson()) } }

        const val MAX_NAME = 24
    }
}

/** Who gets through while a profile holds Do Not Disturb on. */
data class Dnd(
    /** "starred", "contacts", "anyone" or "none", for calls and messages. */
    val calls: String = "starred",
    val repeatCallers: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject().put("on", true).put("calls", calls).put("repeatCallers", repeatCallers)

    companion object {
        val CALLS = listOf("starred", "contacts", "anyone", "none")

        fun fromJson(json: JSONObject): Dnd? {
            if (!json.optBoolean("on", true)) return null
            return Dnd(
                calls = json.optString("calls").takeIf { it in CALLS } ?: "starred",
                repeatCallers = json.optBoolean("repeatCallers", true),
            )
        }
    }
}

/** One "Switch when" entry. Any one matching turns its profile on. */
sealed class ProfileRule {
    abstract fun toJson(): JSONObject

    /**
     * [days] are ISO weekdays (1 = Monday) the span starts on; [from] and [to]
     * are "HH:mm". A span whose end is before its start runs past midnight.
     */
    data class Time(val days: Set<Int>, val from: String, val to: String) : ProfileRule() {
        override fun toJson(): JSONObject = JSONObject()
            .put("type", "time").put("days", JSONArray(days.sorted())).put("from", from).put("to", to)
    }

    data class Wifi(val ssid: String) : ProfileRule() {
        override fun toJson(): JSONObject = JSONObject().put("type", "wifi").put("ssid", ssid)
    }

    data class Bluetooth(val address: String, val name: String) : ProfileRule() {
        override fun toJson(): JSONObject = JSONObject().put("type", "bluetooth").put("address", address).put("name", name)
    }

    object Headphones : ProfileRule() {
        override fun toJson(): JSONObject = JSONObject().put("type", "headphones")
    }

    data class Place(val lat: Double, val lng: Double, val radius: Int, val label: String) : ProfileRule() {
        override fun toJson(): JSONObject = JSONObject()
            .put("type", "place").put("lat", lat).put("lng", lng).put("radius", radius).put("label", label)
    }

    companion object {
        private val TIME = Regex("""^([01]\d|2[0-3]):[0-5]\d$""")

        fun fromJson(json: JSONObject): ProfileRule? = when (json.optString("type")) {
            "time" -> {
                val days = json.optJSONArray("days")?.let { array ->
                    (0 until array.length()).map { array.optInt(it) }.filter { it in 1..7 }.toSet()
                }.orEmpty()
                val from = json.optString("from")
                val to = json.optString("to")
                if (days.isEmpty() || !TIME.matches(from) || !TIME.matches(to)) null else Time(days, from, to)
            }
            "wifi" -> json.optString("ssid").trim().takeIf { it.isNotEmpty() }?.let(::Wifi)
            "bluetooth" -> json.optString("address").takeIf { it.isNotBlank() }
                ?.let { Bluetooth(it, json.optString("name").ifBlank { it }) }
            "headphones" -> Headphones
            "place" -> {
                val lat = json.optDouble("lat", Double.NaN)
                val lng = json.optDouble("lng", Double.NaN)
                if (lat.isNaN() || lng.isNaN()) null
                else Place(lat, lng, json.optInt("radius", ProfileRules.RADII[1]).coerceAtLeast(1), json.optString("label"))
            }
            else -> null
        }
    }
}

private fun JSONArray.strings(): List<String> =
    (0 until length()).map { optString(it) }.filter { it.isNotBlank() }.distinct()
