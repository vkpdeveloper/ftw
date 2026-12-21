package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.link.DevDisplayRules.Decision
import com.vkpdeveloper.ftw.link.DevDisplayRules.Slot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundRulesTest {
    private val now = 10 * 60_000L
    private val never: (Slot) -> Boolean = { false }
    private fun slot(id: Int, pkg: String?, hidden: Boolean = true, agent: String = "Claude Code") =
        Slot(id, pkg, pkg?.substringAfterLast('.')?.replaceFirstChar { it.uppercase() }, agent, true, 0L, hidden = hidden)

    @Test
    fun offInLabsIsSaidFirstOnTheFullBuild() {
        assertEquals(BackgroundRules.OFF, BackgroundRules.refusal(full = true, on = false, sdk = 34, lane = "connected", laneWhy = ""))
        assertEquals(BackgroundRules.NOT_THIS_BUILD, BackgroundRules.refusal(full = false, on = true, sdk = 34, lane = "connected", laneWhy = ""))
    }

    @Test
    fun itNeedsAndroid12AndTheLane() {
        assertEquals(BackgroundRules.TOO_OLD, BackgroundRules.refusal(full = true, on = true, sdk = 30, lane = "unsupported", laneWhy = ""))
        val why = BackgroundRules.refusal(full = true, on = true, sdk = 34, lane = "unpaired", laneWhy = "The debugging lane isn't paired.")!!
        assertTrue(why, why.startsWith(BackgroundRules.NEEDS_LANE))
        assertTrue(why, why.endsWith("Now: The debugging lane isn't paired."))
    }

    @Test
    fun aPairedOrConnectedLaneIsEnough() {
        assertNull(BackgroundRules.refusal(full = true, on = true, sdk = 31, lane = "paired", laneWhy = ""))
        assertNull(BackgroundRules.refusal(full = true, on = true, sdk = 35, lane = "connected", laneWhy = ""))
    }

    @Test
    fun theAppInFrontOnThePersonsScreenStaysThere() {
        val why = BackgroundRules.inFront("com.whatsapp", "WhatsApp", "com.whatsapp")!!
        assertTrue(why, why.startsWith("WhatsApp is open on the person's screen now"))
        assertNull(BackgroundRules.inFront("com.whatsapp", "WhatsApp", "com.vkpdeveloper.ftw"))
        assertNull(BackgroundRules.inFront("com.whatsapp", "WhatsApp", null))
    }

    @Test
    fun anAgentKeepsItsOwnHiddenDisplay() {
        assertEquals(Decision.Reuse(3), BackgroundRules.decide(slot(3, "com.a.maps"), listOf(slot(4, "com.b.mail")), never, now))
    }

    @Test
    fun aNewRunGetsADisplayAndIdleOnesMakeRoom() {
        assertEquals(Decision.Make(emptyList()), BackgroundRules.decide(null, emptyList(), never, now))
        val others = (1..BackgroundRules.MAX).map { slot(it, "com.a.app$it") }
        assertEquals(Decision.Make(listOf(2)), BackgroundRules.decide(null, others, { it.id == 2 }, now))
    }

    @Test
    fun allDisplaysInUseIsBusyWithWhoHasThem() {
        val others = listOf(slot(1, "com.a.maps"), slot(2, "com.a.todo", hidden = false)) + (3..BackgroundRules.MAX).map { slot(it, "com.a.app$it") }
        val busy = BackgroundRules.decide(null, others, never, now) as Decision.Busy
        assertTrue(busy.message, busy.message.startsWith("All ${BackgroundRules.MAX} hidden displays are in use."))
        assertTrue(busy.message, busy.message.contains("- Maps (com.a.maps): Claude Code, hidden display 1"))
        assertTrue(busy.message, busy.message.contains("- Todo (com.a.todo): Claude Code, test display 2"))
    }

    @Test
    fun anAppInABackgroundRunIsTakenWithItsWording() {
        val why = DevDisplayRules.taken("com.a.maps", listOf(slot(6, "com.a.maps")), never, now)!!
        assertTrue(why, why.startsWith("Maps (com.a.maps) is open in Claude Code's background run on hidden display 6"))
    }

    @Test
    fun launchesAsTheLauncherDoesSoAnExistingTaskMoves() {
        assertEquals(
            listOf("am", "start", "--display", "7", "-W", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-f", "0x10200000", "-n", "com.a/.Main"),
            BackgroundRules.launch(7, "com.a/.Main", fresh = false),
        )
        assertTrue(BackgroundRules.launch(0, "com.a/.Main", fresh = true).containsAll(listOf("--display", "0", "-S")))
    }

    @Test
    fun anIntentBecomesAmStartArguments() {
        val parts = BackgroundRules.IntentParts(
            action = "android.intent.action.VIEW",
            data = "https://example.com/a b",
            type = null,
            categories = listOf("android.intent.category.BROWSABLE"),
            pkg = "com.android.chrome",
            component = null,
            extras = mapOf("z" to true, "a" to "hello world", "n" to 5, "l" to 7L, "none" to null),
        )
        assertEquals(
            listOf(
                "am", "start", "--display", "4", "-W",
                "-a", "android.intent.action.VIEW",
                "-d", "https://example.com/a b",
                "-c", "android.intent.category.BROWSABLE",
                "--es", "a", "hello world",
                "--el", "l", "7",
                "--ei", "n", "5",
                "--esn", "none",
                "--ez", "z", "true",
                "-p", "com.android.chrome",
            ),
            BackgroundRules.intent(4, parts),
        )
    }

    @Test
    fun aComponentWinsOverThePackageAndOddExtrasCantGo() {
        val parts = BackgroundRules.IntentParts("a", null, "text/plain", emptyList(), "com.a", "com.a/.Share", emptyMap())
        val argv = BackgroundRules.intent(2, parts)!!
        assertTrue(argv.containsAll(listOf("-t", "text/plain", "-n", "com.a/.Share")))
        assertFalse(argv.contains("-p"))
        assertNull(BackgroundRules.intent(2, parts.copy(extras = mapOf("list" to listOf(1)))))
    }

    @Test
    fun amStartFailuresAreFound() {
        assertNull(BackgroundRules.startFailure("Starting: Intent { act=android.intent.action.MAIN }\nStatus: ok\nComplete"))
        assertNull(BackgroundRules.startFailure("Warning: Activity not started, its current task has been brought to the front\nStatus: ok"))
        assertEquals("Error: Activity class {com.a/.X} does not exist.", BackgroundRules.startFailure("Starting: Intent\nError: Activity class {com.a/.X} does not exist."))
        assertNull(BackgroundRules.startFailure("Starting: Intent { act=android.intent.action.MAIN cmp=com.example/.ExceptionActivity }\nStatus: ok"))
        assertEquals("java.lang.SecurityException: Permission Denial", BackgroundRules.startFailure("Starting: Intent\njava.lang.SecurityException: Permission Denial"))
        val denied = BackgroundRules.startFailure("Exception occurred while executing 'start':\njava.lang.SecurityException: Permission Denial")
        assertTrue(denied, denied!!.contains("Exception"))
    }

    @Test
    fun aBlackPictureIsTold() {
        assertTrue(BackgroundRules.allDark(IntArray(16) { 0xFF000000.toInt() or 0x050505 }))
        assertFalse(BackgroundRules.allDark(IntArray(16) { if (it == 9) 0xFFFFFFFF.toInt() else 0xFF000000.toInt() }))
        assertFalse(BackgroundRules.allDark(IntArray(0)))
    }
}
