package com.vkpdeveloper.ftw.link

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket

/**
 * The reliable, ordered byte pipe a [LinkConnection] runs over: a TCP
 * connection ([TcpPipe]) or a relay WebSocket ([RelayPipe]). Everything
 * above it (handshake, frames, messages) is the same on every route.
 */
internal interface LinkPipe {
    val path: LinkWire.Path
    val address: String
    /** A relay room belongs to one computer: the handshake must find exactly this key. Null on TCP. */
    val expectedPeer: ByteArray? get() = null
    val input: InputStream
    val output: OutputStream

    /** On the connection's reader thread, before the handshake. May throw. */
    fun prepare() = Unit

    /** Like [Socket.setSoTimeout]: how long one read may wait, 0 for ever. */
    fun setReadTimeout(ms: Int)

    fun close()
}

/** A computer that dialed the phone's port: USB cable, same Wi-Fi or Tailscale. */
internal class TcpPipe(private val socket: Socket) : LinkPipe {
    override val path: LinkWire.Path = LinkWire.pathOf(socket.inetAddress)
    override val address: String = socket.inetAddress.hostAddress.orEmpty()
    override val output: OutputStream = socket.getOutputStream()
    override val input: InputStream get() = socket.getInputStream()

    override fun prepare() {
        socket.tcpNoDelay = true
        limitUnsent(socket)
    }

    override fun setReadTimeout(ms: Int) {
        socket.soTimeout = ms
    }

    override fun close() = socket.close()

    private companion object {
        /**
         * Keeps at most [NOTSENT_LOWAT] bytes not yet sent in the kernel's send
         * buffer, so a file transfer cannot park megabytes there in front of a
         * pong, an ack or a video frame; the rest waits in [LinkOutbox], where
         * those go first. Data in flight is not counted, so a lone transfer still
         * fills the link. Harmless where the option is missing.
         */
        fun limitUnsent(socket: Socket) {
            runCatching {
                ParcelFileDescriptor.fromSocket(socket).use { fd ->
                    Os.setsockoptInt(fd.fileDescriptor, OsConstants.IPPROTO_TCP, TCP_NOTSENT_LOWAT, NOTSENT_LOWAT)
                }
            }
        }

        /** Linux's TCP_NOTSENT_LOWAT, which OsConstants does not name. */
        const val TCP_NOTSENT_LOWAT = 25
        const val NOTSENT_LOWAT = 128 * 1024
    }
}
