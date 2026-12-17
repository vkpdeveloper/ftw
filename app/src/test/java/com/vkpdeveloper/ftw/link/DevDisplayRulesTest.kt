package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.link.DevDisplayRules.Decision
import com.vkpdeveloper.ftw.link.DevDisplayRules.Slot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DevDisplayRulesTest {
    private val now = 10 * 60_000L
    private fun slot(id: Int, pkg: String?, agent: String = "Codex", mine: Boolean = true, since: Long = 0L, version: String? = null) =
        Slot(id, pkg, pkg?.substringAfterLast('.')?.replaceFirstChar { it.uppercase() }, agent, mine, since, version)

    private val never: (Slot) -> Boolean = { false }

    @Test
    fun aFirstRunGetsANewDisplay() {
        assertEquals(Decision.Make(emptyList()), DevDisplayRules.decide("com.a.todo", null, emptyList(), never, now))
    }

    @Test
    fun anAgentKeepsItsOwnDisplay() {
        val own = slot(4, "com.a.todo")
        assertEquals(Decision.Reuse(4), DevDisplayRules.decide("com.a.notes", own, listOf(slot(5, "com.b.chat")), never, now))
    }

    @Test
    fun anotherPackageRunsBesideOneUnderWay() {
        val others = listOf(slot(4, "com.a.todo"), slot(5, "com.a.todo.beta"))
        assertEquals(Decision.Make(emptyList()), DevDisplayRules.decide("com.a.todo.dev", null, others, never, now))
    }

    @Test
    fun theSamePackageWaitsWithWhoHasIt() {
        val others = listOf(slot(4, "com.a.todo", agent = "Claude Code", since = now - 3 * 60_000, version = "1.4 (14)"), slot(5, "com.b.chat", mine = false))
        val busy = DevDisplayRules.decide("com.a.todo", null, others, never, now) as Decision.Busy
        assertTrue(busy.message, busy.message.startsWith("Todo (com.a.todo) 1.4 (14) is already being tested by Claude Code on test display 4."))
        assertTrue(busy.message, busy.message.contains("- Todo (com.a.todo) 1.4 (14): Claude Code, test display 4, started 3 min ago"))
        assertTrue(busy.message, busy.message.contains("- Chat (com.b.chat): Codex on another computer, test display 5, started 10 min ago"))
    }

    @Test
    fun theSamePackageWaitsEvenForItsOwnDisplay() {
        val own = slot(4, "com.a.notes")
        assertTrue(DevDisplayRules.decide("com.a.todo", own, listOf(slot(5, "com.a.todo")), never, now) is Decision.Busy)
    }

    @Test
    fun aFullPhoneListsEveryRun() {
        val others = (1..5).map { slot(it, "com.a.app$it") }
        val busy = DevDisplayRules.decide("com.a.other", null, others, never, now) as Decision.Busy
        assertTrue(busy.message, busy.message.startsWith("All 5 test displays are in use."))
        assertEquals(5, busy.message.lines().count { it.startsWith("- ") })
    }

    @Test
    fun withMultiOffOneRunHasIt() {
        assertEquals(1, DevDisplayRules.max(false))
        assertEquals(DevDisplayRules.MAX, DevDisplayRules.max(true))
        val busy = DevDisplayRules.decide("com.a.other", null, listOf(slot(4, "com.a.todo")), never, now, max = 1) as Decision.Busy
        assertTrue(busy.message, busy.message.startsWith("Another run is using the test display."))
        assertTrue(busy.message, busy.message.contains("Multi test display"))
    }

    @Test
    fun idleRunsMakeRoomAndDontBlock() {
        val stale = slot(2, "com.a.todo")
        val others = listOf(stale) + (3..6).map { slot(it, "com.a.app$it") }
        val idle: (Slot) -> Boolean = { it.id == 2 }
        assertEquals(Decision.Make(listOf(2)), DevDisplayRules.decide("com.a.todo", null, others, idle, now))
    }

    @Test
    fun openingAnotherRunsAppIsRefusedButAnIdleOnesIsNot() {
        val others = listOf(slot(4, "com.a.todo", agent = "Claude Code"), slot(5, "com.b.chat"))
        val why = DevDisplayRules.taken("com.a.todo", others, never, now)
        assertTrue(why.orEmpty(), why.orEmpty().startsWith("Todo (com.a.todo) is already being tested by Claude Code on test display 4."))
        assertEquals(null, DevDisplayRules.taken("com.a.notes", others, never, now))
        assertEquals(null, DevDisplayRules.taken("com.a.todo", others, { it.id == 4 }, now))
    }

    @Test
    fun anAppADisplayIsSwitchingAwayFromStaysItsOwnUntilTheLaunchEnds() {
        val others = listOf(slot(4, "com.a.chat", agent = "Claude Code").copy(leaving = "com.a.todo"))
        val why = DevDisplayRules.taken("com.a.todo", others, never, now)
        assertTrue(why.orEmpty(), why.orEmpty().startsWith("com.a.todo is already being tested by Claude Code on test display 4."))
        assertTrue(DevDisplayRules.taken("com.a.chat", others, never, now) != null)
        assertEquals(null, DevDisplayRules.taken("com.a.notes", others, never, now))
    }

    @Test
    fun keysOnlyGoToAFieldOnTheRunsOwnDisplay() {
        assertTrue(DevDisplayRules.keysLandOn(7, 7))
        assertFalse(DevDisplayRules.keysLandOn(7, 8))
        assertFalse(DevDisplayRules.keysLandOn(0, 7))
        assertTrue(DevDisplayRules.keysLandOn(7, null))
    }

    @Test
    fun theKeyboardStaysHiddenOnlyWhileAFieldOnATestDisplayHasIt() {
        assertTrue(DevDisplayRules.keyboardHidden(open = true, focusDisplay = 7, hidden = false))
        assertFalse(DevDisplayRules.keyboardHidden(open = true, focusDisplay = 0, hidden = true))
        assertTrue(DevDisplayRules.keyboardHidden(open = true, focusDisplay = null, hidden = true))
        assertFalse(DevDisplayRules.keyboardHidden(open = true, focusDisplay = null, hidden = false))
        assertFalse(DevDisplayRules.keyboardHidden(open = false, focusDisplay = 7, hidden = true))
    }

    @Test
    fun aRunHidesTheKeyboardAheadUnlessAFieldOnThePhoneHasIt() {
        assertTrue(DevDisplayRules.hideAhead(null))
        assertTrue(DevDisplayRules.hideAhead(7))
        assertFalse(DevDisplayRules.hideAhead(0))
    }

    @Test
    fun versionsReadAsNameAndCode() {
        assertEquals("1.4 (14)", DevDisplayRules.version("1.4", 14))
        assertEquals("(14)", DevDisplayRules.version("", 14))
        assertEquals(null, DevDisplayRules.version(null, null))
    }

    @Test
    fun aScreenThatLandsOnThePhoneIsPutDownToTheRunOnlyWhenItLikelyCameFromIt() {
        val ignored = setOf("com.android.systemui", "launcher")
        // The app under test itself, newly in front on the phone.
        assertEquals(DevDisplayRules.PhoneLeak.SELF, DevDisplayRules.phoneScreen("a.test", "chat", "a.test", false, ignored))
        // Another app just after a step there.
        assertEquals(DevDisplayRules.PhoneLeak.LIKELY, DevDisplayRules.phoneScreen("browser", "chat", "a.test", true, ignored))
        // With no step just before, it's the person's own doing.
        assertNull(DevDisplayRules.phoneScreen("browser", "chat", "a.test", false, ignored))
        // Already in front, or the home screen, the system or the keyboard: nothing new.
        assertNull(DevDisplayRules.phoneScreen("chat", "chat", "a.test", true, ignored))
        assertNull(DevDisplayRules.phoneScreen("launcher", "chat", "a.test", true, ignored))
        assertNull(DevDisplayRules.phoneScreen("com.android.systemui", "chat", "a.test", true, ignored))
    }
}
