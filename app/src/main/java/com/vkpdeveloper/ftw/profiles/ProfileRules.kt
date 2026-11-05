package com.vkpdeveloper.ftw.profiles

import java.util.Calendar
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** What the phone looks like right now, as far as rules care. */
data class RuleConditions(
    /** ISO weekday, 1 = Monday. */
    val weekday: Int,
    /** Minutes since local midnight. */
    val minute: Int,
    val ssid: String? = null,
    val bluetooth: Set<String> = emptySet(),
    val headphones: Boolean = false,
    /** [ProfileRules.placeKey] of every place the phone is inside. */
    val places: Set<String> = emptySet(),
)

/** Result of a rule check: the profile to be in, and the manual hold to keep. */
data class RuleDecision(val target: String, val hold: Set<String>?)

/** Pure rule logic, kept apart from Android so it can be tested directly. */
object ProfileRules {

    /**
     * Place sizes offered, in metres. Android's geofencing is only reliable
     * from about 100 m, so the smallest is kept at 50 rather than 30: anything
     * tighter mostly never fires.
     */
    val RADII = listOf(50, 100, 150)

    fun placeKey(place: ProfileRule.Place): String = "%.5f,%.5f,%d".format(java.util.Locale.US, place.lat, place.lng, place.radius)

    fun matches(rule: ProfileRule, c: RuleConditions): Boolean = when (rule) {
        is ProfileRule.Time -> timeMatches(rule, c.weekday, c.minute)
        is ProfileRule.Wifi -> c.ssid != null && rule.ssid.equals(c.ssid, ignoreCase = false)
        is ProfileRule.Bluetooth -> rule.address in c.bluetooth
        ProfileRule.Headphones -> c.headphones
        is ProfileRule.Place -> placeKey(rule) in c.places
    }

    fun timeMatches(rule: ProfileRule.Time, weekday: Int, minute: Int): Boolean {
        val from = minutes(rule.from)
        val to = minutes(rule.to)
        return when {
            // Same start and end: the whole of each chosen day.
            from == to -> weekday in rule.days
            from < to -> weekday in rule.days && minute in from until to
            // Past midnight: tonight's part belongs to today, the early hours to yesterday.
            else -> (weekday in rule.days && minute >= from) || (previousDay(weekday) in rule.days && minute < to)
        }
    }

    /** Ids of every profile with a matching rule, highest priority first. */
    fun matching(profiles: List<Profile>, c: RuleConditions): List<String> =
        profiles.filter { !it.isPersonal && it.switchWhen.any { rule -> matches(rule, c) } }.map { it.id }

    /**
     * A manual switch holds while the set of matching profiles stays the same
     * as when the user switched ([hold]). Once any rule starts or ends, rules
     * decide again: the highest matching profile, or Personal when none match.
     */
    fun decide(active: String, hold: Set<String>?, matching: List<String>): RuleDecision {
        if (hold != null && hold == matching.toSet()) return RuleDecision(active, hold)
        return RuleDecision(matching.firstOrNull() ?: Profile.PERSONAL_ID, null)
    }

    /**
     * The next moment, after [now], at which any time rule starts or ends, or
     * null when there are no time rules. Looks at most eight days ahead.
     */
    fun nextTimeChange(profiles: List<Profile>, now: Calendar): Long? {
        val times = profiles.flatMap { it.switchWhen }.filterIsInstance<ProfileRule.Time>()
            .flatMap { listOf(minutes(it.from), minutes(it.to)) }
            .distinct()
            .sorted()
        if (times.isEmpty()) return null
        val nowMinute = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        for (dayOffset in 0..8) {
            val candidates = if (dayOffset == 0) times.filter { it > nowMinute } else times
            val minute = candidates.firstOrNull() ?: continue
            val at = (now.clone() as Calendar).apply {
                add(Calendar.DAY_OF_YEAR, dayOffset)
                set(Calendar.HOUR_OF_DAY, minute / 60)
                set(Calendar.MINUTE, minute % 60)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            return at.timeInMillis
        }
        return null
    }

    /** Great-circle distance in metres. */
    fun distanceMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLng / 2).pow(2)
        return 2 * r * asin(sqrt(a))
    }

    fun isInside(place: ProfileRule.Place, lat: Double, lng: Double): Boolean =
        distanceMeters(place.lat, place.lng, lat, lng) <= place.radius

    fun isoWeekday(calendar: Calendar): Int = when (calendar.get(Calendar.DAY_OF_WEEK)) {
        Calendar.MONDAY -> 1
        Calendar.TUESDAY -> 2
        Calendar.WEDNESDAY -> 3
        Calendar.THURSDAY -> 4
        Calendar.FRIDAY -> 5
        Calendar.SATURDAY -> 6
        else -> 7
    }

    fun minutes(time: String): Int {
        val (h, m) = time.split(":").map { it.toIntOrNull() ?: 0 }
        return h * 60 + m
    }

    private fun previousDay(weekday: Int): Int = if (weekday == 1) 7 else weekday - 1
}
