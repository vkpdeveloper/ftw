import { createHash, type Hash } from 'node:crypto'
import { AckWindow, FINE_ACK, FINE_ACK_EVERY } from './ackwindow'
import { MAX_PLAINTEXT, type SecureChannel } from './channel'
import { InflateError, ReplyCache, SAME, ZJSON, deflateBody, inflateBody, sameReply, type HeldReply } from './lean'

export const KIND_JSON = 0x01
export const KIND_STREAM = 0x02
/** A JSON message too long for one transport message: more parts follow. */
export const KIND_JSON_PART = 0x03
/** The end of a JSON message whose body, joined with its parts, is raw-DEFLATE compressed. Only to a side whose hello lists `zjson`. */
export const KIND_JSON_Z = 0x04

export const MAX_STREAM_CHUNK = 60_000
const ACK_EVERY = 1024 * 1024
/** Live video is acked this often, so the phone sees within a frame or two that this side fell behind (`liveAck`). */
export const LIVE_ACK_EVERY = 32 * 1024
/**
 * A live stream acked more often than every megabyte that goes this quiet
 * gets the rest acked too: on a still screen the last few KB under the ack
 * step would otherwise wait for an ack until the screen changes, and count
 * against the next burst (a tap's answer) as video still on its way.
 */
export const QUIET_ACK_MS = 50
/**
 * The quiet ack goes at once only for this much or more: on a still screen the
 * phone repeats its last picture now and then, a few hundred bytes each, and an
 * ack for each would wake its Wi-Fi as often. Less than this never counts on the
 * phone (it lets at least two ack steps wait), so it waits for [LAZY_ACK_MS].
 */
export const QUIET_ACK_MIN_BYTES = 8 * 1024
/** Less than [QUIET_ACK_MIN_BYTES] is acked once its first byte waited this long. */
export const LAZY_ACK_MS = 5_000
const MAX_UNACKED = 4 * 1024 * 1024
/** Stream bytes allowed to wait in the socket's send buffer, so replies and acks queue behind little. */
export const MAX_QUEUED_STREAM_BYTES = 512 * 1024
/**
 * The same while the person is using the phone live (a screen share, its sound
 * or the camera come in, or a request waits for its answer): touches, requests
 * and acks then queue behind at most this much of a file.
 */
export const LIVE_QUEUED_STREAM_BYTES = 64 * 1024
export const MAX_JSON = 16 * 1024 * 1024
const KEEPALIVE_TICK_MS = 5_000
/** A tick this late means this computer slept. */
const SLEPT_MS = 15_000
export const PING_EVERY_MS = 10_000
export const SILENCE_LIMIT_MS = 25_000
/**
 * Watched closely, while the phone's screen is on or a live stream runs
 * ([Peer.live]): a ping goes once the link has been quiet this often, and at
 * least every [PING_EVERY_MS]; whatever comes in shows the link works. A link
 * this quiet is dead, so a dropped share is picked up again within seconds
 * (`screenResume`).
 */
export const WATCH_PING_EVERY_MS = 500
export const WATCH_SILENCE_LIMIT_MS = 6_000
/**
 * A ping unanswered this long makes a closely watched link suspect
 * ([Peer.onQuiet]): its phone's other routes are dialed beside it, so a phone
 * that left the Wi-Fi is reached over Tailscale or the relay in a second or
 * two, not after the silence limit. A slow route gets [SUSPECT_RTTS] of its
 * own round trips, if that is longer, up to [SUSPECT_SLOW_MS]; the first is
 * timed on the ping the phone's hello brings.
 */
export const SUSPECT_MS = 750
export const SUSPECT_RTTS = 4
/** The same for a link not watched closely. */
export const SUSPECT_SLOW_MS = 3_000
/**
 * While a file moves either way, what comes in comes at the file's pace (its
 * acks, or its chunks), and an answer waits behind it: a ping may go
 * unanswered for this many of the longest waits lately between two things
 * heard, and at least [SUSPECT_SLOW_MS]. Before a file showed its pace no
 * ping makes the link suspect, and its silence limit is [SILENCE_LIMIT_MS].
 */
export const SUSPECT_GAPS = 3
/**
 * Both: an idle link is pinged rarely. A phone that lists it keeps a quiet
 * link for minutes ([SLOW_PING] phones drop one after 4 minutes, older ones
 * after 60 s), and says in its pong whether its screen is off; newer ones
 * also send that pong unasked when the screen turns on or off.
 */
export const SLOW_PING = 'slowPing'
/** To a phone that lists [SLOW_PING], while nothing goes on over the link: a ping this often. */
export const IDLE_PING_EVERY_MS = 60_000
/** The same while the phone's last pong said its screen is off. */
export const IDLE_SCREEN_OFF_PING_EVERY_MS = 120_000
/** An idle link with nothing heard for its ping interval and this long is gone. */
export const IDLE_GRACE_MS = 20_000
const WATCH_TICK_MS = 250
/** For a side that never answered a ping, such as a phone while pairing is confirmed. */
export const QUIET_LIMIT_MS = 60_000

export type Wire = { t: string; [field: string]: unknown }

export class PeerError extends Error {
  constructor(
    readonly code: string,
    message: string,
  ) {
    super(message)
  }
}

interface Pending {
  resolve: (data: Wire) => void
  reject: (error: Error) => void
  onProgress?: (message: Wire) => void
  timer: ReturnType<typeof setTimeout>
  /** A request someone waits on, not one that only announces a stream (files.put). */
  interactive: boolean
  /** Where a reply with a `hash` is kept; unset for a request that announces a stream. */
  cacheKey?: string
  /** The reply sent as `have`, handed back when the answer is `same`. */
  held?: HeldReply
}

export interface StreamSink {
  data: (chunk: Buffer) => void
  /** ok is false for a cancel or a checksum mismatch. */
  end: (ok: boolean) => void
}

interface Incoming {
  sink: StreamSink
  /** The running SHA-256 of a file stream, checked at its end; null for a live stream, whose bytes are played, not kept. */
  hash: Hash | null
  received: number
  ackedAt: number
  ackEvery: number
  live: boolean
  /** Whether what came since the last ack is acked once the stream goes quiet. */
  quietAck: boolean
  /** Acks what came since the last ack once the stream goes quiet ([QUIET_ACK_MS]). */
  quiet?: ReturnType<typeof setTimeout>
  /** When the oldest byte not acked yet came, for [LAZY_ACK_MS]. */
  waitingSince?: number
}

export interface AcceptOptions {
  /**
   * Bytes between acks; live video uses [LIVE_ACK_EVERY]. By default every
   * megabyte, or every [FINE_ACK_EVERY] when the sender's hello lists `fineAck`.
   */
  ackEvery?: number
  /**
   * A live stream (screen share, its sound, the camera): while one comes in,
   * files going out keep less queued. By default a stream acked more often
   * than every megabyte is live, as all of those are. A live stream's
   * SHA-256 is not checked: its bytes go to a decoder as they come, and
   * hashing every frame costs more than a bad end could tell.
   */
  live?: boolean
}

interface Outgoing {
  sent: number
  acked: number
  cancelled: boolean
  wake: (() => void) | null
  /** To a side that lists `fineAck`: how much may wait unacknowledged, learned from its acks. */
  window: AckWindow | null
}

/**
 * Splits a JSON message into transport plaintexts (one, or parts then a
 * final). With [deflate], a body that gets smaller goes compressed and its
 * final is KIND_JSON_Z.
 */
export function encodeJson(message: Wire, deflate = false): Buffer[] {
  const plain = Buffer.from(JSON.stringify(message), 'utf8')
  const packed = deflate ? deflateBody(plain) : null
  const body = packed ?? plain
  const final = packed ? KIND_JSON_Z : KIND_JSON
  const room = MAX_PLAINTEXT - 1
  if (body.length <= room) return [Buffer.concat([Buffer.from([final]), body])]
  const parts: Buffer[] = []
  for (let offset = 0; offset < body.length; offset += room) {
    const last = offset + room >= body.length
    parts.push(Buffer.concat([Buffer.from([last ? final : KIND_JSON_PART]), body.subarray(offset, offset + room)]))
  }
  return parts
}

/** Joins a JSON message's body from its parts and final, inflated when the final is KIND_JSON_Z. Throws InflateError. */
export function decodeJson(parts: Buffer[], final: Buffer): Buffer {
  const body = Buffer.concat([...parts, final.subarray(1)])
  return final[0] === KIND_JSON_Z ? inflateBody(body, MAX_JSON) : body
}

/** Splits stream bytes into chunk plaintexts. */
export function encodeStreamChunks(stream: number, bytes: Buffer): Buffer[] {
  const out: Buffer[] = []
  for (let offset = 0; offset < bytes.length; offset += MAX_STREAM_CHUNK) {
    const header = Buffer.alloc(5)
    header[0] = KIND_STREAM
    header.writeUInt32BE(stream, 1)
    out.push(Buffer.concat([header, bytes.subarray(offset, offset + MAX_STREAM_CHUNK)]))
  }
  return out
}

/**
 * One connected device: JSON messages, requests with replies, streams and
 * keep-alive over a [SecureChannel]. Both the desktop and the fake phone use it.
 */
export class Peer {
  /** Events and requests from the other side. Requests carry an `id`. */
  onMessage: (message: Wire) => void = () => {}
  onClose: (error?: Error) => void = () => {}
  /** The link turned suspect ([SUSPECT_MS]), or answered again after that. */
  onQuiet: (quiet: boolean) => void = () => {}

  private nextId = 1
  private nextStream: number
  private readonly pending = new Map<number, Pending>()
  private readonly incoming = new Map<number, Incoming>()
  private readonly outgoing = new Map<number, Outgoing>()
  /**
   * Chunks for a stream nobody accepted yet. A reply like photos.get and the
   * first chunks can arrive in one read, before the caller sees the reply.
   * The sender never has more than 4 MB unacknowledged, which bounds this.
   */
  private readonly early = new Map<number, Buffer[]>()
  private readonly endedEarly = new Map<number, Wire>()
  private jsonParts: Buffer[] = []
  private jsonPartBytes = 0
  private lastHeard = Date.now()
  /** When something last came in; unlike [lastHeard], never moved on to give the other side time. */
  private lastReceived = 0
  /** Whether the other side answers pings, so its silence means it is gone. */
  private heardPong = false
  private pingTimer: ReturnType<typeof setInterval>
  private tickMs = KEEPALIVE_TICK_MS
  private lastTick = Date.now()
  private lastPing = Date.now()
  /** When the first ping since anything was heard went out; null while nothing is unanswered. */
  private pingedAt: number | null = null
  private suspectTimer: ReturnType<typeof setTimeout> | null = null
  private suspect = false
  /** How long a ping takes to be answered here, smoothed; 0 until one was. */
  private rttMs = 0
  /** While a file moves ([streaming]): the longest wait lately between two things heard, easing off by an eighth with each; 0 until one came. */
  private streamGapMs = 0
  private liveStream = false
  /** The ping interval keepAlive last used: a closer watch gives the other side a fresh ping's time first. */
  private watchEvery = PING_EVERY_MS
  /** A closer watch already gave the other side a fresh ping's time since it last sent anything: given once, until it does. */
  private watchGraced = false
  /** The phone's last pong said its screen is off ([SLOW_PING]). */
  private phoneScreenOff = false
  /** When a raw live chunk last went out (the computer's sound to the phone), so the link is not idle. */
  private rawSentAt = Number.NEGATIVE_INFINITY
  private readonly unknownLogged = new Set<string>()
  /** What the other side's last hello listed. Empty until it says hello. */
  remoteFeatures: ReadonlySet<string> = new Set()
  /**
   * Replies kept for `have`, one cache per phone so a new connection keeps
   * them. Used only once the other side's hello lists `same`.
   */
  replies: ReplyCache | null = null
  closed = false

  constructor(
    readonly channel: SecureChannel,
    /** Desktop streams are odd, phone streams even. */
    private readonly side: 'desktop' | 'phone',
  ) {
    this.nextStream = side === 'desktop' ? 1 : 2
    channel.onMessage = (plaintext) => this.receive(plaintext)
    channel.onClose = (error) => this.handleClose(error)
    this.pingTimer = setInterval(() => this.keepAlive(), KEEPALIVE_TICK_MS)
  }

  /** Whether a live stream (the phone's screen) runs over this link, so it is watched closely. */
  get live(): boolean {
    return this.liveStream
  }

  /** A live stream starts or ends on this link: while one runs it is watched closely ([WATCH_PING_EVERY_MS]). */
  set live(on: boolean) {
    if (on === this.liveStream || this.closed) return
    this.liveStream = on
    this.retick()
  }

  /** Whether a ping has gone unanswered past [SUSPECT_MS] ([onQuiet]). */
  get quiet(): boolean {
    return this.suspect
  }

  /** When something last came in over this link; 0 before anything did. */
  get heardAt(): number {
    return this.lastReceived
  }

  /**
   * Watched closely ([WATCH_PING_EVERY_MS]): a live stream runs, or the phone
   * that answered a ping lists [SLOW_PING] and last said its screen is on,
   * so someone is using it and may switch its Wi-Fi off any moment.
   */
  private get watched(): boolean {
    return this.liveStream || (this.side === 'desktop' && this.heardPong && this.remoteFeatures.has(SLOW_PING) && !this.phoneScreenOff)
  }

  /** A file moves either way (not a live stream), so what comes in comes at its pace ([SUSPECT_GAPS]). */
  private get streaming(): boolean {
    if (this.outgoing.size > 0) return true
    for (const entry of this.incoming.values()) if (!entry.live) return true
    return false
  }

  /**
   * How closely the link is watched now: pings every [every] ms, and gone
   * after [limit] ms with nothing heard. Watched closely: 0.5 s and 6 s, or
   * 25 s while a file moves without a live stream, since a slow route may
   * take that long between its acks. Idle, to a phone that lists
   * [SLOW_PING] and answered a ping, with no stream, request or sound under
   * way: 60 s (120 s while its screen is off) and 20 s more. Otherwise 10 s
   * and 25 s, or 60 s for a side that never answered a ping.
   */
  cadence(now = Date.now()): { every: number; limit: number } {
    if (!this.heardPong) return { every: this.liveStream ? WATCH_PING_EVERY_MS : PING_EVERY_MS, limit: QUIET_LIMIT_MS }
    if (this.watched) {
      return { every: WATCH_PING_EVERY_MS, limit: this.liveStream || !this.streaming ? WATCH_SILENCE_LIMIT_MS : SILENCE_LIMIT_MS }
    }
    if (!this.remoteFeatures.has(SLOW_PING) || this.busy(now)) return { every: PING_EVERY_MS, limit: SILENCE_LIMIT_MS }
    const every = this.phoneScreenOff ? IDLE_SCREEN_OFF_PING_EVERY_MS : IDLE_PING_EVERY_MS
    return { every, limit: every + IDLE_GRACE_MS }
  }

  /**
   * Something suggests the link may be gone (the phone came back to the
   * relay, this computer's network changed): a ping now, and the link turns
   * suspect after [SUSPECT_MS] if nothing answers, watched closely or not
   * (while a file moves, as [SUSPECT_GAPS] says).
   */
  probe() {
    if (!this.closed && this.pingedAt === null) this.ping(Date.now(), this.suspectAfter(true))
  }

  private get suspectMs(): number {
    return Math.min(SUSPECT_SLOW_MS, Math.max(SUSPECT_MS, this.rttMs * SUSPECT_RTTS))
  }

  /** How long a ping may go unanswered before the link is suspect; null: no ping can tell now. */
  private suspectAfter(probe = false): number | null {
    if (this.streaming) return this.streamGapMs ? Math.max(SUSPECT_SLOW_MS, this.streamGapMs * SUSPECT_GAPS) : null
    return probe || this.watched ? this.suspectMs : SUSPECT_SLOW_MS
  }

  /** The keep-alive tick: quick while watched closely, so a quiet link is pinged in time. */
  private retick() {
    const tick = this.watched ? WATCH_TICK_MS : KEEPALIVE_TICK_MS
    if (tick === this.tickMs || this.closed) return
    this.tickMs = tick
    clearInterval(this.pingTimer)
    this.pingTimer = setInterval(() => this.keepAlive(), tick)
  }

  private ping(now: number, suspectMs = this.suspectAfter()) {
    this.lastPing = now
    // Only to a phone that lists slowPing, and armed before sending, so an answer that comes back at once
    // clears it. The ping its hello brings is only timed, so the first watched ping knows the route's pace.
    if (suspectMs !== null && this.pingedAt === null && this.remoteFeatures.has(SLOW_PING)) {
      this.pingedAt = now
      if (this.heardPong) this.suspectTimer = setTimeout(() => {
        this.suspectTimer = null
        if (this.closed || this.suspect) return
        this.suspect = true
        this.onQuiet(true)
      }, suspectMs)
    }
    this.send({ t: 'ping' })
  }

  /** Something came in after a ping went out at [pingedAt]: it is answered. */
  private heard(pingedAt: number) {
    // While a file moves, the answer waited behind it: no round trip of the route.
    if (!this.streaming) {
      const sample = Date.now() - pingedAt
      this.rttMs = this.rttMs ? (this.rttMs * 7 + sample) / 8 : sample
    }
    this.pingedAt = null
    if (this.suspectTimer) clearTimeout(this.suspectTimer)
    this.suspectTimer = null
    if (!this.suspect) return
    this.suspect = false
    this.onQuiet(false)
  }

  /** A stream either way, a request waiting for its answer, or sound going out lately. */
  private busy(now: number): boolean {
    return this.pending.size > 0 || this.incoming.size > 0 || this.outgoing.size > 0 || now - this.rawSentAt < PING_EVERY_MS
  }

  private keepAlive() {
    const now = Date.now()
    const { every, limit } = this.cadence(now)
    // A late tick means this computer slept: the other side gets a fresh ping's worth of time to answer.
    if (now - this.lastTick > SLEPT_MS) this.lastHeard = Math.max(this.lastHeard, now - every)
    this.lastTick = now
    // Watched more closely from now (a request after a quiet while): the same, so it is not dropped for the quiet before.
    if (every < this.watchEvery && !this.watchGraced && now - this.lastHeard > every) {
      this.lastHeard = now - every
      this.watchGraced = true
    }
    this.watchEvery = every
    if (now - this.lastHeard > limit) return this.close(new Error(`no reply for ${Math.round(limit / 1000)} s`))
    // Watched closely, whatever comes in shows the link works; a ping still goes every 10 s, so the phone hears from this side.
    if (this.watched && this.heardPong && now - this.lastHeard < every && now - this.lastPing < PING_EVERY_MS) return
    if (now - this.lastPing < every) return
    this.ping(now)
  }

  send(message: Wire) {
    if (this.closed) return
    for (const part of encodeJson(message, this.remoteFeatures.has(ZJSON))) this.channel.send(part)
  }

  request(
    t: string,
    params: object = {},
    /** [onProgress] gets the `assistant.delta` and `chats.step` events of this request. */
    options: { timeoutMs?: number; onProgress?: (message: Wire) => void } = {},
  ): Promise<Wire> {
    if (this.closed) return Promise.reject(new PeerError('failed', 'Phone is not connected'))
    const id = this.nextId++
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(id)
        reject(new PeerError('failed', 'The phone did not answer'))
      }, options.timeoutMs ?? 30_000)
      const interactive = !('stream' in params)
      const entry: Pending = { resolve, reject, onProgress: options.onProgress, timer, interactive }
      let have: { have: string } | null = null
      if (this.replies && this.remoteFeatures.has(SAME) && !('stream' in params)) {
        entry.cacheKey = ReplyCache.key(t, params)
        entry.held = this.replies.get(entry.cacheKey)
        if (entry.held) have = { have: entry.held.hash }
      }
      this.pending.set(id, entry)
      this.send({ ...params, ...have, t, id })
    })
  }

  reply(id: number, data: object = {}) {
    this.send({ ...data, t: 'ok', re: id })
  }

  /**
   * Replies to [request] with [data]. To a side that listed `same`, a list
   * it already holds goes back as `same: true`, and any other list with its `hash`.
   */
  replyTo(request: Wire, data: object = {}) {
    if (typeof request.id !== 'number') return
    const lean = this.remoteFeatures.has(SAME) ? sameReply(request, data) : null
    this.reply(request.id, lean ?? data)
  }

  /** A reply to a request that may be kept: `same` becomes the kept reply, and one with a `hash` is kept without it. */
  private settle(pending: Pending, message: Wire): Wire | null {
    const replies = this.replies
    if (pending.cacheKey === undefined || !replies) return message
    if (message.same === true) {
      if (!pending.held) return null
      return { ...(JSON.parse(pending.held.json) as Wire), re: message.re }
    }
    const { hash, ...reply } = message
    // A stream's announcement is never kept: its bytes come once.
    if (typeof hash === 'string' && !('stream' in reply)) replies.set(pending.cacheKey, hash, reply)
    return reply
  }

  replyError(id: number, code: string, msg: string) {
    this.send({ t: 'err', re: id, code, msg })
  }

  allocStream(): number {
    const id = this.nextStream
    this.nextStream += 2
    return id
  }

  /** Register where bytes of an announced stream go. Call while handling the announcement. */
  acceptStream(stream: number, sink: StreamSink, options: AcceptOptions = {}) {
    const asked = options.ackEvery && options.ackEvery > 0 ? options.ackEvery : 0
    const ackEvery = asked || (this.remoteFeatures.has(FINE_ACK) ? FINE_ACK_EVERY : ACK_EVERY)
    // Only a stream acked often on purpose is live; a file acked often for `fineAck` is not.
    const quietAck = asked > 0 && asked < ACK_EVERY
    const live = options.live ?? quietAck
    this.incoming.set(stream, { sink, hash: live ? null : createHash('sha256'), received: 0, ackedAt: 0, ackEvery, live, quietAck })
    const early = this.early.get(stream)
    this.early.delete(stream)
    for (const chunk of early ?? []) this.receiveChunk(stream, chunk)
    const ended = this.endedEarly.get(stream)
    if (ended) {
      this.endedEarly.delete(stream)
      this.dispatch(ended)
    }
  }

  cancelIncoming(stream: number) {
    const entry = this.incoming.get(stream)
    if (!entry) return
    this.incoming.delete(stream)
    clearTimeout(entry.quiet)
    this.send({ t: 'stream.cancel', stream })
    entry.sink.end(false)
  }

  /**
   * Streams [source] under [stream], waiting whenever 4 MB are unacknowledged
   * (to a side that lists `fineAck`, what [AckWindow] allows), then sends
   * stream.end with the SHA-256. Returns false if cancelled.
   */
  async sendStream(
    stream: number,
    source: AsyncIterable<Buffer> | Iterable<Buffer>,
    onProgress?: (sent: number) => void,
  ): Promise<boolean> {
    const window = this.remoteFeatures.has(FINE_ACK) ? new AckWindow() : null
    const state: Outgoing = { sent: 0, acked: 0, cancelled: false, wake: null, window }
    this.outgoing.set(stream, state)
    const hash = createHash('sha256')
    try {
      for await (const block of source) {
        for (const chunk of encodeStreamChunks(stream, block)) {
          while (!state.cancelled && !this.closed && state.sent - state.acked > (window?.limit(this.liveNow()) ?? MAX_UNACKED)) {
            await new Promise<void>((resolve) => (state.wake = resolve))
          }
          // JSON is written straight away; stream chunks wait while the socket holds enough,
          // so a big file never puts more than this in front of replies, acks and pings.
          // The limit is read again each time: a share can start mid-file.
          for (let room = this.streamRoom(); !state.cancelled && !this.closed && this.channel.pendingBytes > room; room = this.streamRoom()) {
            await this.channel.waitForRoom(room)
          }
          if (state.cancelled || this.closed) return false
          this.channel.send(chunk)
          state.sent += chunk.length - 5
          window?.onSent(state.sent)
        }
        hash.update(block)
        onProgress?.(state.sent)
      }
      if (state.cancelled || this.closed) return false
      this.send({ t: 'stream.end', stream, sha256: hash.digest('hex') })
      return true
    } finally {
      this.outgoing.delete(stream)
    }
  }

  /**
   * Stream bytes that may wait in the socket's buffer before the next chunk:
   * little while something live comes in or a request waits for its answer,
   * so touches and acks are not stuck behind a file; more otherwise, so a lone
   * file keeps enough queued to ride out a busy moment of this process.
   */
  streamRoom(): number {
    return this.liveNow() ? LIVE_QUEUED_STREAM_BYTES : MAX_QUEUED_STREAM_BYTES
  }

  /** Something live comes in, or a request waits for its answer. */
  private liveNow(): boolean {
    for (const entry of this.incoming.values()) if (entry.live) return true
    for (const pending of this.pending.values()) if (pending.interactive) return true
    return false
  }

  /** Sends one raw chunk without the stream.end bookkeeping (live video). */
  sendRawChunk(stream: number, bytes: Buffer) {
    this.rawSentAt = Date.now()
    for (const chunk of encodeStreamChunks(stream, bytes)) this.channel.send(chunk)
  }

  cancelOutgoing(stream: number) {
    const state = this.outgoing.get(stream)
    if (state) {
      state.cancelled = true
      state.wake?.()
    }
    this.send({ t: 'stream.cancel', stream })
  }

  close(error?: Error) {
    this.channel.close(error)
  }

  private receive(plaintext: Buffer) {
    const now = Date.now()
    this.streamGapMs = this.streaming ? Math.max(now - this.lastHeard, (this.streamGapMs * 7) / 8) : 0
    this.lastHeard = now
    this.lastReceived = now
    this.watchGraced = false
    if (this.pingedAt !== null) this.heard(this.pingedAt)
    const kind = plaintext[0]
    if (kind === KIND_STREAM) return this.receiveChunk(plaintext.readUInt32BE(1), plaintext.subarray(5))
    if (kind === KIND_JSON_PART) {
      this.jsonPartBytes += plaintext.length - 1
      if (this.jsonPartBytes > MAX_JSON) return this.close(new Error('message too long'))
      this.jsonParts.push(plaintext.subarray(1))
      return
    }
    if (kind !== KIND_JSON && kind !== KIND_JSON_Z) return
    const parts = this.jsonParts
    this.jsonParts = []
    this.jsonPartBytes = 0
    let body: Buffer
    try {
      body = decodeJson(parts, plaintext)
    } catch (error) {
      if (error instanceof InflateError && error.tooLong) this.close(new Error('message too long'))
      return
    }
    let message: unknown
    try {
      message = JSON.parse(body.toString('utf8'))
    } catch {
      return
    }
    if (!message || typeof message !== 'object' || typeof (message as Wire).t !== 'string') return
    this.dispatch(message as Wire)
  }

  private dispatch(message: Wire) {
    switch (message.t) {
      case 'hello':
        this.remoteFeatures = new Set(Array.isArray(message.features) ? message.features.map(String) : [])
        // Its first pong starts the close watch: asked now, not after the first 10 s, so a route that goes right after a move is noticed too.
        if (this.side === 'desktop' && !this.heardPong && this.remoteFeatures.has(SLOW_PING)) this.ping(Date.now())
        this.retick()
        return this.onMessage(message)
      case 'ping':
        return this.send({ t: 'pong' })
      // Also comes unasked from a phone whose screen turned on or off.
      case 'pong':
        this.heardPong = true
        if (typeof message.screenOff === 'boolean') this.phoneScreenOff = message.screenOff
        this.retick()
        return
      case 'ok':
      case 'err': {
        const re = typeof message.re === 'number' ? message.re : -1
        const pending = this.pending.get(re)
        if (!pending) return
        this.pending.delete(re)
        clearTimeout(pending.timer)
        if (message.t === 'err') {
          pending.reject(new PeerError(String(message.code ?? 'failed'), String(message.msg ?? 'Something went wrong')))
          return
        }
        const reply = this.settle(pending, message)
        if (reply) pending.resolve(reply)
        else pending.reject(new PeerError('failed', 'The phone said nothing changed in a list this computer does not hold'))
        return
      }
      case 'assistant.delta':
      case 'chats.step': {
        const pending = typeof message.re === 'number' ? this.pending.get(message.re) : undefined
        if (pending) {
          // Streaming answers can run long; each delta restarts the clock.
          clearTimeout(pending.timer)
          pending.timer = setTimeout(() => {
            this.pending.delete(message.re as number)
            pending.reject(new PeerError('failed', 'The phone stopped answering'))
          }, 60_000)
          pending.onProgress?.(message)
        }
        return
      }
      case 'stream.ack': {
        const state = this.outgoing.get(Number(message.stream))
        if (state && typeof message.bytes === 'number') {
          state.acked = Math.max(state.acked, message.bytes)
          state.window?.onAck(message.bytes)
          state.wake?.()
          state.wake = null
        }
        return
      }
      case 'stream.end':
      case 'stream.cancel': {
        const stream = Number(message.stream)
        const outgoing = this.outgoing.get(stream)
        if (message.t === 'stream.cancel' && outgoing) {
          outgoing.cancelled = true
          outgoing.wake?.()
        }
        const entry = this.incoming.get(stream)
        if (!entry) {
          // A short stream can end before anyone accepted it; keep the end for acceptStream.
          this.endedEarly.set(stream, message)
          setTimeout(() => this.endedEarly.delete(stream), 10_000)
          return
        }
        this.incoming.delete(stream)
        clearTimeout(entry.quiet)
        entry.sink.end(message.t === 'stream.end' && (entry.hash === null || entry.hash.digest('hex') === message.sha256))
        return
      }
      default:
        this.onMessage(message)
    }
  }

  private receiveChunk(stream: number, bytes: Buffer) {
    const entry = this.incoming.get(stream)
    if (!entry) {
      const list = this.early.get(stream) ?? []
      if (list.length < 80) list.push(Buffer.from(bytes))
      this.early.set(stream, list)
      // Forget chunks nobody claims.
      if (list.length === 1) setTimeout(() => this.early.delete(stream), 10_000)
      return
    }
    entry.received += bytes.length
    entry.hash?.update(bytes)
    entry.sink.data(bytes)
    if (entry.received - entry.ackedAt >= entry.ackEvery) {
      entry.ackedAt = entry.received
      this.send({ t: 'stream.ack', stream, bytes: entry.received })
    }
    if (entry.quietAck) this.ackWhenQuiet(stream, entry)
  }

  /**
   * What came since the last ack is acked once the stream has been quiet for
   * [QUIET_ACK_MS], when it is [QUIET_ACK_MIN_BYTES] or more; less waits until
   * its first byte has waited [LAZY_ACK_MS], or for the next ack.
   */
  private ackWhenQuiet(stream: number, entry: Incoming) {
    clearTimeout(entry.quiet)
    entry.quiet = undefined
    const waiting = entry.received - entry.ackedAt
    if (waiting === 0) {
      entry.waitingSince = undefined
      return
    }
    const now = Date.now()
    entry.waitingSince ??= now
    const delay = waiting >= QUIET_ACK_MIN_BYTES ? QUIET_ACK_MS : Math.max(QUIET_ACK_MS, entry.waitingSince + LAZY_ACK_MS - now)
    entry.quiet = setTimeout(() => {
      entry.quiet = undefined
      if (this.closed || this.incoming.get(stream) !== entry || entry.received === entry.ackedAt) return
      entry.ackedAt = entry.received
      entry.waitingSince = undefined
      this.send({ t: 'stream.ack', stream, bytes: entry.received })
    }, delay)
  }

  /** Unknown message types are ignored, logged once each. */
  logUnknown(t: string) {
    if (this.unknownLogged.has(t)) return
    this.unknownLogged.add(t)
    console.log(`[peer] ignoring unknown message ${t}`)
  }

  private handleClose(error?: Error) {
    if (this.closed) return
    this.closed = true
    clearInterval(this.pingTimer)
    if (this.suspectTimer) clearTimeout(this.suspectTimer)
    for (const pending of this.pending.values()) {
      clearTimeout(pending.timer)
      pending.reject(new PeerError('failed', 'Phone disconnected'))
    }
    this.pending.clear()
    for (const entry of this.incoming.values()) {
      clearTimeout(entry.quiet)
      entry.sink.end(false)
    }
    this.incoming.clear()
    for (const state of this.outgoing.values()) {
      state.cancelled = true
      state.wake?.()
    }
    this.onClose(error)
  }
}
