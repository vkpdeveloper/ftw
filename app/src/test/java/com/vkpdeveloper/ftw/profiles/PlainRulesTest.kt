package com.vkpdeveloper.ftw.profiles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlainRulesTest {
    private val work = Profile(id = "w", name = "Work")
    private val home = ProfileRule.Place(1.0, 2.0, 150, "Home")
    private val profiles = listOf(work.copy(switchWhen = listOf(home)), Profile.PERSONAL)
    private val car = PlainRules.Device("AA:BB", "Hyundai Car Audio")

    @Test
    fun aSentenceBecomesAnExistingRuleOnANewProfile() {
        val answer = """Sure: {"profile":"Drive","when":{"type":"bluetooth","name":"car audio"},"dnd":true,"ringer":null,"skipped":["text Riya","resume podcast"]}"""
        val made = PlainRules.parse(answer, profiles, listOf(car), listOf(home)) as PlainRules.Result.Made
        assertEquals(ProfileRule.Bluetooth("AA:BB", "Hyundai Car Audio"), made.draft.rule)
        assertNull(made.draft.profileId)
        assertEquals(true, made.draft.dnd)
        assertEquals(listOf("text Riya", "resume podcast"), made.draft.skipped)
    }

    @Test
    fun knownNamesMatchAndUnknownOnesSayWhy() {
        val atHome = PlainRules.parse("""{"profile":"work","when":{"type":"place","label":"home"},"ringer":"silent"}""", profiles, emptyList(), listOf(home))
        assertEquals("w", (atHome as PlainRules.Result.Made).draft.profileId)
        assertEquals(home, atHome.draft.rule)
        assertEquals("silent", atHome.draft.ringer)

        val gym = PlainRules.parse("""{"profile":"Work","when":{"type":"place","label":"gym"}}""", profiles, emptyList(), listOf(home))
        assertTrue((gym as PlainRules.Result.Failed).message.contains("gym"))
        assertTrue(PlainRules.parse("""{"profile":"Personal","when":{"type":"headphones"}}""", profiles, emptyList(), emptyList()) is PlainRules.Result.Failed)
    }
}
