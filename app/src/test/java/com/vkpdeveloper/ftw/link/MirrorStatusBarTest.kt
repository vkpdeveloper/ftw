package com.vkpdeveloper.ftw.link

import android.app.Application
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class MirrorStatusBarTest {
    @Test
    fun `the network is named as the phone's own bar names it`() {
        // NETWORK_TYPE_NR, LTE, HSPAP, UMTS, EDGE, GPRS.
        assertEquals("5G", StatusBarReadings.networkLabel(20))
        assertEquals("LTE", StatusBarReadings.networkLabel(13))
        assertEquals("4G", StatusBarReadings.networkLabel(13, lteAs4g = true))
        assertEquals("H+", StatusBarReadings.networkLabel(15))
        assertEquals("3G", StatusBarReadings.networkLabel(3))
        assertEquals("E", StatusBarReadings.networkLabel(2))
        assertEquals("G", StatusBarReadings.networkLabel(1))
    }

    @Test
    fun `5G on an LTE anchor shows as 5G, and carrier aggregation as a plus`() {
        // OVERRIDE_NETWORK_TYPE_NR_NSA and NR_ADVANCED over LTE.
        assertEquals("5G", StatusBarReadings.networkLabel(13, override = 3))
        assertEquals("5G", StatusBarReadings.networkLabel(13, override = 5))
        // OVERRIDE_NETWORK_TYPE_LTE_CA.
        assertEquals("LTE+", StatusBarReadings.networkLabel(13, override = 1))
        assertEquals("4G+", StatusBarReadings.networkLabel(13, override = 1, lteAs4g = true))
    }

    @Test
    fun `an unknown network, or Wi-Fi calling, has no name`() {
        assertNull(StatusBarReadings.networkLabel(0))
        // NETWORK_TYPE_IWLAN.
        assertNull(StatusBarReadings.networkLabel(18))
        assertNull(StatusBarReadings.networkLabel(99))
    }

    @Test
    fun `signal levels are kept to 0 to 4`() {
        assertEquals(0, StatusBarReadings.level(-1))
        assertEquals(3, StatusBarReadings.level(3))
        assertEquals(4, StatusBarReadings.level(7))
        assertEquals(4, StatusBarReadings.scaleLevel(4, 4))
        assertEquals(2, StatusBarReadings.scaleLevel(2, 4))
        // A phone that counts Wi-Fi in 5 steps.
        assertEquals(3, StatusBarReadings.scaleLevel(4, 5))
        assertEquals(4, StatusBarReadings.scaleLevel(9, 5))
        assertNull(StatusBarReadings.scaleLevel(2, 0))
    }

    @Test
    fun `Wi-Fi bars from the signal in dBm`() {
        assertEquals(4, StatusBarReadings.wifiLevel(-50))
        assertEquals(4, StatusBarReadings.wifiLevel(-55))
        assertEquals(2, StatusBarReadings.wifiLevel(-75))
        assertEquals(0, StatusBarReadings.wifiLevel(-100))
        assertEquals(0, StatusBarReadings.wifiLevel(-120))
        assertFalse(StatusBarReadings.validRssi(-127))
        assertFalse(StatusBarReadings.validRssi(Int.MIN_VALUE))
        assertTrue(StatusBarReadings.validRssi(-60))
    }

    @Test
    fun `a small icon keeps only its shape, in white`() {
        val pixels = intArrayOf(0x00000000, 0xFF123456.toInt(), 0x80FF0000.toInt())
        val mask = StatusBarReadings.alphaMask(pixels)
        assertArrayEquals(intArrayOf(0x00FFFFFF, 0xFFFFFFFF.toInt(), 0x80FFFFFF.toInt()), mask)
        assertNull(StatusBarReadings.alphaMask(intArrayOf(0, 0x00FFFFFF)))
    }

    @Test
    fun `the first message goes at once, then at most one a second`() {
        val pace = StatusBarPace(1_000)
        assertEquals(0, pace.wait(5_000))
        pace.sent(5_000)
        assertEquals(1_000, pace.wait(5_000))
        assertEquals(600, pace.wait(5_400))
        assertEquals(0, pace.wait(6_000))
        assertEquals(0, pace.wait(9_000))
        // A clock that steps back never waits longer than the gap.
        assertEquals(1_000, pace.wait(1_000))
    }

    @Test
    fun `the message leaves out what is not known`() {
        val json = StatusBarState(h24 = true, zone = "Asia/Kolkata", offsetMinutes = 330, wifi = false).toJson()
        assertEquals(setOf("h24", "zone", "offset", "wifi"), json.keys().asSequence().toSet())
        assertEquals(330, json.getInt("offset"))
        assertFalse(json.getBoolean("wifi"))
    }

    @Test
    fun `the message carries every field the computer reads, kept in range`() {
        val json = StatusBarState(
            h24 = false,
            zone = "Europe/London",
            offsetMinutes = 0,
            battery = 140,
            charging = true,
            ringer = "vibrate",
            dnd = false,
            wifi = true,
            wifiLevel = 9,
            cell = -2,
            cellType = "5G",
            data = true,
            noSim = false,
            airplane = false,
            bluetooth = true,
            btConnected = false,
            vpn = true,
            alarm = true,
            apps = listOf("com.example.chat", "com.example.mail"),
        ).toJson()
        assertEquals(100, json.getInt("battery"))
        assertEquals(4, json.getInt("wifiLevel"))
        assertEquals(0, json.getInt("cell"))
        assertEquals("5G", json.getString("cellType"))
        assertEquals("vibrate", json.getString("ringer"))
        assertEquals(2, json.getJSONArray("apps").length())
        assertEquals("com.example.mail", json.getJSONArray("apps").getString(1))
        assertEquals(
            setOf(
                "h24", "zone", "offset", "battery", "charging", "ringer", "dnd", "wifi", "wifiLevel", "cell", "cellType",
                "data", "noSim", "airplane", "bluetooth", "btConnected", "vpn", "alarm", "apps",
            ),
            json.keys().asSequence().toSet(),
        )
    }

    @Test
    fun `the same state makes the same text, so an unchanged bar is not sent again`() {
        val a = StatusBarState(wifi = true, wifiLevel = 3, apps = listOf("a")).toJson().toString()
        val b = StatusBarState(wifi = true, wifiLevel = 3, apps = listOf("a")).toJson().toString()
        val c = StatusBarState(wifi = true, wifiLevel = 2, apps = listOf("a")).toJson().toString()
        assertEquals(a, b)
        assertFalse(a == c)
    }

    @Test
    fun `a late stop from a dropped connection leaves the watch on the new one`() {
        val session = Any()
        val dropped = Any()
        val resumed = Any()
        // The held share came back on a new connection before the stop ran.
        assertFalse(StatusBarReadings.stopEnds(session, resumed, session, dropped))
        // The stop for the connection being watched ends it.
        assertTrue(StatusBarReadings.stopEnds(session, dropped, session, dropped))
    }

    @Test
    fun `the end of the share stops its watch on any connection, and only its own`() {
        val session = Any()
        val other = Any()
        val link = Any()
        assertTrue(StatusBarReadings.stopEnds(session, link, session, null))
        assertFalse(StatusBarReadings.stopEnds(session, link, other, null))
        assertFalse(StatusBarReadings.stopEnds(session, link, other, link))
    }

    @Test
    fun `the status bar goes with the phone screen switch`() {
        assertTrue(MirrorStatusBar.FEATURE in LinkPermissions.all.first { it.key == "screen" }.features)
        assertTrue(LinkPermissions.allows(RuntimeEnvironment.getApplication(), "none", MirrorStatusBar.EVENT))
    }
}
