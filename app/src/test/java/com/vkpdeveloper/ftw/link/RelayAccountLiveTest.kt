package com.vkpdeveloper.ftw.link

import android.app.Application
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * The phone's own code for the account connection, calls and pairing over
 * the relay (docs/companion-protocol-relay.md, "Your devices", "Pairing over
 * the relay") against a real relay, with a computer played here: its
 * account connection, its room and its side of the handshake. Skipped
 * unless RELAY_TOKEN is set; RELAY_URL picks the relay.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class RelayAccountLiveTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val token: String = System.getenv("RELAY_TOKEN").orEmpty()
    private val url = System.getenv("RELAY_URL") ?: "https://calmos-relay.pages.dev"
    private val client = OkHttpClient.Builder().pingInterval(30, TimeUnit.SECONDS).build()
    private val timer = Executors.newSingleThreadScheduledExecutor()
    private val calls = RelayCalls(open = { request, listener -> client.newWebSocket(request, listener) }, timer = timer, baseUrl = url)
    private val closing = mutableListOf<WebSocket>()
    private lateinit var phoneKey: ByteArray

    @Before
    fun setUp() {
        assumeTrue("RELAY_TOKEN not set", token.isNotBlank())
        // Robolectric has no Android Keystore to wrap the phone's key with, so the phone gets one directly.
        LinkKeys::class.java.getDeclaredField("cached").apply { isAccessible = true }.set(LinkKeys, NoiseKeyPair.generate())
        Link.sync(context)
        LinkPeers.clear(context)
        Link.endRelayPairing()
        phoneKey = LinkKeys.staticKey(context).public
    }

    @After
    fun tearDown() {
        Link.endRelayPairing()
        calls.closeAll()
        closing.forEach { it.close(1000, null) }
        timer.shutdownNow()
    }

    private fun open(url: okhttp3.HttpUrl, listener: WebSocketListener): WebSocket =
        client.newWebSocket(Request.Builder().url(url).header("Authorization", "Bearer $token").build(), listener).also { closing += it }

    /** The phone's account connection, read as the phone reads it, answering calls as the phone does. */
    private inner class PhoneAccount : WebSocketListener() {
        val devices = LinkedBlockingQueue<List<RelayDevice>>()
        val socket = open(LinkRelay.accountUrl(url, LinkWire.hex(phoneKey), "Live phone \u0007"), this)

        override fun onMessage(webSocket: WebSocket, text: String) {
            when (val signal = RelaySignal.parse(text)) {
                is RelaySignal.Devices -> devices += signal.devices
                is RelaySignal.Call -> calls.answer(context, signal, phoneKey, token, "Live computer")
                null -> Unit
            }
        }

        fun until(test: (List<RelayDevice>) -> Boolean): List<RelayDevice> {
            while (true) {
                val list = devices.poll(20, TimeUnit.SECONDS) ?: throw AssertionError("no device list")
                if (test(list)) return list
            }
        }
    }

    /** A computer: its keys, its account connection and the texts on it. */
    private inner class Computer(val name: String) : WebSocketListener() {
        val keys = NoiseKeyPair.generate()
        val key = LinkWire.hex(keys.public)
        val texts = LinkedBlockingQueue<JSONObject>()
        val socket = open(
            "$url/v1/account".toHttpUrl().newBuilder()
                .addQueryParameter("key", key).addQueryParameter("role", "computer")
                .addQueryParameter("platform", "linux").addQueryParameter("name", name).build(),
            this,
        )

        override fun onMessage(webSocket: WebSocket, text: String) {
            texts += JSONObject(text)
        }

        fun next(type: String): JSONObject {
            while (true) {
                val message = texts.poll(20, TimeUnit.SECONDS) ?: throw AssertionError("no $type")
                if (message.optString("t") == type) return message
            }
        }

        /** The name the device [key] goes by in this computer's list, once it is there. */
        fun nameOf(key: String): String {
            while (true) {
                val list = next("devices").getJSONArray("devices")
                val device = (0 until list.length()).map { list.getJSONObject(it) }.firstOrNull { it.getString("key") == key }
                if (device != null) return device.getString("name")
            }
        }

        /** Opens the room with the phone, calls the phone there, and returns the room once both are in. */
        fun dial(pair: Boolean): Room {
            val room = Room(this)
            val region = room.region.poll(20, TimeUnit.SECONDS) ?: throw AssertionError("no wait")
            val call = JSONObject().put("t", "call").put("to", LinkWire.hex(phoneKey)).put("region", region)
            if (pair) call.put("pair", true)
            assertTrue(socket.send(call.toString()))
            assertTrue("the phone joined", room.peer.await(20, TimeUnit.SECONDS))
            return room
        }
    }

    /** The computer's connection in the pair's room, as a byte stream once both are in. */
    private inner class Room(computer: Computer) : WebSocketListener(), RelayPipe.Socket {
        val region = LinkedBlockingQueue<String>()
        val peer = CountDownLatch(1)
        val pipe = RelayPipe(this, phoneKey)
        private val socket = open(
            "$url/v1/connect".toHttpUrl().newBuilder()
                .addQueryParameter("room", LinkWire.relayRoom(phoneKey, computer.keys.public))
                .addQueryParameter("role", "computer").build(),
            this,
        )

        override fun onMessage(webSocket: WebSocket, text: String) {
            val message = JSONObject(text)
            when (message.optString("t")) {
                "wait" -> region += message.getString("region")
                "peer" -> peer.countDown()
                else -> pipe.onText(text)
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = pipe.onBinary(bytes.toByteArray())
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = pipe.onClosed()
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: okhttp3.Response?) = pipe.onClosed()
        override fun send(bytes: ByteArray, offset: Int, length: Int) = socket.send(bytes.toByteString(offset, length))
        override fun send(text: String) = socket.send(text)
        override fun close() {
            socket.close(1000, null)
        }
    }

    /** The computer's side of the handshake and session, as the desktop runs it. */
    private class Session(computer: Computer, room: Room) {
        private val noise = NoiseXX(initiator = true, LinkWire.PROLOGUE.toByteArray(Charsets.US_ASCII), computer.keys)
        private val output = room.pipe.output
        private val input = DataInputStream(room.pipe.input)
        private lateinit var send: NoiseCipher
        private lateinit var receive: NoiseCipher
        val code: String get() = LinkWire.pairingCode(noise.handshakeHash)

        /** Messages 1 and 2: what the phone says about itself and pairing. */
        fun hello(): JSONObject = within {
            LinkWire.writeFrame(output, noise.writeMessage(ByteArray(0)))
            JSONObject(String(noise.readMessage(LinkWire.readFrame(input)), Charsets.UTF_8))
        }

        /** Message 3. */
        fun finish(name: String, mode: String) {
            val third = JSONObject().put("name", name).put("platform", "linux").put("mode", mode)
            LinkWire.writeFrame(output, noise.writeMessage(third.toString().toByteArray()))
            noise.split().let { (s, r) -> send = s; receive = r }
        }

        fun send(message: JSONObject) = LinkWire.writeFrame(output, send.encrypt(ByteArray(0), LinkWire.json(message.toString())))

        /** The next message of [type] from the phone. */
        fun next(type: String): JSONObject {
            while (true) {
                val message = within { readJson() } ?: continue
                if (message.optString("t") == type) return message
            }
        }

        private val pending = ByteArrayOutputStream()

        /** One transport message: a JSON message once its last part is in, else null. */
        private fun readJson(): JSONObject? {
            val plain = receive.decrypt(ByteArray(0), LinkWire.readFrame(input))
            if (plain.isEmpty()) return null
            val kind = plain[0]
            if (kind != LinkWire.KIND_JSON_PART && kind != LinkWire.KIND_JSON && kind != LinkWire.KIND_JSON_Z) return null
            pending.write(plain, 1, plain.size - 1)
            if (kind == LinkWire.KIND_JSON_PART) return null
            val body = pending.toByteArray().also { pending.reset() }
            val json = if (kind == LinkWire.KIND_JSON_Z) LinkWire.inflate(body, 1 shl 24) ?: return null else body
            return JSONObject(String(json, Charsets.UTF_8))
        }

        private fun <T> within(work: () -> T): T {
            val pool = Executors.newSingleThreadExecutor { Thread(it).apply { isDaemon = true } }
            try {
                return pool.submit(Callable(work)).get(20, TimeUnit.SECONDS)
            } finally {
                pool.shutdownNow()
            }
        }
    }

    private fun offer(): LinkPairingOffer {
        val deadline = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < deadline) {
            Link.state.value.offer?.let { return it }
            Thread.sleep(50)
        }
        throw AssertionError("no pairing offer")
    }

    @Test
    fun `the phone sees the account's computers, and a paired one's call becomes a session`() {
        val phone = PhoneAccount()
        val computer = Computer("Live desk")
        LinkPeers.add(context, computer.keys.public, computer.name, "linux")
        val listed = phone.until { list -> list.any { it.key == computer.key } }
        val desk = listed.first { it.key == computer.key }
        assertEquals("Live desk", desk.name)
        assertTrue(desk.isComputer)
        assertEquals("Live phone", computer.nameOf(LinkWire.hex(phoneKey)))

        val session = Session(computer, computer.dial(pair = false))
        val hello = session.hello()
        assertEquals("android", hello.getString("platform"))
        assertFalse("no window, so no pairing", hello.getBoolean("pairing"))
        session.finish(computer.name, "connect")
        assertNotNull(session.next("hello"))
    }

    @Test
    fun `a computer on the account pairs over the relay, the phone confirming`() {
        PhoneAccount().until { true }
        val computer = Computer("Live laptop")
        val session = Session(computer, computer.dial(pair = true))
        val hello = session.hello()
        assertTrue(hello.getBoolean("pairing"))
        assertFalse(hello.has("confirm"))
        session.finish(computer.name, "pair")

        val offer = offer()
        assertTrue(offer.relay)
        assertFalse(offer.confirmOnComputer)
        assertEquals("both show the same code", session.code, offer.code)
        Link.acceptPairing(offer)
        assertNotNull(session.next("pair.ok"))
        assertNotNull(LinkPeers.find(context, computer.keys.public))
    }

    @Test
    fun `the phone asks a computer to pair, the computer confirming`() {
        val phone = PhoneAccount()
        val computer = Computer("Live studio")
        phone.until { list -> list.any { it.key == computer.key } }
        Link.askRelayPairing(computer.key, computer.name)
        assertTrue(phone.socket.send(JSONObject().put("t", "pair").put("to", computer.key).toString()))
        assertEquals(LinkWire.hex(phoneKey), computer.next("pair").getString("from"))

        val session = Session(computer, computer.dial(pair = true))
        val hello = session.hello()
        assertTrue(hello.getBoolean("pairing"))
        assertEquals("computer", hello.getString("confirm"))
        session.finish(computer.name, "pair")
        val offer = offer()
        assertTrue(offer.confirmOnComputer)
        assertEquals(session.code, offer.code)

        // The person clicks Pair on the computer, which says so first.
        session.send(JSONObject().put("t", "pair.ok"))
        assertNotNull(session.next("pair.ok"))
        assertNotNull(LinkPeers.find(context, computer.keys.public))
    }
}
