import { afterEach, describe, expect, test } from 'bun:test'
import { createServer, connect, type Server } from 'node:net'
import { AckWindow, FINE_ACK, FINE_ACK_EVERY, MAX_WINDOW, MIN_WINDOW, START_WINDOW } from '../src/core/ackwindow'
import { initiate, respond } from '../src/core/channel'
import { generateKeyPair } from '../src/core/noise'
import { KIND_JSON, LIVE_ACK_EVERY, MAX_QUEUED_STREAM_BYTES, MAX_STREAM_CHUNK, Peer } from '../src/core/peer'

/**
 * A file over a simulated link, as Peer.sendStream sends it: chunks while no
 * more than the window waits, acked every 64 KB once they arrive.
 */
class Link {
  t = 0
  readonly window = new AckWindow(() => this.t)
  received = 0
  private sent = 0
  private acked = 0
  private ackedAt = 0
  private linkFree = 0
  private readonly arrivals: { at: number; end: number }[] = []
  private readonly acks: { at: number; bytes: number }[] = []

  /** [ms] of a link of [rate] bytes per ms and [rttMs]; returns the bytes that arrived meanwhile. */
  run(rate: number, rttMs: number, ms: number, live = false): number {
    const from = this.received
    for (const end = this.t + ms; this.t < end; this.t += 0.25) {
      while (this.acks.length && this.acks[0].at <= this.t) {
        this.acked = this.acks.shift()!.bytes
        this.window.onAck(this.acked)
      }
      while (this.sent - this.acked <= this.window.limit(live)) {
        this.linkFree = Math.max(this.linkFree, this.t) + MAX_STREAM_CHUNK / rate
        this.sent += MAX_STREAM_CHUNK
        this.arrivals.push({ at: this.linkFree + rttMs / 2, end: this.sent })
        this.window.onSent(this.sent)
      }
      while (this.arrivals.length && this.arrivals[0].at <= this.t) {
        this.received = this.arrivals.shift()!.end
        if (this.received - this.ackedAt >= FINE_ACK_EVERY) {
          this.ackedAt = this.received
          this.acks.push({ at: this.t + rttMs / 2, bytes: this.received })
        }
      }
    }
    return this.received - from
  }
}

describe('ack window', () => {
  test('starts at the start window, before any ack', () => {
    const window = new AckWindow(() => 0)
    expect(window.limit()).toBe(START_WINDOW)
    window.onSent(60_000)
    expect(window.limit()).toBe(START_WINDOW)
  })

  test('grows on a fast link and keeps it full', () => {
    // 100 MB/s, 10 ms: two round trips of it are over 2 MB.
    const link = new Link()
    const received = link.run(100_000, 10, 3_000)
    expect(link.window.limit()).toBeGreaterThan(2 * 1024 * 1024)
    expect(link.window.limit()).toBeLessThanOrEqual(MAX_WINDOW)
    expect(received / 3_000).toBeGreaterThan(0.9 * 100_000)
  })

  test('never goes past 4 MB', () => {
    const link = new Link()
    link.run(1_000_000, 20, 2_000)
    expect(link.window.limit()).toBe(MAX_WINDOW)
  })

  test('stays small on a slow link', () => {
    // 2 Mbit/s, 100 ms: a 60 KB chunk alone takes 240 ms, so the window ends near the floor, not at 4 MB.
    const link = new Link()
    const received = link.run(250, 100, 20_000)
    expect(link.window.limit()).toBeLessThan(400 * 1024)
    expect(link.window.limit()).toBeGreaterThanOrEqual(MIN_WINDOW)
    expect(received / 20_000).toBeGreaterThan(0.9 * 250)
  })

  test('about two round trips of a Tailscale-like link', () => {
    // 20 Mbit/s, 90 ms.
    const link = new Link()
    const received = link.run(2_500, 90, 10_000)
    expect(link.window.limit()).toBeGreaterThan(500 * 1024)
    expect(link.window.limit()).toBeLessThan(900 * 1024)
    expect(received / 10_000).toBeGreaterThan(0.9 * 2_500)
  })

  test('keeps half as much in flight while something live waits', () => {
    const link = new Link()
    link.run(2_500, 90, 10_000)
    expect(link.window.limit(true)).toBeLessThan(link.window.limit() * 0.6)
    expect(link.window.limit(true)).toBeGreaterThanOrEqual(MIN_WINDOW)
    // And the link still carries the file meanwhile.
    expect(link.run(2_500, 90, 5_000, true) / 5_000).toBeGreaterThan(0.6 * 2_500)
  })

  test('a slower stretch does not pull the window down', () => {
    const link = new Link()
    link.run(2_500, 90, 10_000)
    const before = link.window.limit()
    expect(link.run(500, 90, 5_000)).toBeGreaterThan(0.9 * 500 * 5_000)
    expect(link.window.limit()).toBe(before)
  })

  test('ignores acks that repeat or go back', () => {
    let t = 0
    const window = new AckWindow(() => t)
    window.onSent(60_000)
    window.onSent(120_000)
    t = 50
    window.onAck(120_000)
    const rtt = window.minRtt
    t = 60
    window.onAck(120_000)
    window.onAck(60_000)
    expect(window.minRtt).toBe(rtt)
  })
})

describe('fineAck over a real socket', () => {
  let server: Server | null = null
  afterEach(() => server?.close())

  async function waitFor(ready: () => boolean, ms = 3000) {
    const until = Date.now() + ms
    while (!ready() && Date.now() < until) await Bun.sleep(5)
  }

  /** A connected pair whose hellos list [desktopFeatures] and [phoneFeatures]. */
  async function pair(desktopFeatures: string[], phoneFeatures: string[]) {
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
    const desktop = new Peer(channel, 'desktop')
    const phone = await phoneSide
    desktop.send({ t: 'hello', features: desktopFeatures })
    phone.send({ t: 'hello', features: phoneFeatures })
    await waitFor(() => desktop.remoteFeatures.size === phoneFeatures.length && phone.remoteFeatures.size === desktopFeatures.length)
    return { desktop, phone }
  }

  /** The stream.ack totals [peer] sends, by stream. */
  function watchAcks(peer: Peer) {
    const acks = new Map<number, number[]>()
    const send = peer.channel.send.bind(peer.channel)
    peer.channel.send = (plaintext: Buffer) => {
      if (plaintext[0] === KIND_JSON) {
        const message = JSON.parse(plaintext.subarray(1).toString())
        if (message.t === 'stream.ack') acks.set(message.stream, [...(acks.get(message.stream) ?? []), message.bytes])
      }
      send(plaintext)
    }
    return acks
  }

  test('a file is acked every 64 KB when the sender lists fineAck', async () => {
    const { desktop, phone } = await pair([FINE_ACK], [FINE_ACK])
    const acks = watchAcks(desktop)
    const file = phone.allocStream()
    const live = phone.allocStream()
    let got = 0
    desktop.acceptStream(file, { data: (c) => (got += c.length), end: () => {} })
    // A file acked often for fineAck is not live: files going out keep their usual room.
    expect(desktop.streamRoom()).toBe(MAX_QUEUED_STREAM_BYTES)
    desktop.acceptStream(live, { data: (c) => (got += c.length), end: () => {} }, { ackEvery: LIVE_ACK_EVERY })
    for (let i = 0; i < 10; i++) {
      phone.sendRawChunk(file, Buffer.alloc(20_000, i))
      phone.sendRawChunk(live, Buffer.alloc(20_000, i))
    }
    await waitFor(() => got >= 400_000 && (acks.get(live)?.length ?? 0) >= 5)
    await Bun.sleep(80)
    // The last 40 KB wait for the next step: no quiet ack for a file.
    expect(acks.get(file)).toEqual([80_000, 160_000])
    // Live video keeps its own step.
    expect(acks.get(live)).toEqual([40_000, 80_000, 120_000, 160_000, 200_000])
    desktop.close()
  })

  test('without fineAck a file is acked every megabyte, as before', async () => {
    const { desktop, phone } = await pair([FINE_ACK], [])
    const acks = watchAcks(desktop)
    const file = phone.allocStream()
    let got = 0
    desktop.acceptStream(file, { data: (c) => (got += c.length), end: () => {} })
    for (let i = 0; i < 20; i++) phone.sendRawChunk(file, Buffer.alloc(60_000, i))
    await waitFor(() => got >= 1_200_000)
    await Bun.sleep(80)
    expect(acks.get(file)).toEqual([1_080_000])
    desktop.close()
  })

  /** Bytes [desktop] sends of a file the phone never acks, once it stops. */
  async function sentWithoutAcks(desktop: Peer) {
    let sent = 0
    const stream = desktop.allocStream()
    const block = Buffer.alloc(256 * 1024)
    void desktop.sendStream(stream, (function* () {
      for (let i = 0; i < 40; i++) yield block
    })(), (n) => (sent = n))
    let last = -1
    while (sent !== last) {
      last = sent
      await Bun.sleep(150)
    }
    desktop.cancelOutgoing(stream)
    return sent
  }

  test('a file to a side that lists fineAck stops at the start window without acks', async () => {
    const { desktop } = await pair([FINE_ACK], [FINE_ACK])
    const sent = await sentWithoutAcks(desktop)
    expect(sent).toBeGreaterThanOrEqual(START_WINDOW)
    expect(sent).toBeLessThanOrEqual(START_WINDOW + 256 * 1024)
    desktop.close()
  })

  test('a file to a side without fineAck still goes 4 MB ahead', async () => {
    const { desktop } = await pair([FINE_ACK], [])
    const sent = await sentWithoutAcks(desktop)
    expect(sent).toBeGreaterThanOrEqual(4 * 1024 * 1024)
    desktop.close()
  })
})
