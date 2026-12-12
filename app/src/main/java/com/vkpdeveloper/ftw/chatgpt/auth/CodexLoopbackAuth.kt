package com.vkpdeveloper.ftw.chatgpt.auth

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.ByteString.Companion.toByteString
import java.io.Closeable
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.coroutines.coroutineContext

class BrowserAuthSession internal constructor(
    val authorizationUrl: String,
    internal val redirectUri: String,
    internal val codeVerifier: String,
    internal val state: String,
    private val server: CodexLoopbackServer,
) : Closeable {
    internal suspend fun awaitAuthorizationCode(timeoutMs: Long): String =
        server.awaitAuthorizationCode(state, timeoutMs)

    override fun close() = server.close()
}

internal class CodexLoopbackServer private constructor(
    private val socket: ServerSocket,
) : Closeable {
    val port: Int get() = socket.localPort
    internal val localAddress: InetAddress get() = socket.inetAddress

    suspend fun awaitAuthorizationCode(expectedState: String, timeoutMs: Long): String =
        withContext(Dispatchers.IO) {
            val deadlineNanos = System.nanoTime() + timeoutMs * 1_000_000L
            try {
                while (true) {
                    coroutineContext.ensureActive()
                    val remainingMs = (deadlineNanos - System.nanoTime()) / 1_000_000L
                    if (remainingMs <= 0) throw CodexAuthException("ChatGPT sign in timed out")
                    socket.soTimeout = remainingMs.coerceAtMost(ACCEPT_POLL_MS).coerceAtLeast(1).toInt()
                    val client = try {
                        socket.accept()
                    } catch (_: SocketTimeoutException) {
                        continue
                    } catch (error: SocketException) {
                        coroutineContext.ensureActive()
                        throw CodexAuthException("Local sign-in server stopped: ${error.message}")
                    }
                    handle(client, expectedState)?.let { return@withContext it }
                }
                error("unreachable")
            } finally {
                close()
            }
        }

    private fun handle(client: Socket, expectedState: String): String? = client.use { connection ->
        connection.soTimeout = REQUEST_TIMEOUT_MS
        val input = connection.getInputStream()
        val requestLine = readLine(input, MAX_REQUEST_LINE_BYTES)
        if (requestLine == null || !consumeHeaders(input)) {
            respond(connection, 400, "Bad Request", ERROR_PAGE)
            return null
        }
        val parts = requestLine.split(' ', limit = 3)
        if (parts.size != 3 || parts[0] != "GET") {
            respond(connection, 405, "Method Not Allowed", ERROR_PAGE)
            return null
        }
        val uri = runCatching { URI(parts[1]) }.getOrNull()
        if (uri?.path != CALLBACK_PATH) {
            respond(connection, 404, "Not Found", ERROR_PAGE)
            return null
        }
        val parameters = queryParameters(uri.rawQuery)
        parameters["error"]?.let { error ->
            respond(connection, 200, "OK", CANCELLED_PAGE)
            val description = parameters["error_description"]?.take(180)?.takeIf(String::isNotBlank)
            throw CodexAuthException(description ?: error.take(180))
        }
        if (parameters["state"] != expectedState) {
            respond(connection, 400, "Bad Request", STATE_ERROR_PAGE)
            return null
        }
        val code = parameters["code"]?.takeIf(String::isNotBlank)
        if (code == null) {
            respond(connection, 400, "Bad Request", ERROR_PAGE)
            return null
        }
        respond(connection, 200, "OK", SUCCESS_PAGE)
        code
    }

    override fun close() {
        runCatching { socket.close() }
    }

    companion object {
        val REGISTERED_PORTS = listOf(1455, 1457)
        private val LOOPBACK = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

        fun open(ports: List<Int> = REGISTERED_PORTS): CodexLoopbackServer {
            var lastError: Throwable? = null
            for (port in ports) {
                val socket = ServerSocket()
                try {
                    socket.reuseAddress = true
                    socket.bind(InetSocketAddress(LOOPBACK, port), 1)
                    return CodexLoopbackServer(socket)
                } catch (error: Exception) {
                    lastError = error
                    runCatching { socket.close() }
                }
            }
            throw CodexAuthException(
                "Could not start local sign-in server on ports ${ports.joinToString(" or ")}: ${lastError?.message}",
            )
        }

        private fun readLine(input: InputStream, maxBytes: Int): String? {
            val bytes = ArrayList<Byte>(128)
            while (bytes.size < maxBytes) {
                val next = input.read()
                if (next == -1) return null
                if (next == '\n'.code) break
                if (next != '\r'.code) bytes += next.toByte()
            }
            if (bytes.size == maxBytes) return null
            return bytes.toByteArray().toString(Charsets.US_ASCII)
        }

        private fun consumeHeaders(input: InputStream): Boolean {
            var totalBytes = 0
            repeat(MAX_HEADER_LINES) {
                val line = readLine(input, MAX_HEADER_LINE_BYTES) ?: return false
                if (line.isEmpty()) return true
                totalBytes += line.length
                if (totalBytes > MAX_HEADER_BYTES) return false
            }
            return false
        }

        private fun queryParameters(rawQuery: String?): Map<String, String> = rawQuery
            ?.split('&')
            ?.mapNotNull { pair ->
                val separator = pair.indexOf('=')
                val key = if (separator >= 0) pair.substring(0, separator) else pair
                val value = if (separator >= 0) pair.substring(separator + 1) else ""
                decode(key)?.let { decodedKey -> decodedKey to (decode(value) ?: "") }
            }
            ?.toMap()
            .orEmpty()

        private fun decode(value: String): String? =
            runCatching { URLDecoder.decode(value, Charsets.UTF_8.name()) }.getOrNull()

        private fun respond(socket: Socket, status: Int, reason: String, body: String) {
            val bodyBytes = body.toByteArray(Charsets.UTF_8)
            val headers = buildString {
                append("HTTP/1.1 $status $reason\r\n")
                append("Content-Type: text/html; charset=utf-8\r\n")
                append("Content-Length: ${bodyBytes.size}\r\n")
                append("Cache-Control: no-store\r\n")
                append("Connection: close\r\n\r\n")
            }.toByteArray(Charsets.US_ASCII)
            socket.getOutputStream().run {
                write(headers)
                write(bodyBytes)
                flush()
            }
        }

        private const val CALLBACK_PATH = "/auth/callback"
        private const val ACCEPT_POLL_MS = 1_000L
        private const val REQUEST_TIMEOUT_MS = 5_000
        private const val MAX_REQUEST_LINE_BYTES = 8_192
        private const val MAX_HEADER_LINE_BYTES = 8_192
        private const val MAX_HEADER_BYTES = 32_768
        private const val MAX_HEADER_LINES = 100
        private const val PAGE_STYLE = "body{font:18px system-ui;background:#111;color:#eee;margin:0;padding:48px}main{max-width:560px;margin:auto}p{color:#aaa}"
        private const val SUCCESS_PAGE = "<!doctype html><meta charset=utf-8><style>$PAGE_STYLE</style><main><h1>Sign-in received</h1><p>You can return to CalmOS.</p></main>"
        private const val CANCELLED_PAGE = "<!doctype html><meta charset=utf-8><style>$PAGE_STYLE</style><main><h1>Sign-in cancelled</h1><p>You can return to CalmOS and try again.</p></main>"
        private const val STATE_ERROR_PAGE = "<!doctype html><meta charset=utf-8><style>$PAGE_STYLE</style><main><h1>Sign-in could not be verified</h1><p>Return to CalmOS and try again.</p></main>"
        private const val ERROR_PAGE = "<!doctype html><meta charset=utf-8><style>$PAGE_STYLE</style><main><h1>Sign-in could not finish</h1><p>Return to CalmOS and try again.</p></main>"
    }
}

internal object CodexBrowserOAuth {
    data class Pkce(val verifier: String, val challenge: String)

    fun createSession(): BrowserAuthSession {
        val server = CodexLoopbackServer.open()
        return try {
            val redirectUri = "http://localhost:${server.port}/auth/callback"
            val pkce = generatePkce()
            val state = randomBase64Url(32)
            BrowserAuthSession(
                authorizationUrl = authorizationUrl(redirectUri, pkce.challenge, state),
                redirectUri = redirectUri,
                codeVerifier = pkce.verifier,
                state = state,
                server = server,
            )
        } catch (error: Throwable) {
            server.close()
            throw error
        }
    }

    fun authorizationUrl(redirectUri: String, codeChallenge: String, state: String): String =
        "$ISSUER/oauth/authorize".toHttpUrl().newBuilder()
            .addQueryParameter("response_type", "code")
            .addQueryParameter("client_id", CLIENT_ID)
            .addQueryParameter("redirect_uri", redirectUri)
            .addQueryParameter("scope", "openid profile email offline_access")
            .addQueryParameter("code_challenge", codeChallenge)
            .addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("id_token_add_organizations", "true")
            .addQueryParameter("codex_cli_simplified_flow", "true")
            .addQueryParameter("state", state)
            .addQueryParameter("originator", "ftw")
            .build()
            .toString()

    fun generatePkce(): Pkce {
        val verifier = randomBase64Url(64)
        val challenge = MessageDigest.getInstance("SHA-256")
            .digest(verifier.toByteArray(Charsets.US_ASCII))
            .toByteString()
            .base64Url()
            .trimEnd('=')
        return Pkce(verifier, challenge)
    }

    private fun randomBase64Url(byteCount: Int): String = ByteArray(byteCount)
        .also(SecureRandom()::nextBytes)
        .toByteString()
        .base64Url()
        .trimEnd('=')
}
