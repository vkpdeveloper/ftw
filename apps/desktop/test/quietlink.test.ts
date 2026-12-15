import { expect, jest, test } from 'bun:test'
import { FINE_ACK } from '../src/core/ackwindow'
import type { SecureChannel } from '../src/core/channel'
import {
  encodeJson,
  encodeStreamChunks,
  IDLE_GRACE_MS,
  IDLE_SCREEN_OFF_PING_EVERY_MS,
  LAZY_ACK_MS,
  LIVE_ACK_EVERY,
  PING_EVERY_MS,
  Peer,
  QUIET_ACK_MIN_BYTES,
  QUIET_ACK_MS,
  SILENCE_LIMIT_MS,
  SLOW_PING,
  SUSPECT_GAPS,
  SUSPECT_MS,
  WATCH_PING_EVERY_MS,
  WATCH_SILENCE_LIMIT_MS,
  type Wire,
} from '../src/core/peer'
import { FEATURES } from '../src/shared/protocol'

/** A channel that keeps what the peer sends, and lets the test speak as the phone. */
function fakeChannel() {
  const sent: Wire[] = []
  const channel = {
    onMessage: (_plaintext: Buffer) => {},
    onClose: (_error?: Error) => {},
    closed: false,
    send(plaintext: Buffer) {
      if (plaintext[0] === 0x01) sent.push(JSON.parse(plaintext.subarray(1).toString('utf8')))
    },
    close(error?: Error) {
      if (channel.closed) return
      channel.closed = true
      channel.onClose(error)
    },
    pendingBytes: 0,
  }
  const hear = (message: Wire) => channel.onMessage(encodeJson(message)[0])
  const chunk = (stream: number, bytes: number) => {
    for (const plain of encodeStreamChunks(stream, Buffer.alloc(bytes))) channel.onMessage(plain)
  }
  return { channel, sent, hear, chunk }
}

function withFakeTimers(body: () => void) {
  jest.useFakeTimers()
  try {
    body()
  } finally {
    jest.useRealTimers()
  }
}

/** A desktop peer whose phone said hello with [features] and answered a ping at once, saying its screen is off when [screenOff]. */
function connected(features: string[], screenOff = false) {
  const fake = fakeChannel()
  const peer = new Peer(fake.channel as unknown as SecureChannel, 'desktop')
  fake.hear({ t: 'hello', v: 1, features })
  fake.hear(features.includes(SLOW_PING) ? { t: 'pong', screenOff } : { t: 'pong' })
  fake.sent.length = 0
  return { peer, ...fake }
}

const pings = (sent: Wire[]) => sent.filter((m) => m.t === 'ping').length
const acks = (sent: Wire[]) => sent.filter((m) => m.t === 'stream.ack').map((m) => m.bytes)

test('both sides name slowPing in their hello', () => {
  expect(FEATURES).toContain(SLOW_PING)
})

test('a phone in use is watched closely; with its screen off, an idle one is pinged every two minutes', () =>
  withFakeTimers(() => {
    const { peer, sent, hear } = connected([SLOW_PING])
    expect(peer.cadence()).toEqual({ every: WATCH_PING_EVERY_MS, limit: WATCH_SILENCE_LIMIT_MS })
    jest.advanceTimersByTime(WATCH_PING_EVERY_MS)
    expect(pings(sent)).toBe(1)
    hear({ t: 'pong', screenOff: true })
    expect(peer.cadence()).toEqual({ every: IDLE_SCREEN_OFF_PING_EVERY_MS, limit: IDLE_SCREEN_OFF_PING_EVERY_MS + IDLE_GRACE_MS })
    jest.advanceTimersByTime(IDLE_SCREEN_OFF_PING_EVERY_MS - 5_000)
    expect(pings(sent)).toBe(1)
    jest.advanceTimersByTime(5_000)
    expect(pings(sent)).toBe(2)
    // The screen turned on: the phone says so unasked, and the close watch is back.
    hear({ t: 'pong', screenOff: false })
    jest.advanceTimersByTime(WATCH_PING_EVERY_MS + 250)
    expect(pings(sent)).toBe(3)
    expect(peer.closed).toBe(false)
    peer.close()
  }))

test('a closely watched link that leaves a ping unanswered turns suspect within a second, and clears once the phone answers', () =>
  withFakeTimers(() => {
    const { peer, sent, hear } = connected([SLOW_PING])
    const quiet: boolean[] = []
    peer.onQuiet = (q) => void quiet.push(q)
    jest.advanceTimersByTime(WATCH_PING_EVERY_MS)
    expect(pings(sent)).toBe(1)
    jest.advanceTimersByTime(SUSPECT_MS - 1)
    expect(quiet).toEqual([])
    jest.advanceTimersByTime(1)
    expect(quiet).toEqual([true])
    expect(peer.quiet).toBe(true)
    // More pings go meanwhile, and none of them makes it suspect twice.
    jest.advanceTimersByTime(2_000)
    expect(quiet).toEqual([true])
    hear({ t: 'pong', screenOff: false })
    expect(quiet).toEqual([true, false])
    expect(peer.quiet).toBe(false)
    // Still dropped if it never answers.
    jest.advanceTimersByTime(WATCH_SILENCE_LIMIT_MS + 500)
    expect(peer.closed).toBe(true)
  }))

test('a probe pings at once, and even an idle link turns suspect within a second', () =>
  withFakeTimers(() => {
    const { peer, sent } = connected([SLOW_PING], true)
    const quiet: boolean[] = []
    peer.onQuiet = (q) => void quiet.push(q)
    peer.probe()
    expect(pings(sent)).toBe(1)
    jest.advanceTimersByTime(SUSPECT_MS)
    expect(quiet).toEqual([true])
    expect(peer.closed).toBe(false)
    peer.close()
  }))

test('the ping a hello brings is timed: a route that answers it in a second is not suspected after 750 ms', () =>
  withFakeTimers(() => {
    const fake = fakeChannel()
    const peer = new Peer(fake.channel as unknown as SecureChannel, 'desktop')
    const quiet: boolean[] = []
    peer.onQuiet = (q) => void quiet.push(q)
    fake.hear({ t: 'hello', v: 1, features: [SLOW_PING] })
    jest.advanceTimersByTime(1_000)
    fake.hear({ t: 'pong', screenOff: false })
    jest.advanceTimersByTime(WATCH_PING_EVERY_MS + 2_000)
    expect(quiet).toEqual([])
    jest.advanceTimersByTime(1_500)
    expect(quiet).toEqual([true])
    peer.close()
  }))

test('a phone without slowPing is never suspected, only dropped at its silence limit', () =>
  withFakeTimers(() => {
    const { peer } = connected([])
    const quiet: boolean[] = []
    peer.onQuiet = (q) => void quiet.push(q)
    peer.probe()
    jest.advanceTimersByTime(PING_EVERY_MS + 5_000)
    expect(quiet).toEqual([])
    expect(peer.closed).toBe(false)
    peer.close()
  }))

test('an idle phone that stops answering is dropped once its grace runs out', () =>
  withFakeTimers(() => {
    const { peer } = connected([SLOW_PING], true)
    jest.advanceTimersByTime(IDLE_SCREEN_OFF_PING_EVERY_MS + IDLE_GRACE_MS - 5_000)
    expect(peer.closed).toBe(false)
    jest.advanceTimersByTime(10_000)
    expect(peer.closed).toBe(true)
  }))

test('a phone without slowPing keeps the 10 s pings its 60 s limit needs', () =>
  withFakeTimers(() => {
    const { peer, sent } = connected([])
    expect(peer.cadence()).toEqual({ every: PING_EVERY_MS, limit: SILENCE_LIMIT_MS })
    jest.advanceTimersByTime(PING_EVERY_MS)
    expect(pings(sent)).toBe(1)
    peer.close()
  }))

test('a request after a quiet while is watched as before, without dropping the link for the quiet', () =>
  withFakeTimers(() => {
    const { peer, sent, hear } = connected([SLOW_PING], true)
    jest.advanceTimersByTime(IDLE_SCREEN_OFF_PING_EVERY_MS - 5_000)
    expect(pings(sent)).toBe(0)
    const asked = peer.request('device.status').catch(() => null)
    expect(peer.cadence().every).toBe(PING_EVERY_MS)
    jest.advanceTimersByTime(5_000)
    // A ping goes with it, and the link stays up while the phone has time to answer.
    expect(pings(sent)).toBe(1)
    expect(peer.closed).toBe(false)
    const id = sent.find((m) => m.t === 'device.status')?.id
    hear({ t: 'ok', re: id })
    void asked
    expect(peer.cadence().every).toBe(IDLE_SCREEN_OFF_PING_EVERY_MS)
    peer.close()
  }))

test('a request to a phone that went away fails within seconds, not after the idle limit', () =>
  withFakeTimers(() => {
    const { peer } = connected([SLOW_PING], true)
    jest.advanceTimersByTime(IDLE_SCREEN_OFF_PING_EVERY_MS - 5_000)
    void peer.request('device.status').catch(() => null)
    jest.advanceTimersByTime(SILENCE_LIMIT_MS)
    expect(peer.closed).toBe(true)
  }))

test('requests that go unanswered do not keep renewing a quiet phone: the closer watch gives its fresh time once', () =>
  withFakeTimers(() => {
    const { peer } = connected([SLOW_PING], true)
    jest.advanceTimersByTime(IDLE_SCREEN_OFF_PING_EVERY_MS - 5_000)
    for (let i = 0; i < 10 && !peer.closed; i++) {
      void peer.request('device.status', {}, { timeoutMs: 7_000 }).catch(() => null)
      jest.advanceTimersByTime(20_000)
    }
    expect(peer.closed).toBe(true)
  }))

test('a stream keeps the usual watch to a phone whose screen is off, and the close one while it is on', () =>
  withFakeTimers(() => {
    const { peer, hear } = connected([SLOW_PING], true)
    peer.acceptStream(2, { data: () => {}, end: () => {} })
    expect(peer.cadence().every).toBe(PING_EVERY_MS)
    hear({ t: 'pong', screenOff: false })
    expect(peer.cadence().every).toBe(WATCH_PING_EVERY_MS)
    peer.close()
  }))

test('a file going out over a slow route is judged by its acks, not taken for a dead link; one whose acks stop is still found', () =>
  withFakeTimers(() => {
    const { peer, hear } = connected([SLOW_PING, FINE_ACK])
    const quiet: boolean[] = []
    peer.onQuiet = (q) => void quiet.push(q)
    void peer.sendStream(1, Array.from({ length: 100 }, () => Buffer.alloc(60_000)))
    // 64 KB acked every 4 s: 16 KB/s.
    for (let i = 1; i <= 10; i++) {
      jest.advanceTimersByTime(4_000)
      hear({ t: 'stream.ack', stream: 1, bytes: i * 64 * 1024 })
    }
    expect(quiet).toEqual([])
    jest.advanceTimersByTime(4_000 * SUSPECT_GAPS)
    expect(quiet).toEqual([])
    jest.advanceTimersByTime(1_000)
    expect(quiet).toEqual([true])
    expect(peer.closed).toBe(false)
    peer.close()
  }))

test('a file coming in slower than the close watch allows keeps its link', () =>
  withFakeTimers(() => {
    const { peer, chunk } = connected([SLOW_PING])
    const quiet: boolean[] = []
    peer.onQuiet = (q) => void quiet.push(q)
    peer.acceptStream(2, { data: () => {}, end: () => {} })
    for (let i = 0; i < 10; i++) {
      jest.advanceTimersByTime(8_000)
      chunk(2, 60_000)
    }
    expect(quiet).toEqual([])
    expect(peer.closed).toBe(false)
    peer.close()
  }))

test('while live frames come in, no ping goes but one every 10 s; a quiet live link still drops in 6 s', () =>
  withFakeTimers(() => {
    const { peer, sent, chunk } = connected([SLOW_PING], true)
    peer.acceptStream(2, { data: () => {}, end: () => {} }, { ackEvery: LIVE_ACK_EVERY })
    peer.live = true
    for (let i = 0; i < 50; i++) {
      jest.advanceTimersByTime(400)
      chunk(2, 300)
    }
    expect(pings(sent)).toBe(2)
    expect(peer.closed).toBe(false)
    sent.length = 0
    jest.advanceTimersByTime(WATCH_PING_EVERY_MS + 250)
    expect(pings(sent)).toBe(1)
    jest.advanceTimersByTime(WATCH_SILENCE_LIMIT_MS - WATCH_PING_EVERY_MS - 250)
    expect(peer.closed).toBe(false)
    jest.advanceTimersByTime(1_000)
    expect(peer.closed).toBe(true)
  }))

test('a still screen repeating small frames is acked every few seconds, not after each frame', () =>
  withFakeTimers(() => {
    const { peer, sent, chunk } = connected([])
    peer.acceptStream(2, { data: () => {}, end: () => {} }, { ackEvery: LIVE_ACK_EVERY })
    for (let i = 0; i < 10; i++) {
      chunk(2, 400)
      jest.advanceTimersByTime(1_000)
    }
    // Ten frames in ten seconds: two acks, each for all that came, not ten.
    expect(acks(sent)).toEqual([2_000, 4_000])
    expect(LAZY_ACK_MS).toBe(5_000)
    peer.close()
  }))

test('what a moving screen left waiting is acked as soon as it goes quiet', () =>
  withFakeTimers(() => {
    const { peer, sent, chunk } = connected([])
    peer.acceptStream(2, { data: () => {}, end: () => {} }, { ackEvery: LIVE_ACK_EVERY })
    chunk(2, 40_000)
    expect(acks(sent)).toEqual([40_000])
    chunk(2, QUIET_ACK_MIN_BYTES)
    jest.advanceTimersByTime(QUIET_ACK_MS)
    expect(acks(sent)).toEqual([40_000, 40_000 + QUIET_ACK_MIN_BYTES])
    peer.close()
  }))
