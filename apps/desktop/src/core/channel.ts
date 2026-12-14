import type { Duplex } from 'node:stream'
import { encodeFrame, FrameReader } from './framing'
import { Handshake, type HandshakeResult, type KeyPair, MAX_MESSAGE } from './noise'

export const PROLOGUE = Buffer.from('calmos-companion-v1', 'ascii')
const TAG = 16
export const MAX_PLAINTEXT = MAX_MESSAGE - TAG
const HANDSHAKE_TIMEOUT_MS = 10_000
/** waitForRoom checks again this often, in case a 'drain' never comes. */
const ROOM_POLL_MS = 100

/**
 * What a session runs over: a TCP socket, or a relay WebSocket made to look
 * like one (core/relay.ts RelaySocket). [writableLength] is what waits to be
 * sent, for back-pressure.
 */
export type ByteStream = Duplex & { readonly remoteAddress?: string }

/**
 * A byte stream that speaks length-prefixed frames. During the handshake
 * frames are pulled with [next]; afterwards they are pushed to [onFrame].
 */
class FramedSocket {
  private readonly reader = new FrameReader()
  private queue: Buffer[] = []
  private waiter: ((frame: Buffer | Error) => void) | null = null
  private failure: Error | null = null
  onFrame: ((frame: Buffer) => void) | null = null
  onClose: ((error?: Error) => void) | null = null

  constructor(readonly socket: ByteStream) {
    socket.on('data', (chunk: Buffer) => {
      for (const frame of this.reader.push(chunk)) this.deliver(frame)
    })
    socket.on('error', (error) => this.fail(error))
    socket.on('close', () => this.fail(new Error('connection closed')))
  }

  private deliver(frame: Buffer) {
    if (this.onFrame) return this.onFrame(frame)
    if (this.waiter) {
      const waiter = this.waiter
      this.waiter = null
      return waiter(frame)
    }
    this.queue.push(frame)
  }

  private fail(error: Error) {
    if (this.failure) return
    this.failure = error
    this.waiter?.(error)
    this.waiter = null
    this.onClose?.(error)
  }

  next(): Promise<Buffer> {
    const queued = this.queue.shift()
    if (queued) return Promise.resolve(queued)
    if (this.failure) return Promise.reject(this.failure)
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.waiter = null
        reject(new Error('handshake timed out'))
      }, HANDSHAKE_TIMEOUT_MS)
      this.waiter = (frame) => {
        clearTimeout(timer)
        if (frame instanceof Error) reject(frame)
        else resolve(frame)
      }
    })
  }

  write(message: Buffer) {
    this.socket.write(encodeFrame(message))
  }

  /** Switches to push mode, flushing frames that arrived early. */
  listen(onFrame: (frame: Buffer) => void) {
    this.onFrame = onFrame
    for (const frame of this.queue.splice(0)) onFrame(frame)
  }
}

/** Encrypted transport after a finished handshake. */
export class SecureChannel {
  onClose: (error?: Error) => void = () => {}
  private closed = false
  private roomWaiters: (() => void)[] = []
  private handler: (plaintext: Buffer) => void = () => {}
  /**
   * Messages that came before anyone listened: the other side's first message
   * can arrive in the same read as the end of the handshake. Handed out a
   * microtask after [onMessage] is set, so its owner can finish setting up.
   */
  private early: Buffer[] | null = []

  constructor(
    private readonly framed: FramedSocket,
    readonly result: HandshakeResult,
  ) {
    framed.onClose = (error) => this.handleClose(error)
    framed.socket.on('drain', () => this.wakeRoomWaiters())
    framed.listen((frame) => {
      let plaintext: Buffer
      try {
        plaintext = result.receive.decryptWithAd(Buffer.alloc(0), frame)
      } catch (error) {
        this.close(error instanceof Error ? error : new Error(String(error)))
        return
      }
      if (this.early) this.early.push(plaintext)
      else this.handler(plaintext)
    })
  }

  get onMessage(): (plaintext: Buffer) => void {
    return this.handler
  }

  set onMessage(handler: (plaintext: Buffer) => void) {
    this.handler = handler
    if (!this.early) return
    queueMicrotask(() => {
      const early = this.early
      this.early = null
      for (const plaintext of early ?? []) this.handler(plaintext)
    })
  }

  get remoteAddress(): string | undefined {
    return this.framed.socket.remoteAddress
  }

  send(plaintext: Buffer) {
    if (this.closed) return
    if (plaintext.length > MAX_PLAINTEXT) throw new Error('transport message too long')
    try {
      this.framed.socket.write(this.result.send.encryptFrame(plaintext))
    } catch (error) {
      // Nonce exhausted: close and let the reconnect loop start fresh.
      this.close(error instanceof Error ? error : new Error(String(error)))
    }
  }

  /** Bytes waiting in the socket's send buffer, for back-pressure on streams. */
  get pendingBytes(): number {
    return this.framed.socket.writableLength
  }

  /** Resolves once at most [limit] bytes wait in the socket's send buffer, or the channel closed. */
  waitForRoom(limit: number): Promise<void> {
    if (this.closed || this.pendingBytes <= limit) return Promise.resolve()
    return new Promise((resolve) => {
      const wake = () => {
        clearTimeout(timer)
        resolve()
      }
      const timer = setTimeout(() => {
        this.roomWaiters = this.roomWaiters.filter((waiter) => waiter !== wake)
        resolve()
      }, ROOM_POLL_MS)
      this.roomWaiters.push(wake)
    })
  }

  private wakeRoomWaiters() {
    const waiters = this.roomWaiters
    this.roomWaiters = []
    for (const wake of waiters) wake()
  }

  close(error?: Error) {
    if (this.closed) return
    this.framed.socket.destroy()
    this.handleClose(error)
  }

  private handleClose(error?: Error) {
    if (this.closed) return
    this.closed = true
    this.wakeRoomWaiters()
    this.onClose(error)
  }
}

export interface InitiatorResult {
  channel: SecureChannel
  /** The responder's msg 2 payload. */
  responderPayload: Buffer
}

/**
 * Runs XX as the initiator (the desktop). [finalPayload] sees the responder's
 * payload and static key before msg 3 is written, and may throw to abort.
 */
export async function initiate(
  socket: ByteStream,
  staticKey: KeyPair,
  finalPayload: (responderPayload: Buffer, remoteStatic: Buffer) => Buffer,
): Promise<InitiatorResult> {
  const framed = new FramedSocket(socket)
  try {
    const hs = new Handshake(true, staticKey, PROLOGUE)
    framed.write(hs.writeMessage(Buffer.alloc(0)))
    const responderPayload = hs.readMessage(await framed.next())
    const remoteStatic = hs.remoteStatic
    if (!remoteStatic) throw new Error('no remote key')
    framed.write(hs.writeMessage(finalPayload(responderPayload, remoteStatic)))
    return { channel: new SecureChannel(framed, hs.finish()), responderPayload }
  } catch (error) {
    socket.destroy()
    throw error
  }
}

export interface ResponderResult {
  channel: SecureChannel
  /** The initiator's msg 3 payload. */
  initiatorPayload: Buffer
}

/** Runs XX as the responder (the phone, or the fake phone). */
export async function respond(socket: ByteStream, staticKey: KeyPair, payload: Buffer): Promise<ResponderResult> {
  const framed = new FramedSocket(socket)
  try {
    const hs = new Handshake(false, staticKey, PROLOGUE)
    hs.readMessage(await framed.next())
    framed.write(hs.writeMessage(payload))
    const initiatorPayload = hs.readMessage(await framed.next())
    return { channel: new SecureChannel(framed, hs.finish()), initiatorPayload }
  } catch (error) {
    socket.destroy()
    throw error
  }
}
