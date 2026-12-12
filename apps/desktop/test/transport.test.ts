import { afterEach, describe, expect, test } from 'bun:test'
import { createHash, randomBytes } from 'node:crypto'
import { connect, createServer, type Server } from 'node:net'
import { initiate, respond, type SecureChannel } from '../src/core/channel'
import { encodeFrame } from '../src/core/framing'
import { CipherState, generateKeyPair } from '../src/core/noise'
import { KIND_JSON, KIND_STREAM, Peer, type Wire } from '../src/core/peer'

describe('framed encryption', () => {
  test('encryptFrame is the length prefix and the same ciphertext, frame after frame', () => {
    const key = randomBytes(32)
    const framed = new CipherState(key)
    const plain = new CipherState(key)
    const receiver = new CipherState(key)
    for (let n = 0; n < 1000; n++) {
      const message = randomBytes(n % 7 === 0 ? 60_005 : n * 13)
      const frame = framed.encryptFrame(message)
      expect(frame.equals(encodeFrame(plain.encryptWithAd(Buffer.alloc(0), message)))).toBe(true)
      expect(frame.readUInt16BE(0)).toBe(frame.length - 2)
      expect(receiver.decryptWithAd(Buffer.alloc(0), frame.subarray(2)).equals(message)).toBe(true)
    }
  })

  test('a frame decrypted out of order fails', () => {
    const key = randomBytes(32)
    const sender = new CipherState(key)
    const receiver = new CipherState(key)
    sender.encryptFrame(Buffer.from('first'))
    expect(() => receiver.decryptWithAd(Buffer.alloc(0), sender.encryptFrame(Buffer.from('second')).subarray(2))).toThrow()
  })

  test('a frame too long for the 2-byte length is refused', () => {
    expect(() => new CipherState(randomBytes(32)).encryptFrame(Buffer.alloc(65_520))).toThrow()
  })
})

/** A channel whose send buffer only empties when the test says so. */
class SlowChannel {
  sent: Buffer[] = []
  pending = 0
  private waiters: (() => void)[] = []
  onMessage: (plaintext: Buffer) => void = () => {}
  onClose: (error?: Error) => void = () => {}

  get pendingBytes() {
    return this.pending
  }

  send(plaintext: Buffer) {
    this.sent.push(plaintext)
    this.pending += plaintext.length + 18
  }

  waitForRoom(limit: number): Promise<void> {
    if (this.pending <= limit) return Promise.resolve()
    return new Promise((resolve) => this.waiters.push(resolve))
  }

  drain() {
    this.pending = 0
    const waiters = this.waiters
    this.waiters = []
    for (const wake of waiters) wake()
  }

  close(error?: Error) {
    this.drain()
    this.onClose(error)
  }
}

describe('stream back-pressure', () => {
  const settle = () => new Promise((resolve) => setTimeout(resolve, 10))
  const kinds = (channel: SlowChannel) => channel.sent.map((p) => (p[0] === KIND_JSON ? JSON.parse(p.subarray(1).toString()).t : 'chunk'))

  test('chunks wait for the socket to drain; JSON goes out at once', async () => {
    const channel = new SlowChannel()
    const peer = new Peer(channel as unknown as SecureChannel, 'desktop')
    const stream = peer.allocStream()
    const done = peer.sendStream(stream, [Buffer.alloc(2 * 1024 * 1024, 1)])
    await settle()
    const queued = channel.sent.length
    expect(queued).toBeGreaterThan(0)
    expect(channel.pending).toBeLessThan(512 * 1024 + 60_100)
    peer.send({ t: 'pong' })
    await settle()
    expect(kinds(channel).slice(queued)).toEqual(['pong'])
    while (channel.sent.filter((p) => p[0] === KIND_STREAM).length < 35) {
      channel.drain()
      await settle()
    }
    expect(await done).toBe(true)
    expect(kinds(channel).at(-1)).toBe('stream.end')
    expect(channel.sent.filter((p) => p[0] === KIND_STREAM).reduce((sum, p) => sum + p.length - 5, 0)).toBe(2 * 1024 * 1024)
    peer.close()
  })

  test('a cancel while waiting for room stops the stream', async () => {
    const channel = new SlowChannel()
    const peer = new Peer(channel as unknown as SecureChannel, 'desktop')
    const stream = peer.allocStream()
    const done = peer.sendStream(stream, [Buffer.alloc(2 * 1024 * 1024)])
    await settle()
    peer.cancelOutgoing(stream)
    channel.drain()
    expect(await done).toBe(false)
    peer.close()
  })

  test('closing while waiting for room ends the stream', async () => {
    const channel = new SlowChannel()
    const peer = new Peer(channel as unknown as SecureChannel, 'desktop')
    const done = peer.sendStream(peer.allocStream(), [Buffer.alloc(2 * 1024 * 1024)])
    await settle()
    peer.close()
    expect(await done).toBe(false)
  })
})

describe('streams and messages over a real socket', () => {
  let server: Server | null = null
  afterEach(() => server?.close())

  async function pair(): Promise<{ desktop: Peer; phone: Peer }> {
    const phoneSide = new Promise<Peer>((resolve, reject) => {
      server = createServer(async (socket) => {
        try {
          const { channel } = await respond(socket, generateKeyPair(), Buffer.from('{}'))
          resolve(new Peer(channel, 'phone'))
        } catch (error) {
          reject(error)
        }
      }).listen(0, '127.0.0.1')
    })
    await new Promise((r) => server!.once('listening', r))
    const socket = connect((server!.address() as { port: number }).port, '127.0.0.1')
    await new Promise((r) => socket.once('connect', r))
    const { channel } = await initiate(socket, generateKeyPair(), () => Buffer.from('{}'))
    return { desktop: new Peer(channel, 'desktop'), phone: await phoneSide }
  }

  test('two streams at once and messages in between all arrive whole', async () => {
    const { desktop, phone } = await pair()
    const files = [randomBytes(6 * 1024 * 1024), randomBytes(3 * 1024 * 1024 + 17)]
    const received = new Map<number, Buffer[]>()
    const events: Wire[] = []
    const ends: Promise<boolean>[] = []
    let offered = 0
    const allOffered = new Promise<void>((resolve) => {
      phone.onMessage = (m) => {
        if (m.t === 'file.offer') {
          const stream = m.stream as number
          received.set(stream, [])
          ends.push(new Promise((end) => phone.acceptStream(stream, { data: (c) => received.get(stream)!.push(Buffer.from(c)), end })))
          if (++offered === files.length) resolve()
        } else events.push(m)
      }
    })
    const streams = files.map((file) => {
      const stream = desktop.allocStream()
      desktop.send({ t: 'file.offer', stream, size: file.length })
      return stream
    })
    await allOffered
    const blocks = (file: Buffer) =>
      (function* () {
        for (let i = 0; i < file.length; i += 200_000) yield file.subarray(i, i + 200_000)
      })()
    const sends = streams.map((stream, i) => desktop.sendStream(stream, blocks(files[i])))
    for (let i = 0; i < 20; i++) desktop.send({ t: 'note', i })
    expect(await Promise.all(sends)).toEqual([true, true])
    expect(await Promise.all(ends)).toEqual([true, true])
    streams.forEach((stream, i) => {
      const got = Buffer.concat(received.get(stream)!)
      expect(createHash('sha256').update(got).digest('hex')).toBe(createHash('sha256').update(files[i]).digest('hex'))
    })
    expect(events.map((e) => e.i)).toEqual([...Array(20).keys()])
    desktop.close()
  })
})
