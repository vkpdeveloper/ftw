package com.vkpdeveloper.ftw.profiles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class ProfileRulesTest {

    private val weekdays = ProfileRule.Time((1..5).toSet(), "09:00", "18:00")
    private val nights = ProfileRule.Time((1..7).toSet(), "22:30", "07:00")
    private val fridayNight = ProfileRule.Time(setOf(5), "23:00", "02:00")

    private fun at(weekday: Int, time: String, ssid: String? = null, places: Set<String> = emptySet()) =
        RuleConditions(weekday = weekday, minute = ProfileRules.minutes(time), ssid = ssid, places = places)

    private fun profile(id: String, vararg rules: ProfileRule) = Profile(id = id, name = id, switchWhen = rules.toList())

    @Test
    fun `a daytime span covers its days and stops at the end minute`() {
        assertTrue(ProfileRules.matches(weekdays, at(1, "09:00")))
        assertTrue(ProfileRules.matches(weekdays, at(5, "17:59")))
        assertFalse(ProfileRules.matches(weekdays, at(5, "18:00")))
        assertFalse(ProfileRules.matches(weekdays, at(6, "12:00")))
    }

    @Test
    fun `a span past midnight belongs to the day it started`() {
        assertTrue(ProfileRules.matches(fridayNight, at(5, "23:30")))
        // Early Saturday is still Friday night.
        assertTrue(ProfileRules.matches(fridayNight, at(6, "01:59")))
        assertFalse(ProfileRules.matches(fridayNight, at(6, "02:00")))
        // Early Friday belongs to Thursday, which isn't chosen.
        assertFalse(ProfileRules.matches(fridayNight, at(5, "01:00")))
        assertTrue(ProfileRules.matches(nights, at(1, "06:59")))
    }

    @Test
    fun `the same start and end means the whole day`() {
        val sunday = ProfileRule.Time(setOf(7), "00:00", "00:00")
        assertTrue(ProfileRules.matches(sunday, at(7, "15:00")))
        assertFalse(ProfileRules.matches(sunday, at(1, "15:00")))
    }

    @Test
    fun `the earlier profile wins and Personal never matches`() {
        val sleep = profile("sleep", nights)
        val work = profile("work", ProfileRule.Time((1..7).toSet(), "06:00", "23:59"))
        val profiles = listOf(sleep, work, Profile.PERSONAL)
        assertEquals(listOf("sleep", "work"), ProfileRules.matching(profiles, at(2, "06:30")))
        assertEquals("sleep", ProfileRules.decide(Profile.PERSONAL_ID, null, ProfileRules.matching(profiles, at(2, "06:30"))).target)
    }

    @Test
    fun `any one rule of a profile is enough`() {
        val work = profile("work", weekdays, ProfileRule.Wifi("Office"))
        assertEquals(listOf("work"), ProfileRules.matching(listOf(work, Profile.PERSONAL), at(6, "12:00", ssid = "Office")))
        assertEquals(emptyList<String>(), ProfileRules.matching(listOf(work, Profile.PERSONAL), at(6, "12:00", ssid = "Home")))
    }

    @Test
    fun `when a rule ends it goes to another matching profile, otherwise Personal`() {
        assertEquals(RuleDecision("gym", null), ProfileRules.decide("work", null, listOf("gym")))
        assertEquals(RuleDecision(Profile.PERSONAL_ID, null), ProfileRules.decide("work", null, emptyList()))
    }

    @Test
    fun `a manual switch holds until a rule starts or ends`() {
        // Switched to Focus by hand while Work's rule matched.
        val hold = setOf("work")
        assertEquals(RuleDecision("focus", hold), ProfileRules.decide("focus", hold, listOf("work")))
        // Work's rule ends: rules decide again.
        assertEquals(RuleDecision(Profile.PERSONAL_ID, null), ProfileRules.decide("focus", hold, emptyList()))
        // Sleep's rule starts: rules decide again.
        assertEquals(RuleDecision("sleep", null), ProfileRules.decide("focus", hold, listOf("sleep", "work")))
    }

    @Test
    fun `next time change is the next boundary of any time rule`() {
        val calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(2026, Calendar.NOVEMBER, 6, 17, 30)
        }
        val profiles = listOf(profile("work", weekdays), profile("sleep", nights))
        val next = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = ProfileRules.nextTimeChange(profiles, calendar)!! }
        assertEquals(18, next.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, next.get(Calendar.MINUTE))

        calendar.set(Calendar.HOUR_OF_DAY, 23)
        val tomorrow = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = ProfileRules.nextTimeChange(profiles, calendar)!! }
        assertEquals(7, tomorrow.get(Calendar.DAY_OF_MONTH))
        assertEquals(7, tomorrow.get(Calendar.HOUR_OF_DAY))

        assertNull(ProfileRules.nextTimeChange(listOf(profile("car", ProfileRule.Headphones)), calendar))
    }

    @Test
    fun `place radius is checked in metres`() {
        val place = ProfileRule.Place(52.52, 13.405, 100, "Home")
        // About 89 m north.
        assertTrue(ProfileRules.isInside(place, 52.5208, 13.405))
        // About 111 m north.
        assertFalse(ProfileRules.isInside(place, 52.521, 13.405))
        assertEquals(111.2, ProfileRules.distanceMeters(52.52, 13.405, 52.521, 13.405), 0.5)
    }

    @Test
    fun `offered radii stay where geofencing works`() {
        assertEquals(listOf(50, 100, 150), ProfileRules.RADII)
        assertTrue(ProfileRules.RADII.all { it >= 50 })
    }

    @Test
    fun `a place matches through its key`() {
        val place = ProfileRule.Place(52.52, 13.405, 100, "Home")
        val profile = profile("home", place)
        val inside = at(1, "12:00", places = setOf(ProfileRules.placeKey(place)))
        assertEquals(listOf("home"), ProfileRules.matching(listOf(profile), inside))
        assertEquals(emptyList<String>(), ProfileRules.matching(listOf(profile), at(1, "12:00")))
    }
}
