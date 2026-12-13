package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.analytics.Analytics.Feature
import com.vkpdeveloper.ftw.chatgpt.tools.ClockRequest
import com.vkpdeveloper.ftw.link.LinkSystem.Command
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Calendar

class LinkSystemTest {
    @Test
    fun `commands parse by their wire names and nothing else`() {
        assertEquals(Command.TORCH_ON, LinkSystem.parse("torch_on"))
        assertEquals(Command.TORCH_OFF, LinkSystem.parse("torch_off"))
        assertEquals(Command.TORCH_TOGGLE, LinkSystem.parse("torch_toggle"))
        assertEquals(Command.LOCK, LinkSystem.parse("lock"))
        assertEquals(Command.SCREENSHOT, LinkSystem.parse("screenshot"))
        assertEquals(Command.NOTIFICATIONS, LinkSystem.parse("notifications"))
        assertEquals(Command.QUICK_SETTINGS, LinkSystem.parse("quick_settings"))
        assertEquals(Command.RECENTS, LinkSystem.parse("recents"))
        assertEquals(Command.WIFI_PANEL, LinkSystem.parse("wifi_panel"))
        assertEquals(Command.BLUETOOTH_PANEL, LinkSystem.parse("bluetooth_panel"))
        assertEquals(Command.INTERNET_PANEL, LinkSystem.parse("internet_panel"))
        assertEquals(Command.VOLUME_PANEL, LinkSystem.parse("volume_panel"))
        // The drawer's own commands a computer may not run.
        listOf("home", "back", "power_menu", "dnd_on", "deep_mode_on", "computer_remote", "TORCH_ON", "", null).forEach {
            assertNull(it, LinkSystem.parse(it))
        }
    }

    @Test
    fun `each command runs the drawer's own command`() {
        assertEquals("torch_toggle", Command.TORCH_ON.helperId)
        assertEquals("lock", Command.LOCK.helperId)
        assertEquals("screenshot", Command.SCREENSHOT.helperId)
        assertEquals("bluetooth_panel", Command.BLUETOOTH_PANEL.helperId)
        assertEquals(setOf(Command.TORCH_ON, Command.TORCH_OFF, Command.TORCH_TOGGLE), Command.entries.filter { it.torch }.toSet())
        assertEquals(
            setOf(Command.LOCK, Command.SCREENSHOT, Command.NOTIFICATIONS, Command.QUICK_SETTINGS, Command.RECENTS),
            Command.entries.filter { it.accessibility }.toSet(),
        )
        assertFalse(Command.LOCK.needsUnlocked)
        assertFalse(Command.NOTIFICATIONS.needsUnlocked)
        assertTrue(Command.WIFI_PANEL.needsUnlocked)
        assertTrue(Command.RECENTS.needsUnlocked)
    }

    @Test
    fun `the bar's requests count as their neighbours in usage stats`() {
        assertEquals(Feature.COMPUTER_DEVICE, LinkFeatures.usageOf("system.run"))
        assertEquals(Feature.COMPUTER_DEVICE, LinkFeatures.usageOf("clock.set"))
        assertEquals(Feature.COMPUTER_DEVICE, LinkFeatures.usageOf("device.glance"))
        assertEquals(Feature.COMPUTER_CALLS, LinkFeatures.usageOf("contacts.list"))
        assertEquals(Feature.COMPUTER_PHONE_FILES, LinkFeatures.usageOf("files.search"))
    }

    @Test
    fun `lock and screenshot need Android 9 and the internet panel Android 10`() {
        assertEquals("Needs Android 9 on the phone", LinkSystem.tooOld(Command.LOCK, 27))
        assertEquals("Needs Android 9 on the phone", LinkSystem.tooOld(Command.SCREENSHOT, 26))
        assertNull(LinkSystem.tooOld(Command.LOCK, 28))
        assertEquals("Needs Android 10 on the phone", LinkSystem.tooOld(Command.INTERNET_PANEL, 28))
        assertNull(LinkSystem.tooOld(Command.INTERNET_PANEL, 29))
        assertNull(LinkSystem.tooOld(Command.TORCH_TOGGLE, 24))
        assertNull(LinkSystem.tooOld(Command.WIFI_PANEL, 24))
    }

    private fun at(hour: Int, minute: Int) = Calendar.getInstance().apply {
        set(2026, Calendar.DECEMBER, 13, hour, minute, 30)
    }

    @Test
    fun `an alarm comes at a time or in some minutes, past midnight too`() {
        assertEquals(
            ClockRequest.Alarm(7, 5, "Gym"),
            LinkSystem.parseClock(JSONObject().put("kind", "alarm").put("hour", 7).put("minute", 5).put("label", "  Gym "), at(22, 0)),
        )
        assertEquals(
            ClockRequest.Alarm(0, 5, null),
            LinkSystem.parseClock(JSONObject().put("kind", "alarm").put("inMinutes", 15), at(23, 50)),
        )
        assertEquals(
            ClockRequest.Alarm(10, 45, null),
            LinkSystem.parseClock(JSONObject().put("kind", "alarm").put("inMinutes", 45).put("label", ""), at(10, 0)),
        )
    }

    @Test
    fun `a timer takes seconds and a label that is words`() {
        assertEquals(ClockRequest.Timer(600, "Tea"), LinkSystem.parseClock(JSONObject().put("kind", "timer").put("seconds", 600).put("label", "Tea")))
        assertEquals(ClockRequest.Timer(90, null), LinkSystem.parseClock(JSONObject().put("kind", "timer").put("seconds", 90.0).put("label", 5)))
        assertEquals(ClockRequest.Timer(5, null), LinkSystem.parseClock(JSONObject().put("kind", "timer").put("seconds", 5).put("label", JSONObject.NULL)))
    }

    private fun refused(code: String, m: JSONObject) {
        try {
            LinkSystem.parseClock(m)
            fail("expected $code for $m")
        } catch (e: LinkError) {
            assertEquals(code, e.code)
        }
    }

    @Test
    fun `anything else is refused in plain words`() {
        refused("failed", JSONObject().put("kind", "alarm").put("hour", 24).put("minute", 0))
        refused("failed", JSONObject().put("kind", "alarm").put("hour", 7).put("minute", 1.5))
        refused("failed", JSONObject().put("kind", "alarm").put("hour", 7))
        refused("failed", JSONObject().put("kind", "alarm").put("hour", "7").put("minute", 0))
        refused("failed", JSONObject().put("kind", "alarm").put("inMinutes", 0))
        refused("failed", JSONObject().put("kind", "alarm").put("inMinutes", 24 * 60 + 1))
        refused("failed", JSONObject().put("kind", "timer").put("seconds", 0))
        refused("failed", JSONObject().put("kind", "timer").put("seconds", 86_401))
        refused("unsupported", JSONObject().put("kind", "stopwatch"))
        refused("unsupported", JSONObject())
    }

    @Test
    fun `alarm times read the way the phone shows them`() {
        assertEquals("7:05 AM", LinkSystem.alarmText(7, 5, h24 = false))
        assertEquals("12:00 AM", LinkSystem.alarmText(0, 0, h24 = false))
        assertEquals("12:30 PM", LinkSystem.alarmText(12, 30, h24 = false))
        assertEquals("11:59 PM", LinkSystem.alarmText(23, 59, h24 = false))
        assertEquals("07:05", LinkSystem.alarmText(7, 5, h24 = true))
        assertEquals("23:59", LinkSystem.alarmText(23, 59, h24 = true))
    }

    @Test
    fun `timer lengths read in whole units`() {
        assertEquals("10 minutes", LinkSystem.durationText(600))
        assertEquals("1 minute", LinkSystem.durationText(60))
        assertEquals("45 seconds", LinkSystem.durationText(45))
        assertEquals("1 hour 30 minutes", LinkSystem.durationText(5400))
        assertEquals("2 hours 1 second", LinkSystem.durationText(7201))
        assertEquals("24 hours", LinkSystem.durationText(86_400))
    }
}
