import { createHash, randomBytes } from 'node:crypto'
import { Duplex } from 'node:stream'
import WebSocket from 'ws'

/**
 * The relay route (docs/companion-protocol-relay.md): a WebSocket to the
 * relay, joined there to the phone's own in the pair's room, carrying the same
 * Noise-encrypted byte stream as a TCP connection. [RelaySocket] is that
 * WebSocket as a byte stream, so the handshake and everything after run on it
 * unchanged.
 */

export const RELAY_URL = 'https://calmos-relay.pages.dev'
/** The dial address that means "this phone's room on the relay". */
export const RELAY_HOST = 'relay'
/** Most bytes sent and not yet acked by the other side. */
export const RELAY_WINDOW = 4 << 20
/** An ack goes back once this much more has arrived since the last one. */
export const RELAY_ACK_EVERY = 128 << 10
/** Writes are joined into binary messages of at most this. */
const MAX_MESSAGE = 64 << 10
/** Close codes from the relay. */
export const PEER_LEFT = 4000
export const REPLACED = 4001

export type RelayRole = 'phone' | 'computer'

/** The pair's room: both sides work it out from the two static public keys they swapped when pairing. */
export function relayRoom(phonePublicKey: Buffer, computerPublicKey: Buffer): string {
  return createHash('sha256').update('calmos-relay-room-v1', 'ascii').update(phonePublicKey).update(computerPublicKey).digest().subarray(0, 16).toString('hex')
}

/** PKCE S256 (RFC 7636): a random verifier and its challenge, base64url(SHA-256(ASCII verifier)). */
export function pkce(verifier = randomBytes(32).toString('base64url')): { verifier: string; challenge: string } {
  return { verifier, challenge: createHash('sha256').update(verifier, 'ascii').digest('base64url') }
}

/** A token is refreshed once it has fewer than 10 days left ([expiresAt] in Unix ms). */
export function needsRefresh(expiresAt: number, now: number): boolean {
  return expiresAt - now < 10 * 24 * 60 * 60_000
}

/** The relay turned the connection away: 401 means the token is no good (sign in again). */
export class RelayRefused extends Error {
  constructor(readonly status: number) {
    super(status === 401 ? 'signed out of the relay' : `relay answered ${status}`)
  }
}

/**
 * A relay WebSocket after `peer`, as a byte stream like a TCP socket. Binary
 * messages in are the stream; text ones are the relay's or the phone's acks.
 * What waits for the other side's acks ([RELAY_WINDOW]) counts in
 * [writableLength], as a full TCP send buffer would, so what backs off on a
 * slow socket backs off here too.
 */
export class RelaySocket extends Duplex {
  readonly remoteAddress = RELAY_HOST
  /** How the WebSocket closed: 4000 the other side left, 4001 replaced, 1009 too big. */
  closeCode: number | null = null
  private received = 0
  private ackedReceived = 0
  private sent = 0
  private acked = 0
  private outbox: (Buffer | undefined)[] = []
  private outboxHead = 0
  private outboxBytes = 0
  /** Messages handed to the WebSocket whose bytes have not left yet. */
  private sending = 0
  private writeDone: ((error?: Error | null) => void) | null = null

  constructor(private readonly ws: WebSocket) {
    super({ allowHalfOpen: false })
    ws.on('message', (data, isBinary) => this.receive(data, isBinary))
    ws.on('close', (code) => {
      this.closeCode = code
      this.destroy()
    })
    ws.on('error', (error) => this.destroy(error))
  }

  private receive(data: WebSocket.RawData, isBinary: boolean) {
    const bytes = Buffer.isBuffer(data) ? data : Array.isArray(data) ? Buffer.concat(data) : Buffer.from(data)
    if (!isBinary) return this.heard(bytes.toString('utf8'))
    this.received += bytes.length
    if (this.received - this.ackedReceived >= RELAY_ACK_EVERY) {
      this.ackedReceived = this.received
      this.ws.send(JSON.stringify({ t: 'ack', n: this.received }))
    }
    this.push(bytes)
  }

  private heard(text: string) {
    let message: unknown
    try {
      message = JSON.parse(text)
    } catch {
      return
    }
    const { t, n } = (message ?? {}) as { t?: unknown; n?: unknown }
    if (t !== 'ack' || typeof n !== 'number' || n <= this.acked || n > this.sent) return
    this.acked = n
    this.pump()
  }

  override _read() {}

  override _write(chunk: Buffer, _encoding: BufferEncoding, done: (error?: Error | null) => void) {
    this.queue([chunk], done)
  }

  override _writev(chunks: { chunk: Buffer }[], done: (error?: Error | null) => void) {
    this.queue(
      chunks.map((c) => c.chunk),
      done,
    )
  }

  private queue(chunks: Buffer[], done: (error?: Error | null) => void) {
    for (const chunk of chunks) {
      this.outbox.push(chunk)
      this.outboxBytes += chunk.length
    }
    this.writeDone = done
    this.pump()
  }

  /** Sends what the window has room for, in messages of up to 64 KiB. */
  private pump() {
    while (this.outboxBytes > 0 && this.ws.readyState === WebSocket.OPEN) {
      const room = RELAY_WINDOW - (this.sent - this.acked)
      if (room <= 0) break
      const message = this.takeBytes(Math.min(MAX_MESSAGE, room, this.outboxBytes))
      this.sent += message.length
      this.sending++
      this.ws.send(message, { binary: true }, (error) => {
        this.sending--
        if (error) this.destroy(error)
        else this.settle()
      })
    }
    this.settle()
  }

  private takeBytes(size: number): Buffer {
    const parts: Buffer[] = []
    let left = size
    while (left > 0) {
      const head = this.outbox[this.outboxHead]!
      if (head.length <= left) {
        parts.push(head)
        this.outbox[this.outboxHead++] = undefined
        left -= head.length
      } else {
        parts.push(head.subarray(0, left))
        this.outbox[this.outboxHead] = head.subarray(left)
        left = 0
      }
    }
    this.outboxBytes -= size
    if (this.outboxHead === this.outbox.length) {
      this.outbox = []
      this.outboxHead = 0
    } else if (this.outboxHead >= 1024 && this.outboxHead * 2 >= this.outbox.length) {
      this.outbox = this.outbox.slice(this.outboxHead)
      this.outboxHead = 0
    }
    return parts.length === 1 ? parts[0]! : Buffer.concat(parts, size)
  }

  /** The write is done once all of it has left, like a TCP write leaving the send buffer. */
  private settle() {
    if (this.outboxBytes > 0 || this.sending > 0 || !this.writeDone) return
    const done = this.writeDone
    this.writeDone = null
    done()
  }

  override _final(done: (error?: Error | null) => void) {
    this.ws.close(1000)
    done()
  }

  override _destroy(error: Error | null, done: (error?: Error | null) => void) {
    if (this.ws.readyState === WebSocket.OPEN) this.ws.close(1000)
    else if (this.ws.readyState === WebSocket.CONNECTING) this.ws.terminate()
    done(error)
  }
}

export interface RelayAccess {
  /** The relay's base URL, `https://…`. */
  url: string
  token: string
}

export interface RelayOpen {
  room: string
  role: RelayRole
  /** How long the WebSocket may take to open. */
  openMs: number
  /** How long to wait in the room for the other side; omitted waits until it comes or the connection ends. */
  peerMs?: number
  /** WebSocket pings this often, and the connection counts as gone when no pong came back by the next one. */
  pingMs: number
  signal?: AbortSignal
  /**
   * The relay's `wait`, once: in the room, the other side not yet. [region]
   * is where the room is (undefined from a relay that does not say). Throwing
   * gives up on the room with that error.
   */
  onWait?: (region: string | undefined) => void
}

/**
 * Opens a connection in [RelayOpen.room] and waits there for the other side.
 * Resolves on `peer` with the connection as a [RelaySocket], ready for the
 * Noise handshake; rejects on a timeout, a refusal ([RelayRefused]), a close
 * or [RelayOpen.signal].
 */
export function openRelay(access: RelayAccess, open: RelayOpen): Promise<RelaySocket> {
  return new Promise((resolve, reject) => {
    if (open.signal?.aborted) return reject(new Error('cancelled'))
    const url = new URL('/v1/connect', access.url.replace(/^http/, 'ws'))
    url.searchParams.set('room', open.room)
    url.searchParams.set('role', open.role)
    const ws = new WebSocket(url, {
      headers: { authorization: `Bearer ${access.token}` },
      handshakeTimeout: open.openMs,
      perMessageDeflate: false,
    })
    let peerTimer: ReturnType<typeof setTimeout> | undefined
    let settled = false
    const cleanup = () => {
      settled = true
      clearTimeout(peerTimer)
      open.signal?.removeEventListener('abort', cancel)
      ws.off('message', onMessage)
      ws.off('close', onClose)
      ws.off('error', onError)
    }
    const fail = (error: Error) => {
      if (settled) return
      cleanup()
      ws.terminate()
      reject(error)
    }
    const cancel = () => fail(new Error('cancelled'))
    const onError = (error: Error) => fail(error)
    const onClose = (code: number) => fail(new Error(`relay closed ${code}`))
    let waited = false
    const onMessage = (data: WebSocket.RawData, isBinary: boolean) => {
      if (isBinary) return
      let message: { t?: unknown; region?: unknown }
      try {
        message = (JSON.parse(String(data)) ?? {}) as typeof message
      } catch {
        return
      }
      if (message.t === 'wait' && open.onWait && !waited) {
        waited = true
        try {
          open.onWait(typeof message.region === 'string' ? message.region : undefined)
        } catch (error) {
          fail(error instanceof Error ? error : new Error(String(error)))
        }
        return
      }
      if (message.t !== 'peer') return
      cleanup()
      resolve(new RelaySocket(ws))
    }
    open.signal?.addEventListener('abort', cancel, { once: true })
    // An aborted handshake still reports an error after [fail] let go: it must not go unheard.
    ws.on('error', () => {})
    ws.on('unexpected-response', (_request, response) => fail(new RelayRefused(response.statusCode ?? 0)))
    ws.on('message', onMessage)
    ws.on('close', onClose)
    ws.on('error', onError)
    ws.once('open', () => {
      keepAlive(ws, open.pingMs)
      if (open.peerMs !== undefined) peerTimer = setTimeout(() => fail(new Error('the phone is not in the room')), open.peerMs)
    })
  })
}

/** Pings [ws] every [everyMs] for as long as it is open; no pong by the next ping ends it. */
export function keepAlive(ws: WebSocket, everyMs: number) {
  let answered = true
  ws.on('pong', () => (answered = true))
  const timer = setInterval(() => {
    if (!answered) return ws.terminate()
    answered = false
    ws.ping()
  }, everyMs)
  ws.once('close', () => clearInterval(timer))
}
