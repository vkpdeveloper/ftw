package com.vkpdeveloper.ftw.link

import android.app.Application
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

/** The account connection's messages and the phone answering calls (docs/companion-protocol-relay.md). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LinkRelayTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val phoneKey = ByteArray(32) { it.toByte() }
    private val computerKey = ByteArray(32) { (32 + it).toByte() }
    private val computer = LinkWire.hex(computerKey)
    private val other = "ab".repeat(32)
    private val timer = Executors.newSingleThreadScheduledExecutor()
    private val opened = mutableListOf<Request>()
    private val calls = RelayCalls(open = { request, _ -> opened += request; FakeWebSocket(request) }, timer = timer, baseUrl = "https://relay.test")

    private class FakeWebSocket(private val request: Request) : WebSocket {
        override fun request() = request
        override fun queueSize() = 0L
        override fun send(text: String) = true
        override fun send(bytes: ByteString) = true
        override fun close(code: Int, reason: String?) = true
        override fun cancel() = Unit
    }

    @Before
    fun setUp() {
        LinkPeers.clear(context)
        Link.endRelayPairing()
    }

    @After
    fun tearDown() {
        Link.endRelayPairing()
        timer.shutdownNow()
    }

    private fun call(from: String = computer, pair: Boolean = false) = RelaySignal.Call(from, "apac-se", pair)

    private fun answer(call: RelaySignal.Call) = calls.answer(context, call, phoneKey, "token", "Mac mini")

    @Test
    fun `devices list every device on the account and drops entries that are not valid`() {
        val text = JSONObject().put("t", "devices").put(
            "devices",
            JSONArray()
                .put(JSONObject().put("key", computer).put("name", "Mac mini").put("platform", "macos").put("role", "computer").put("since", 5L))
                .put(JSONObject().put("key", "00".repeat(32)).put("name", "Pixel").put("platform", "android").put("role", "phone").put("since", 6L))
                .put(JSONObject().put("key", "not hex").put("role", "computer"))
                .put(JSONObject().put("key", other).put("role", "tablet")),
        ).toString()
        val devices = (RelaySignal.parse(text) as RelaySignal.Devices).devices
        assertEquals(
            listOf(
                RelayDevice(computer, "Mac mini", "macos", "computer", 5L),
                RelayDevice("00".repeat(32), "Pixel", "android", "phone", 6L),
            ),
            devices,
        )

        LinkRelay.onSignal(context, RelaySignal.Devices(devices))
        assertEquals(devices, LinkRelay.devices.value)
        LinkRelay.onSignal(context, RelaySignal.Devices(emptyList()))
    }

    @Test
    fun `a call names its computer and region, and anything else is dropped`() {
        assertEquals(call(pair = true), RelaySignal.parse("""{"t":"call","from":"$computer","region":"apac-se","pair":true}"""))
        assertEquals(call(), RelaySignal.parse("""{"t":"call","from":"$computer","region":"apac-se"}"""))
        // The region goes into a URL, so only the relay's own names pass.
        assertNull(RelaySignal.parse("""{"t":"call","from":"$computer","region":"apac-se&role=computer"}"""))
        assertNull(RelaySignal.parse("""{"t":"call","from":"ABC","region":"apac-se"}"""))
        assertNull(RelaySignal.parse("""{"t":"pair","from":"$computer"}"""))
        assertNull(RelaySignal.parse("not json"))
    }

    @Test
    fun `the account URL says who this phone is, with the name encoded`() {
        val url = LinkRelay.accountUrl("https://relay.test", computer, "Vai's Pixel & co\n")
        assertEquals("/v1/account", url.encodedPath)
        assertEquals(computer, url.queryParameter("key"))
        assertEquals("phone", url.queryParameter("role"))
        assertEquals("android", url.queryParameter("platform"))
        assertEquals("Vai's Pixel & co", url.queryParameter("name"))
    }

    @Test
    fun `a paired computer's call joins their room in its region`() {
        LinkPeers.add(context, computerKey, "Mac mini", "macos")
        assertTrue(answer(call()))
        val request = opened.single()
        val url = request.url
        assertEquals("/v1/connect", url.encodedPath)
        assertEquals(LinkWire.relayRoom(phoneKey, computerKey), url.queryParameter("room"))
        assertEquals("phone", url.queryParameter("role"))
        assertEquals("apac-se", url.queryParameter("region"))
        assertEquals("Bearer token", request.header("Authorization"))
    }

    @Test
    fun `a call while still joining for that computer is the same call`() {
        LinkPeers.add(context, computerKey, "Mac mini", "macos")
        assertTrue(answer(call()))
        assertFalse(answer(call()))
        assertEquals(1, opened.size)
    }

    @Test
    fun `an unpaired computer is answered only to pair, and then its window opens`() {
        assertFalse(answer(call()))
        assertTrue(opened.isEmpty())

        assertTrue(answer(call(pair = true)))
        assertEquals(1, opened.size)
        val window = Link.state.value.relayPairing!!
        assertEquals(computer, window.computerKey)
        assertFalse("the phone confirms a computer's own ask", window.computerConfirms)
    }

    @Test
    fun `another computer's pairing call waits for the open window`() {
        assertTrue(answer(call(pair = true)))
        assertFalse(answer(call(from = other, pair = true)))
        assertEquals(1, opened.size)
    }

    @Test
    fun `only computers this phone is not paired with are offered`() {
        LinkPeers.add(context, computerKey, "Mac mini", "macos")
        val paired = RelayDevice(computer, "Mac mini", "macos", "computer", 1)
        val unpaired = RelayDevice(other, "Desk", "linux", "computer", 2)
        val phone = RelayDevice("00".repeat(32), "Pixel", "android", "phone", 3)
        assertEquals(
            listOf(unpaired),
            com.vkpdeveloper.ftw.ui.compose.screens.settings.unpairedComputers(listOf(paired, unpaired, phone, unpaired), LinkPeers.peers.value),
        )
    }
}
