package com.vkpdeveloper.ftw.ranker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageSnapshotTest {
    private val byName = compareBy<String> { it }

    private fun UsageSnapshot.rank(query: String, tiers: Map<String, Int>) =
        order(tiers.keys.toList(), query, { it }, { tiers.getValue(it) }, byName)

    @Test
    fun `a count halves every two weeks`() {
        val now = 100 * Fade.HALF_LIFE_MS
        assertEquals(1.0, Fade.factor(now, now), 0.0)
        assertEquals(0.5, Fade.factor(now - Fade.HALF_LIFE_MS, now), 1e-9)
        assertEquals(0.125, Fade.factor(now - 3 * Fade.HALF_LIFE_MS, now), 1e-9)
        // A clock that went backwards never grows a count.
        assertEquals(1.0, Fade.factor(now + 1_000, now), 0.0)
    }

    @Test
    fun `usage orders inside a match tier but never lifts a weaker match`() {
        val usage = UsageSnapshot(mapOf("paytm" to 30.0, "gpay" to 5.0, "maps" to 50.0))
        val tiers = mapOf("gpay" to 95, "paytm" to 95, "maps" to 72)
        assertEquals(listOf("paytm", "gpay", "maps"), usage.rank("pa", tiers))
    }

    @Test
    fun `a new habit beats an old one once the old one fades`() {
        val now = 100 * Fade.HALF_LIFE_MS
        val eightWeeksAgo = now - 4 * Fade.HALF_LIFE_MS
        // 40 opens two months ago are worth 2.5 today, less than 6 this week.
        val usage = UsageSnapshot(mapOf("phonepe" to 40 * Fade.factor(eightWeeksAgo, now), "paytm" to 6.0))
        assertEquals(listOf("paytm", "phonepe"), usage.rank("p", mapOf("phonepe" to 95, "paytm" to 95)))
    }

    @Test
    fun `what you open at this time of day goes first`() {
        val usage = UsageSnapshot(
            opens = mapOf("news" to 10.0, "music" to 10.0),
            lifts = listOf(mapOf("music" to 5.0)),
        )
        assertTrue(usage.score("music") > usage.score("news"))
        // An item never opened at this time is pulled toward its usual share, not to zero.
        assertTrue(usage.score("news") > usage.score("unknown"))
    }

    @Test
    fun `a prefix you keep finishing on puts that result first`() {
        val usage = UsageSnapshot(
            opens = mapOf("calendar" to 20.0, "chrome" to 30.0, "uber" to 3.0),
            prefixes = mapOf("c" to mapOf("uber" to 3.0)),
        )
        // Uber only matches "c" through its alias "cabs", a weaker tier.
        val tiers = mapOf("calendar" to 95, "chrome" to 95, "uber" to 90)
        assertEquals(listOf("uber", "chrome", "calendar"), usage.rank("c", tiers))
        assertEquals(listOf("uber", "chrome", "calendar"), usage.rank("C ", tiers))
        assertEquals(listOf("chrome", "calendar", "uber"), usage.rank("ch", tiers))
    }

    @Test
    fun `a split or abandoned prefix does not jump`() {
        val tiers = mapOf("chrome" to 95, "uber" to 90)
        val opens = mapOf("chrome" to 30.0, "uber" to 3.0)
        val giveUps = UsageSnapshot(opens, prefixes = mapOf("c" to mapOf("uber" to 2.0, UsageStore.GIVE_UP to 2.0)))
        assertEquals(listOf("chrome", "uber"), giveUps.rank("c", tiers))
        val once = UsageSnapshot(opens, prefixes = mapOf("c" to mapOf("uber" to 1.0)))
        assertEquals(listOf("chrome", "uber"), once.rank("c", tiers))
    }

    @Test
    fun `only the first three letters are ever kept`() {
        assertEquals(listOf("w", "wh", "wha"), UsageSnapshot.prefixesOf("WhatsApp Web"))
        assertEquals(listOf("a", "a b"), UsageSnapshot.prefixesOf("a b"))
        assertEquals(emptyList<String>(), UsageSnapshot.prefixesOf("  "))
        assertNull(UsageSnapshot.prefixKey("whats"))
        assertEquals("wha", UsageSnapshot.prefixKey("Wha"))
    }

    @Test
    fun `suggestions are the most used, never the unopened`() {
        val usage = UsageSnapshot(mapOf("a" to 1.0, "b" to 9.0, "c" to 4.0))
        assertEquals(listOf("b", "c"), usage.best(listOf("a", "b", "c", "never"), 2))
        assertEquals(emptyList<String>(), UsageSnapshot.EMPTY.best(listOf("a"), 4))
    }
}
