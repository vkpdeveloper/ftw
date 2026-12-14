package com.vkpdeveloper.ftw.link

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.DataInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * Two [RelayPipe]s through a real relay, three windows each way at once, so
 * it only finishes if acks go through. Skipped unless
 * RELAY_TOKEN is set (a token from signing in, or minted with the relay's
 * secret); RELAY_URL picks the relay.
 */
class RelayLiveTest {
    private class Side(client: OkHttpClient, url: String, token: String, room: String, role: String) : WebSocketListener(), RelayPipe.Socket {
        val peer = CountDownLatch(1)
        val pipe = RelayPipe(this, ByteArray(32))
        private val socket: WebSocket = client.newWebSocket(
            Request.Builder().url("$url/v1/connect?room=$room&role=$role").header("Authorization", "Bearer $token").build(),
            this,
        )

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (JSONObject(text).optString("t") == "peer") peer.countDown() else pipe.onText(text)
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

    @Test
    fun `three windows each way through the live relay`() {
        val token = System.getenv("RELAY_TOKEN")
        assumeTrue("RELAY_TOKEN not set", !token.isNullOrBlank())
        val url = System.getenv("RELAY_URL") ?: "https://calmos-relay.pages.dev"
        val client = OkHttpClient.Builder().pingInterval(30, TimeUnit.SECONDS).build()
        val room = LinkWire.hex(Random.nextBytes(16))
        val phone = Side(client, url, token!!, room, "phone")
        val computer = Side(client, url, token, room, "computer")
        assertTrue("both reach peer", phone.peer.await(20, TimeUnit.SECONDS) && computer.peer.await(20, TimeUnit.SECONDS))

        val size = (3 * RelayPipe.WINDOW).toInt()
        val toPhone = Random(5).nextBytes(size)
        val toComputer = Random(6).nextBytes(size)
        val atPhone = ByteArray(size)
        val atComputer = ByteArray(size)
        val started = System.nanoTime()
        // Daemons, so a transfer stuck on a missing ack fails the test below instead of hanging it.
        val transfer = listOf(
            thread(isDaemon = true) { computer.pipe.output.write(toPhone) },
            thread(isDaemon = true) { phone.pipe.output.write(toComputer) },
            thread(isDaemon = true) { DataInputStream(computer.pipe.input).readFully(atComputer) },
            thread(isDaemon = true) { DataInputStream(phone.pipe.input).readFully(atPhone) },
        )
        val deadline = System.nanoTime() + 120_000_000_000L
        transfer.forEach { it.join(maxOf(1L, (deadline - System.nanoTime()) / 1_000_000)) }
        assertTrue("every write and read finished, so acks went through", transfer.none { it.isAlive })
        val seconds = (System.nanoTime() - started) / 1e9
        val mib = size / (1 shl 20)
        println("relay live: %d MiB each way in %.1f s (%.2f MiB/s each way)".format(mib, seconds, mib / seconds))
        assertArrayEquals(toPhone, atPhone)
        assertArrayEquals(toComputer, atComputer)
        phone.close()
        computer.close()
    }
}
