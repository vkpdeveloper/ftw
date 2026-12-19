package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.link.DevSwitchRules.Entry
import com.vkpdeveloper.ftw.link.DevSwitchRules.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DevSwitchRulesTest {
    private val tests = setOf("com.example.app")

    @Test
    fun `the list keeps the first before, in the order switches were first changed`() {
        var list = DevSwitchRules.record(emptyList(), "dark", "no", "yes")
        list = DevSwitchRules.record(list, "font_scale", "1", "1.3")
        list = DevSwitchRules.record(list, "dark", "yes", "auto")
        assertEquals(listOf(Entry("dark", "no", "auto"), Entry("font_scale", "1", "1.3")), list)
        // Set back to what it was: nothing differs, so it leaves the list.
        list = DevSwitchRules.record(list, "font_scale", "1.3", "1.3")
        assertEquals(listOf(Entry("dark", "no", "auto"), Entry("font_scale", "1", "1.3")), list)
        list = DevSwitchRules.record(list, "font_scale", "1.3", "1.0")
        assertEquals(listOf(Entry("dark", "no", "auto")), list)
    }

    @Test
    fun `the list survives being written and read back, and drops lines it doesn't know`() {
        val list = listOf(Entry("animations", "1,1,1", "0,0,0"), Entry("app_locale:com.example.app", "", "hi"), Entry("density", "reset", "480"))
        assertEquals(list, DevSwitchRules.decode(DevSwitchRules.encode(list)))
        val text = DevSwitchRules.encode(list) + "\nwifi\t1\t0\napp_locale:not a package\t\thi\ndark\tno\nanimations\t1\t0"
        assertEquals(list, DevSwitchRules.decode(text))
        assertEquals(emptyList<Entry>(), DevSwitchRules.decode(null))
    }

    @Test
    fun `restore puts back the newest change first and leaves what the person changed by hand`() {
        val list = listOf(Entry("dark", "no", "yes"), Entry("font_scale", "1", "1.3"), Entry("animations", "1,1,1", "0,0,0"), Entry("show_taps", "0", "1"))
        val now = mapOf("dark" to "yes", "font_scale" to "1.15", "animations" to "0,0,0", "show_taps" to "0")
        val steps = DevSwitchRules.plan(list) { now[it.key] }
        assertEquals(
            listOf(
                Step.AlreadyBack(list[3]),
                Step.PutBack(list[2]),
                Step.LeftAlone(list[1], "1.15"),
                Step.PutBack(list[0]),
            ),
            steps,
        )
        // Unreadable: put back anyway.
        assertEquals(listOf(Step.PutBack(list[0])), DevSwitchRules.plan(listOf(list[0])) { null })
    }

    @Test
    fun `animation scales stopped between their three writes are still put back`() {
        val e = Entry("animations", "1,1,1", "0,0,0")
        assertEquals(listOf(Step.PutBack(e)), DevSwitchRules.plan(listOf(e)) { "0,1,1" })
        assertEquals(listOf(Step.PutBack(e)), DevSwitchRules.plan(listOf(e)) { "1,0,1.0" })
        // A scale the person set by hand to something else is theirs.
        assertEquals(listOf(Step.LeftAlone(e, "0,2,1")), DevSwitchRules.plan(listOf(e)) { "0,2,1" })
    }

    @Test
    fun `an on-off switch flips from what it reads, and a language listed twice is kept once`() {
        assertEquals("off", DevSwitchRules.flipped("1"))
        assertEquals("off", DevSwitchRules.flipped("true"))
        assertEquals("on", DevSwitchRules.flipped("0"))
        assertEquals("on", DevSwitchRules.flipped("false"))
        assertEquals("fr,en-US", DevSwitchRules.target("app_locale", "fr,en-US,FR", 34, 420))
        assertEquals("hi", DevSwitchRules.target("app_locale", "hi,hi", 34, 420))
    }

    @Test
    fun `values come in one form, and what the phone can't take is refused`() {
        assertEquals("yes", DevSwitchRules.target("dark", "Dark", 34, 420))
        assertEquals("auto", DevSwitchRules.target("dark", "system", 34, 420))
        assertEquals("1.3", DevSwitchRules.target("font_scale", "1.30", 30, 420))
        assertEquals("2", DevSwitchRules.target("font_scale", "2x", 34, 420))
        assertThrows(IllegalArgumentException::class.java) { DevSwitchRules.target("font_scale", "2", 33, 420) }
        assertThrows(IllegalArgumentException::class.java) { DevSwitchRules.target("font_scale", "1.4", 34, 420) }
        assertEquals("reset", DevSwitchRules.target("density", "default", 34, 420))
        assertEquals("546", DevSwitchRules.target("density", "largest", 34, 420))
        assertEquals("357", DevSwitchRules.target("density", "smaller", 34, 420))
        assertEquals("480", DevSwitchRules.target("density", "480", 34, 420))
        assertThrows(IllegalArgumentException::class.java) { DevSwitchRules.target("density", "2000", 34, 420) }
        assertThrows(IllegalArgumentException::class.java) { DevSwitchRules.target("density", "larger", 34, 0) }
        assertEquals("hi", DevSwitchRules.target("app_locale", "hi", 33, 420))
        assertEquals("en-US,fr", DevSwitchRules.target("app_locale", "en-US,fr", 34, 420))
        assertEquals("", DevSwitchRules.target("app_locale", "system", 34, 420))
        assertThrows(IllegalArgumentException::class.java) { DevSwitchRules.target("app_locale", "hi", 32, 420) }
        assertThrows(IllegalArgumentException::class.java) { DevSwitchRules.target("app_locale", "hi;reboot", 34, 420) }
        assertEquals("0,0,0", DevSwitchRules.target("animations", "off", 34, 420))
        assertEquals("0.5,0.5,0.5", DevSwitchRules.target("animations", "0.5", 34, 420))
        assertEquals("1", DevSwitchRules.target("show_taps", "on", 34, 420))
        assertEquals("false", DevSwitchRules.target("layout_bounds", "off", 34, 420))
        assertThrows(IllegalArgumentException::class.java) { DevSwitchRules.target("wifi", "off", 34, 420) }
        assertEquals(listOf("0.85", "1", "1.15", "1.3"), DevSwitchRules.fontScales(33))
    }

    @Test
    fun `what the phone prints reads as a value`() {
        assertEquals("yes", DevSwitchRules.parse("dark", listOf("Night mode: yes\n")))
        assertEquals("custom_schedule", DevSwitchRules.parse("dark", listOf("Night mode: custom_schedule")))
        assertEquals("1", DevSwitchRules.parse("font_scale", listOf("null")))
        assertEquals("1.3", DevSwitchRules.parse("font_scale", listOf("1.3")))
        assertEquals("1", DevSwitchRules.parse("font_scale", listOf("1.0")))
        assertEquals("reset", DevSwitchRules.parse("density", listOf("Physical density: 420")))
        assertEquals("480", DevSwitchRules.parse("density", listOf("Physical density: 420\nOverride density: 480")))
        assertNull(DevSwitchRules.parse("density", listOf("Error")))
        assertEquals("1,0.5,1", DevSwitchRules.parse("animations", listOf("null", "0.5", "1.0")))
        assertEquals("0", DevSwitchRules.parse("show_taps", listOf("null")))
        assertEquals("false", DevSwitchRules.parse("layout_bounds", listOf("")))
        assertEquals("true", DevSwitchRules.parse("layout_bounds", listOf("true")))
    }

    @Test
    fun `every command a switch runs is one the shell policy allows`() {
        val values = mapOf(
            "dark" to listOf("yes", "no", "auto"),
            "font_scale" to DevSwitchRules.FONT_SCALES,
            "density" to listOf("reset", "72", "480", "1000"),
            "app_locale:com.example.app" to listOf("", "hi", "en-US,fr"),
            "animations" to listOf("0,0,0", "0.5,0.5,0.5", "1,1,1", "5,5,5"),
            "show_taps" to listOf("0", "1"),
            "pointer_location" to listOf("0", "1"),
            "dont_keep_activities" to listOf("0", "1"),
            "layout_bounds" to listOf("true", "false"),
        )
        assertEquals(DevSwitchRules.SETTINGS.toSet(), values.keys.map(DevSwitchRules::settingOf).toSet())
        for ((key, all) in values) {
            for (value in all) for (argv in DevSwitchRules.sets(key, value)) assertNull(argv.joinToString(" "), DevShellPolicy.check(argv, tests))
            for (argv in DevSwitchRules.reads(DevSwitchRules.settingOf(key))) assertNull(argv.joinToString(" "), DevShellPolicy.check(argv, tests))
        }
        // Another app's language is never set.
        assertTrue(DevSwitchRules.sets("app_locale:com.whatsapp", "hi").all { DevShellPolicy.check(it, tests) != null })
    }

    @Test
    fun `labels read as the notification shows them`() {
        val labels = listOf(Entry("dark", "no", "yes"), Entry("font_scale", "1", "1.3"), Entry("animations", "1,1,1", "0,0,0"), Entry("density", "reset", "546"), Entry("app_locale:com.example.app", "", "hi"))
            .map { DevSwitchRules.label(it, 420, appName = { "Todo" }, language = { "Hindi" }) }
        assertEquals("Test switches on: Dark, Text 1.3×, Animations off, Display Largest, Hindi in Todo", DevSwitchRules.summary(labels))
        assertEquals("3 changed · Restore all", DevSwitchRules.header(3))
        assertEquals("Undone: Dark. Left as you set them since: Text 1.3×.", DevSwitchRules.restoreText(listOf("Dark"), listOf("Text 1.3×"), emptyList()))
    }

    @Test
    fun `a dark mode on its own schedule can't be put back, so it isn't changed`() {
        assertTrue(DevSwitchRules.canRestore("dark", "auto"))
        assertEquals(false, DevSwitchRules.canRestore("dark", "custom_schedule"))
        assertTrue(DevSwitchRules.canRestore("font_scale", "1.1"))
    }

    @Test
    fun `an agent's shell sends the new switches to dev_switch, so they're put back`() {
        assertTrue(DevSwitchRules.isSwitchCommand(listOf("wm", "density", "480")))
        assertTrue(DevSwitchRules.isSwitchCommand(listOf("wm", "density", "reset")))
        assertTrue(DevSwitchRules.isSwitchCommand(listOf("settings", "put", "system", "show_touches", "1")))
        assertTrue(DevSwitchRules.isSwitchCommand(listOf("cmd", "locale", "set-app-locales", "com.example.app", "--locales", "hi")))
        assertTrue(DevSwitchRules.isSwitchCommand(listOf("setprop", "debug.layout", "true")))
        assertEquals(false, DevSwitchRules.isSwitchCommand(listOf("wm", "density")))
        assertEquals(false, DevSwitchRules.isSwitchCommand(listOf("settings", "get", "system", "show_touches")))
        assertEquals(false, DevSwitchRules.isSwitchCommand(listOf("settings", "put", "global", "animator_duration_scale", "0")))
    }

    @Test
    fun `restore goes on past a switch the shell policy refuses, and stops only when the lane is gone`() {
        // The policy's refusal of one command (a before value it won't set) is "denied".
        assertEquals(false, DevSwitchRules.laneLost("denied"))
        // Not paired, unreachable or out of time: the rest waits for the lane.
        assertEquals(true, DevSwitchRules.laneLost("failed"))
        assertEquals(true, DevSwitchRules.laneLost("busy"))
    }

    @Test
    fun `forget the list shows while the list can't be put back`() {
        assertEquals(false, DevSwitchRules.mayForget(listed = false, paired = false, restoreFailed = true))
        assertEquals(true, DevSwitchRules.mayForget(listed = true, paired = false, restoreFailed = false))
        // Paired, but Restore left switches it couldn't undo: still reachable.
        assertEquals(true, DevSwitchRules.mayForget(listed = true, paired = true, restoreFailed = true))
        assertEquals(false, DevSwitchRules.mayForget(listed = true, paired = true, restoreFailed = false))
    }
}
