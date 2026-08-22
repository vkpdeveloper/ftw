package com.vkpdeveloper.ftw.chatgpt.auth

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder

class CodexLoopbackAuthTest {
    @Test
    fun `production ports match the registered Codex callbacks`() {
        assertEquals(listOf(1455, 1457), CodexLoopbackServer.REGISTERED_PORTS)
    }

    @Test
    fun `server binds only to loopback and uses the fallback port`() {
        val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        ServerSocket(0, 1, loopback).use { occupied ->
            val fallbackPort = unusedPort(loopback)
            CodexLoopbackServer.open(listOf(occupied.localPort, fallbackPort)).use { server ->
                assertEquals(fallbackPort, server.port)
                assertTrue(server.localAddress.isLoopbackAddress)
                assertEquals("127.0.0.1", server.localAddress.hostAddress)
            }
        }
    }

    @Test
    fun `valid callback returns its authorization code`() = runBlocking {
        val server = CodexLoopbackServer.open(listOf(0))
        val result = async(Dispatchers.IO) { server.awaitAuthorizationCode("expected-state", 5_000) }

        val response = request(
            server.port,
            "/auth/callback?code=${encode("code/value+one")}&state=expected-state",
        )

        assertTrue(response.startsWith("HTTP/1.1 200 OK"))
        assertEquals("code/value+one", result.await())
    }

    @Test
    fun `invalid state is rejected without consuming the callback`() = runBlocking {
        val server = CodexLoopbackServer.open(listOf(0))
        val result = async(Dispatchers.IO) { server.awaitAuthorizationCode("expected-state", 5_000) }

        val rejected = request(server.port, "/auth/callback?code=wrong&state=other-state")
        val accepted = request(server.port, "/auth/callback?code=right&state=expected-state")

        assertTrue(rejected.startsWith("HTTP/1.1 400 Bad Request"))
        assertTrue(accepted.startsWith("HTTP/1.1 200 OK"))
        assertEquals("right", result.await())
    }

    @Test
    fun `oauth error stops the callback with a useful message`() = runBlocking {
        supervisorScope {
            val server = CodexLoopbackServer.open(listOf(0))
            val result = async(Dispatchers.IO) { server.awaitAuthorizationCode("expected-state", 5_000) }

            val response = request(
                server.port,
                "/auth/callback?error=access_denied&error_description=${encode("The user cancelled")}",
            )
            val error = runCatching { result.await() }.exceptionOrNull()

            assertTrue(response.startsWith("HTTP/1.1 200 OK"))
            assertTrue(error is CodexAuthException)
            assertEquals("The user cancelled", error?.message)
        }
    }

    @Test
    fun `authorization url follows the registered Codex callback contract`() {
        val url = CodexBrowserOAuth.authorizationUrl(
            redirectUri = "http://localhost:1455/auth/callback",
            codeChallenge = "challenge",
            state = "state",
        ).toHttpUrl()

        assertEquals("https", url.scheme)
        assertEquals("auth.openai.com", url.host)
        assertEquals("/oauth/authorize", url.encodedPath)
        assertEquals(CLIENT_ID, url.queryParameter("client_id"))
        assertEquals("http://localhost:1455/auth/callback", url.queryParameter("redirect_uri"))
        assertEquals("S256", url.queryParameter("code_challenge_method"))
        assertEquals("state", url.queryParameter("state"))
        assertEquals("ftw", url.queryParameter("originator"))
    }

    @Test
    fun `pkce values are unpadded base64url`() {
        val pkce = CodexBrowserOAuth.generatePkce()

        assertTrue(pkce.verifier.length in 43..128)
        assertEquals(43, pkce.challenge.length)
        assertFalse(pkce.verifier.contains('='))
        assertFalse(pkce.challenge.contains('='))
        assertTrue(pkce.verifier.all { it.isLetterOrDigit() || it == '-' || it == '_' })
        assertTrue(pkce.challenge.all { it.isLetterOrDigit() || it == '-' || it == '_' })
    }

    private suspend fun request(port: Int, target: String): String = withContext(Dispatchers.IO) {
        Socket(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port).use { socket ->
            socket.getOutputStream().write(
                "GET $target HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n"
                    .toByteArray(Charsets.US_ASCII),
            )
            socket.getOutputStream().flush()
            socket.getInputStream().readBytes().toString(Charsets.UTF_8)
        }
    }

    private fun unusedPort(loopback: InetAddress): Int =
        ServerSocket(0, 1, loopback).use { it.localPort }

    private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())
}
