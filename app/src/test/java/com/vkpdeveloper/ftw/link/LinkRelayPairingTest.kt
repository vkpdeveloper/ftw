package com.vkpdeveloper.ftw.link

import android.app.Application
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What handshake message 2 says about pairing over the relay, and whether
 * `mode:"pair"` is taken (docs/companion-protocol-relay.md, "Pairing over the relay").
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LinkRelayPairingTest {
    private val mac = ByteArray(32) { (32 + it).toByte() }
    private val desk = ByteArray(32) { (64 + it).toByte() }
    private val macHex = LinkWire.hex(mac)
    private val relay = LinkWire.Path.RELAY

    @Before
    fun setUp() = Link.endRelayPairing()

    @After
    fun tearDown() = Link.endRelayPairing()

    @Test
    fun `with no window, nothing pairs over the relay`() {
        assertEquals(PairingGate(open = false, leftMs = 0), Link.pairingGate(relay, mac))
    }

    @Test
    fun `a computer's call opens pairing for that computer alone, the phone confirming`() {
        assertTrue(Link.relayPairingCalled(macHex, "Mac mini"))
        val gate = Link.pairingGate(relay, mac)
        assertTrue(gate.open)
        assertFalse(gate.computerConfirms)
        assertTrue(gate.leftMs in 1..2 * 60_000L)

        // The relay room proves the key: another computer gets no pairing, and no way in.
        assertFalse(Link.pairingGate(relay, desk).open)
        assertFalse(Link.relayPairingCalled(LinkWire.hex(desk), "Desk"))
        // The cable, the Wi-Fi and Tailscale still need Pair a computer open.
        assertFalse(Link.pairingGate(LinkWire.Path.WIFI, mac).open)
    }

    @Test
    fun `asked from the phone, the computer confirms, and its call keeps that`() {
        Link.askRelayPairing(macHex, "Mac mini")
        assertTrue(Link.pairingGate(relay, mac).computerConfirms)
        assertTrue(Link.relayPairingCalled(macHex, "Mac mini"))
        assertTrue(Link.pairingGate(relay, mac).computerConfirms)
    }

    @Test
    fun `asking another computer ends the window that was open`() {
        assertTrue(Link.relayPairingCalled(LinkWire.hex(desk), "Desk"))
        Link.askRelayPairing(macHex, "Mac mini")
        assertFalse(Link.pairingGate(relay, desk).open)
        assertTrue(Link.pairingGate(relay, mac).open)
    }

    @Test
    fun `a timer for a window that was replaced leaves the new one open`() {
        assertTrue(Link.relayPairingCalled(macHex, "Mac mini"))
        val first = Link.state.value.relayPairing!!
        Link.askRelayPairing(macHex, "Mac mini")
        val expire = Link::class.java.getDeclaredMethod("expireRelayPairing", LinkRelayPairing::class.java).apply { isAccessible = true }
        expire.invoke(Link, first)
        assertTrue(Link.pairingGate(relay, mac).open)
        expire.invoke(Link, Link.state.value.relayPairing)
        assertFalse(Link.pairingGate(relay, mac).open)
    }

    @Test
    fun `the window runs out after two minutes, and ends on Cancel or Deny`() {
        Link.askRelayPairing(macHex, "Mac mini")
        val until = Link.state.value.relayPairing!!.until
        assertTrue(Link.pairingGate(relay, mac, now = until - 1).open)
        assertFalse(Link.pairingGate(relay, mac, now = until).open)
        assertNull(Link.relayPairingFor(mac, now = until + 1))

        Link.endRelayPairing()
        assertNull(Link.state.value.relayPairing)
        assertFalse(Link.pairingGate(relay, mac).open)
    }
}
