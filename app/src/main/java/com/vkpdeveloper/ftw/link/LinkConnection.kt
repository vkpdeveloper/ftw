package com.vkpdeveloper.ftw.link

import android.content.Context
import android.util.Log
import com.vkpdeveloper.ftw.analytics.Analytics
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** A reply that failed: `{"t":"err","code":...,"msg":...}`. */
class LinkError(val code: String, message: String) : Exception(message) {
    companion object {
        fun denied(msg: String) = LinkError("denied", msg)
        fun unsupported(msg: String = "Not on this phone") = LinkError("unsupported", msg)
        fun notFound(msg: String = "Not found") = LinkError("not_found", msg)
        fun failed(msg: String) = LinkError("failed", msg)
        fun busy(msg: String) = LinkError("busy", msg)
    }
}

/**
 * Where a stream the computer sends goes. Its calls run one at a time, in
 * order, on a writer thread of the stream's own ([LinkStreamWriter]), never on
 * the connection's reader.
 */
interface LinkStreamSink {
    fun write(bytes: ByteArray, offset: Int, length: Int)
    fun end(sha256: String?)
    fun cancel()
}

/**
 * One computer's connection, phone side, over TCP or the relay ([LinkPipe]):
 * the Noise handshake as responder, the pair-or-connect gate, then encrypted
 * JSON and stream frames until either side closes. Runs on its own thread
 * from [run]; sends may come from any thread.
 */
class LinkConnection internal constructor(private val context: Context, private val pipe: LinkPipe) {
    val path: LinkWire.Path = pipe.path
    val address: String = pipe.address

    @Volatile var peerName: String = ""
        private set
    @Volatile var platform: String = ""
        private set
    @Volatile var fingerprint: String = ""
        private set
    @Volatile var pairingCode: String? = null
        private set
    /**
     * The person confirms on the computer, which says pair.ok first: pairing
     * by a scanned QR code, or over the relay after this phone asked.
     */
    @Volatile var confirmOnComputer: Boolean = false
        private set
    /** True once this computer is paired and the session (hello onwards) runs. */
    @Volatile var ready: Boolean = false
        private set
    /** What the computer said it can do in its hello. */
    @Volatile var remoteFeatures: Set<String> = emptySet()
        private set
    @Volatile var closed = false
        private set

    private lateinit var sender: NoiseCipher
    private lateinit var receiver: NoiseCipher
    private var remoteStatic: ByteArray? = null
    /** The computer's static public key, once the handshake has it. */
    internal val remoteKey: ByteArray? get() = remoteStatic
    /**
     * Every transport write goes through here to one writer thread, which
     * encrypts in the order it writes so nonces go out in order: callers
     * include the main thread (Pair, Unpair, broadcasts from receivers),
     * which Android does not let touch a socket.
     */
    private val outbox = LinkOutbox()
    private val output = BufferedOutputStream(pipe.output, OUTPUT_BUFFER)
    @Volatile var lastReceivedAt = System.currentTimeMillis()
        private set

    private val nextStream = AtomicInteger(2)
    private val sinks = ConcurrentHashMap<Int, IncomingStream>()
    private val outgoing = ConcurrentHashMap<Int, OutgoingStream>()
    private val loggedUnknown = ConcurrentHashMap.newKeySet<String>()
    /** Streams whose announcement this computer may not get; their chunks are never sent. */
    private val blockedStreams = ConcurrentHashMap.newKeySet<Int>()

    private val writer = Thread({ writeLoop() }, "link-write").apply { isDaemon = true }
    /** Linux thread ids of the write and read threads, once each runs, for [boostThreads]. */
    @Volatile private var writerTid = 0
    @Volatile private var readerTid = 0
    /** While boosted: each thread's priority from before, to go back to. */
    private var boosted: Map<Int, Int>? = null

    init {
        writer.start()
    }

    /** [ackEvery]: bytes between acks, every 64 KB to a computer that lists [AckWindow.FEATURE]. */
    private class IncomingStream(val sink: LinkStreamSink, val ackEvery: Long) {
        var received = 0L
        var acked = 0L
    }

    /** [window]: to a computer that lists [AckWindow.FEATURE], how much of a file may wait for an ack. Used under [lock]. */
    private class OutgoingStream(val window: AckWindow?) {
        @Volatile var sent = 0L
        @Volatile var acked = 0L
        @Volatile var cancelled = false
        val lock = Object()
    }

    fun run() {
        readerTid = currentTid()
        try {
            pipe.prepare()
            pipe.setReadTimeout(HANDSHAKE_TIMEOUT_MS)
            val input = DataInputStream(BufferedInputStream(pipe.input))
            if (!handshake(input)) return
            pipe.setReadTimeout(0)
            readLoop(input)
        } catch (e: Exception) {
            if (!closed) Log.i(TAG, "Connection ended: ${e.javaClass.simpleName}")
        } finally {
            close()
        }
    }

    private fun handshake(input: DataInputStream): Boolean {
        val noise = NoiseXX(initiator = false, LinkWire.PROLOGUE.toByteArray(Charsets.US_ASCII), LinkKeys.staticKey(context))
        noise.readMessage(LinkWire.readFrame(input))
        val relay = path == LinkWire.Path.RELAY
        // Over the relay the room says which computer this is, so its window alone counts.
        val gate = Link.pairingGate(path, pipe.expectedPeer)
        val hello = JSONObject()
            .put("name", Link.phoneName(context))
            .put("platform", "android")
            .put("pairing", gate.open)
            .put("pairingLeftMs", gate.leftMs)
            .apply { if (gate.computerConfirms) put("confirm", "computer") }
            .apply { if (!relay) LinkQrPairing.proof(context)?.let { put("qr", it) } }
        LinkWire.writeFrame(output, noise.writeMessage(hello.toString().toByteArray()))
        val third = JSONObject(String(noise.readMessage(LinkWire.readFrame(input)), Charsets.UTF_8))
        val rs = noise.remoteStatic ?: return false
        // A relay room is one computer's: any other key, paired or not, does not belong in it.
        pipe.expectedPeer?.let { if (!it.contentEquals(rs)) return false }
        remoteStatic = rs
        fingerprint = LinkWire.fingerprint(rs)
        peerName = third.optString("name").take(80)
        platform = third.optString("platform").take(20)
        val (send, receive) = noise.split()
        sender = send
        receiver = receive
        when (third.optString("mode")) {
            "connect" -> {
                if (LinkPeers.find(context, rs) == null) return false
                startSession()
            }
            "pair" -> {
                // Over the relay, only the computer the window is for, while it is open.
                val allowed = Link.pairingGate(path, rs)
                if (!allowed.open) return false
                if (relay) {
                    // Who confirms is what msg 2 told the computer, even if the window changed since.
                    confirmOnComputer = gate.computerConfirms
                } else if (LinkQrPairing.active) {
                    // A scanned QR code pairs that computer alone, once the person confirms on it.
                    if (!LinkQrPairing.matches(rs) || !third.optBoolean("qr")) return false
                    confirmOnComputer = true
                }
                pairingCode = LinkWire.pairingCode(noise.handshakeHash)
                if (!Link.offerPairing(this)) return false
            }
            else -> return false
        }
        return true
    }

    /** The person tapped Pair on the phone, or clicked Pair on the computer. */
    fun acceptPairing() {
        val rs = remoteStatic ?: return
        LinkPeers.add(context, rs, peerName, platform)
        Analytics.computerPaired(platform)
        send(JSONObject().put("t", "pair.ok").put("phoneName", Link.phoneName(context)))
        pairingCode = null
        startSession()
    }

    fun rejectPairing() {
        send(JSONObject().put("t", "pair.no"))
        close()
    }

    private fun startSession() {
        LinkPeers.touch(context, fingerprint, peerName)
        ready = true
        Link.onSessionStarted(this)
    }

    private fun readLoop(input: DataInputStream) {
        val pending = ByteArrayOutputStream()
        while (!closed) {
            val frame = LinkWire.readFrame(input)
            val plain = receiver.decrypt(EMPTY, frame)
            lastReceivedAt = System.currentTimeMillis()
            if (plain.isEmpty()) continue
            when (plain[0]) {
                LinkWire.KIND_JSON, LinkWire.KIND_JSON_Z -> {
                    val body = if (pending.size() > 0) {
                        pending.write(plain, 1, plain.size - 1)
                        pending.toByteArray().also { pending.reset() }
                    } else {
                        plain.copyOfRange(1, plain.size)
                    }
                    val json = if (plain[0] == LinkWire.KIND_JSON_Z) (LinkWire.inflate(body, MAX_JSON) ?: continue) else body
                    val message = runCatching { JSONObject(String(json, Charsets.UTF_8)) }.getOrNull() ?: continue
                    onMessage(message)
                }
                LinkWire.KIND_JSON_PART -> {
                    if (pending.size() + plain.size > MAX_JSON) throw NoiseException("JSON too big")
                    pending.write(plain, 1, plain.size - 1)
                }
                LinkWire.KIND_STREAM -> if (ready) onChunk(plain)
            }
        }
    }

    private fun onMessage(message: JSONObject) {
        val type = message.optString("t")
        if (!ready) {
            // Before pairing is done the computer can only give up, or confirm when the person does so there.
            if (type == "pair.no") {
                Link.onPairingCancelled(this)
                close()
            } else if (type == "pair.ok" && confirmOnComputer) {
                Link.computerConfirmed(this)
            }
            return
        }
        // What this computer may not use is refused here, before any handler sees it.
        if (!LinkPermissions.allows(context, fingerprint, type, message)) {
            if (message.has("id")) replyError(message.optInt("id"), LinkPermissions.deniedError())
            if (message.has("stream")) send(JSONObject().put("t", "stream.cancel").put("stream", message.optInt("stream")))
            return
        }
        // screen.stop also comes from the phone side when mirroring ends; only what the computer asks for counts.
        if (type != "screen.stop") LinkFeatures.usageOf(type)?.let { Analytics.computerUse(context, it) }
        when (type) {
            "hello" -> {
                val list = message.optJSONArray("features")
                remoteFeatures = (0 until (list?.length() ?: 0)).map { list!!.optString(it) }.toSet()
                PhoneMic.onRemoteHello(context)
                PhoneHeadsetTile.refresh(context)
            }
            "ping" -> LinkKeepAlive.sendPong(context, this)
            "pong" -> Unit
            "unpair" -> {
                Analytics.computerUnpaired(byPhone = false)
                LinkPeers.remove(context, fingerprint)
                close()
            }
            "stream.ack" -> outgoing[message.optInt("stream")]?.let { stream ->
                synchronized(stream.lock) {
                    val bytes = message.optLong("bytes")
                    stream.acked = maxOf(stream.acked, bytes)
                    stream.window?.onAck(bytes)
                    stream.lock.notifyAll()
                }
            }
            "stream.end" -> sinks.remove(message.optInt("stream"))?.sink?.end(message.optString("sha256").ifBlank { null })
            "stream.cancel" -> {
                val id = message.optInt("stream")
                sinks.remove(id)?.sink?.cancel()
                outgoing[id]?.let { stream ->
                    stream.cancelled = true
                    synchronized(stream.lock) { stream.lock.notifyAll() }
                    outbox.wake()
                }
            }
            // Streams must be set up before their first chunk is read, so these
            // run here on the reader thread.
            "file.offer" -> LinkFiles.receive(context, this, message)?.let { acceptStream(message.optInt("stream"), it) }
            "files.put" -> LinkPhoneFiles.receive(context, this, message)?.let { acceptStream(message.optInt("stream"), it) }
            AgentInstall.TYPE -> AgentInstall.receive(context, this, message)?.let { acceptStream(message.optInt("stream"), it) }
            DevMode.INSTALL -> DevInstall.receive(context, this, message)?.let { acceptStream(message.optInt("stream"), it) }
            PhoneHeadset.START -> PhoneHeadset.receive(context, this, message)?.let { acceptStream(message.optInt("stream"), it) }
            else -> {
                val known = LinkHandlers.handle(context, this, type, message)
                if (!known && loggedUnknown.add(type)) Log.i(TAG, "Ignoring message type $type")
            }
        }
    }

    private fun onChunk(plain: ByteArray) {
        val id = LinkWire.streamId(plain)
        val stream = sinks[id] ?: return
        val length = plain.size - 5
        // Hands the bytes to the stream's writer; blocks only while its small queue is full.
        stream.sink.write(plain, 5, length)
        stream.received += length
        if (stream.received - stream.acked >= stream.ackEvery) {
            stream.acked = stream.received
            send(JSONObject().put("t", "stream.ack").put("stream", id).put("bytes", stream.received))
        }
    }

    /** Sends one JSON message; bigger than one frame is split with continuation frames, and compressed for a computer that takes it. */
    fun send(message: JSONObject) {
        val type = message.optString("t")
        // Per-computer access: hold back what this computer may not use, and its stream with it.
        if (ready && !LinkPermissions.allows(context, fingerprint, type, message)) {
            if (message.has("stream")) blockedStreams += message.optInt("stream")
            return
        }
        val out = if (ready && type == "hello") LinkPermissions.filterHello(context, fingerprint, message) else message
        val bytes = out.toString().toByteArray(Charsets.UTF_8)
        // Compressed only once the computer's hello said it takes it.
        val parts = LinkWire.jsonPlains(bytes, LinkWire.ZJSON in remoteFeatures, MAX_PLAIN - 1)
        // A stream's own messages (stream.end) stay behind its queued chunks.
        val stream = if (type != "stream.ack" && out.has("stream")) out.optInt("stream") else null
        outbox.putMessage(parts, stream)
    }

    fun reply(id: Int, data: JSONObject = JSONObject()) {
        send(data.put("t", "ok").put("re", id))
    }

    fun replyError(id: Int, error: LinkError) {
        send(JSONObject().put("t", "err").put("re", id).put("code", error.code).put("msg", error.message.orEmpty()))
    }

    /**
     * Takes a stream the computer announced in a request. Call on the reader
     * thread, before its chunks. [sink] runs on a writer of its own.
     */
    fun acceptStream(stream: Int, sink: LinkStreamSink) {
        val ackEvery = if (AckWindow.FEATURE in remoteFeatures) AckWindow.FINE_ACK_EVERY else ACK_EVERY
        sinks[stream] = IncomingStream(LinkStreamWriter(sink, onFailed = { writer, e -> streamFailed(stream, writer, e) }), ackEvery)
    }

    /** On the stream's writer: saving it failed, so the computer stops sending it. */
    private fun streamFailed(stream: Int, writer: LinkStreamWriter, e: Exception) {
        Log.w(TAG, "Could not save stream: ${e.javaClass.simpleName}")
        sinks[stream]?.let { if (it.sink === writer) sinks.remove(stream, it) }
        if (!closed) send(JSONObject().put("t", "stream.cancel").put("stream", stream))
    }

    fun newStreamId(): Int = nextStream.getAndAdd(2)

    /** Any stream open either way: a file or photo moving, or a live screen, audio or camera stream. */
    val streaming: Boolean get() = sinks.isNotEmpty() || outgoing.isNotEmpty()

    /** Bytes sent on [stream] the computer has not acknowledged yet. */
    fun unacked(stream: Int): Long = outgoing[stream]?.let { it.sent - it.acked } ?: 0L

    fun openStream(stream: Int) {
        outgoing[stream] = OutgoingStream(if (AckWindow.FEATURE in remoteFeatures) AckWindow() else null)
    }

    /**
     * One chunk of an open stream. Blocks while [MAX_UNACKED] bytes (to a
     * computer that lists [AckWindow.FEATURE], what its window allows) wait
     * for an ack, unless [wait] is false. False once the stream is cancelled
     * or the connection closed.
     */
    fun sendChunk(stream: Int, bytes: ByteArray, offset: Int, length: Int, wait: Boolean = true): Boolean {
        val state = outgoing[stream] ?: return false
        if (stream in blockedStreams) return false
        if (wait) {
            synchronized(state.lock) {
                while (!closed && !state.cancelled && state.sent - state.acked > (state.window?.limit() ?: MAX_UNACKED)) state.lock.wait(1_000)
            }
        }
        if (closed || state.cancelled) return false
        // Waits for room in the outbox too, unless [wait] is false. Only live streams (screen video,
        // mirror audio, camera) never wait, and they go out before file streams.
        val chunk = LinkWire.streamChunk(stream, bytes, offset, length)
        if (!outbox.putChunk(stream, chunk, wait, live = !wait) { state.cancelled }) return false
        state.sent += length
        // Only a file's chunks count: live ones never wait for the window.
        if (wait) state.window?.let { window -> synchronized(state.lock) { window.onSent(state.sent) } }
        return true
    }

    fun endStream(stream: Int, sha256: String?) {
        outgoing.remove(stream)
        send(JSONObject().put("t", "stream.end").put("stream", stream).apply { if (sha256 != null) put("sha256", sha256) })
    }

    fun cancelStream(stream: Int) {
        outgoing.remove(stream)
        outbox.dropStream(stream)
        send(JSONObject().put("t", "stream.cancel").put("stream", stream))
    }

    /** Streams [input] whole, then ends with its SHA-256. Blocking; run off the main thread. */
    fun sendStream(stream: Int, input: InputStream): Boolean {
        openStream(stream)
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(LinkWire.MAX_CHUNK)
        input.use {
            while (true) {
                val read = it.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                digest.update(buffer, 0, read)
                if (!sendChunk(stream, buffer, 0, read)) {
                    if (!closed) cancelStream(stream)
                    return false
                }
            }
        }
        endStream(stream, LinkWire.hex(digest.digest()))
        return true
    }

    /** Runs on [writer] until the connection closes, then closes the socket. */
    /**
     * The screen share's thread test ([MirrorTests.THREADS]): the write and read
     * threads at display priority while [on], back to what they were after.
     */
    @Synchronized
    fun boostThreads(on: Boolean) {
        if (on) {
            if (boosted != null || closed) return
            val tids = listOf(writerTid, readerTid).filter { it > 0 }.distinct()
            boosted = tids.associateWith { tid ->
                runCatching { android.os.Process.getThreadPriority(tid) }.getOrDefault(android.os.Process.THREAD_PRIORITY_DEFAULT)
            }
            tids.forEach { tid -> runCatching { android.os.Process.setThreadPriority(tid, android.os.Process.THREAD_PRIORITY_DISPLAY) } }
        } else {
            val before = boosted ?: return
            boosted = null
            if (closed) return
            before.forEach { (tid, priority) -> runCatching { android.os.Process.setThreadPriority(tid, priority) } }
        }
    }

    private fun currentTid(): Int = runCatching { android.os.Process.myTid() }.getOrDefault(0)

    private fun writeLoop() {
        writerTid = currentTid()
        try {
            while (true) {
                // Flush only before waiting, and after JSON so replies never sit in the buffer.
                val item = outbox.poll() ?: run {
                    output.flush()
                    outbox.take()
                } ?: break
                for (plain in item.plains) {
                    if (sender.nonce >= LinkWire.NONCE_LIMIT) {
                        close()
                        return
                    }
                    LinkWire.writeFrame(output, sender.encrypt(EMPTY, plain), flush = false)
                }
                if (item.json) output.flush()
            }
        } catch (e: Exception) {
            if (!closed) Log.i(TAG, "Write failed: ${e.javaClass.simpleName}")
            close()
        } finally {
            runCatching { pipe.close() }
        }
    }

    fun close() {
        if (closed) return
        closed = true
        // Lets an unpair or pair.no already queued go out before the socket closes.
        outbox.close()
        sinks.values.forEach { runCatching { it.sink.cancel() } }
        sinks.clear()
        outgoing.values.forEach { stream -> synchronized(stream.lock) { stream.lock.notifyAll() } }
        Link.onClosed(this)
    }

    companion object {
        private const val TAG = "LinkConnection"
        private val EMPTY = ByteArray(0)
        private const val HANDSHAKE_TIMEOUT_MS = 15_000
        private const val MAX_PLAIN = LinkWire.MAX_FRAME - 16
        private const val ACK_EVERY = 1L shl 20
        private const val MAX_UNACKED = 4L shl 20
        private const val MAX_JSON = 16 shl 20
        private const val OUTPUT_BUFFER = 128 * 1024
    }
}
