// The link benchmark: the computer's and a phone's link code (core/channel.ts
// and core/peer.ts, the real Noise handshake and framing) talking through the
// simulated networks in netsim.ts, one kind of data at a time.
//
//   bun bench/net-bench.ts [--profiles loopback,wifi,tailscale] [--quick] [--json out.json] [--old] [--coarse-acks]
//
// --old leaves `same` and `zjson` out of both hellos, so the link runs as it
// did before them. --coarse-acks leaves out `fineAck`: acks every 1 MB and
// 4 MB in flight, as before it.
//
// The phone side is the same TypeScript link code the fake phone uses, not the
// Android app: replies come back at once, so the numbers are the link's own.
// Sample data has the shape and size of a real phone's (see fixtures below).
import { connect, createServer, type AddressInfo, type Server, type Socket } from 'node:net'
import { writeFileSync } from 'node:fs'
import { initiate, respond } from '../src/core/channel'
import { ReplyCache, SAME, ZJSON } from '../src/core/lean'
import { FINE_ACK } from '../src/core/ackwindow'
import { generateKeyPair, type KeyPair } from '../src/core/noise'
import { LIVE_ACK_EVERY, Peer, type Wire } from '../src/core/peer'
import { nearHost, raceHosts, timingFor } from '../src/main/link'
import { afterBurst } from '../src/shared/startup'
import { PROFILES, startProxy, type LinkProfile, type Proxy } from './netsim'

const args = process.argv.slice(2)
const option = (name: string, fallback: string) => {
  const i = args.indexOf(`--${name}`)
  return i >= 0 && args[i + 1] ? args[i + 1] : fallback
}
const QUICK = args.includes('--quick')
const PROFILE_NAMES = option('profiles', 'loopback,wifi,tailscale').split(',')
const JSON_OUT = option('json', '')
/** --old: both sides leave out `same` and `zjson`, as before they existed. */
const LEAN = !args.includes('--old')
/** --coarse-acks: both sides leave out `fineAck`. */
const FINE = !args.includes('--coarse-acks')
const LINK_FEATURES = [...(LEAN ? [SAME, ZJSON] : []), ...(FINE ? [FINE_ACK] : [])]

const LOOPBACK: LinkProfile = { name: 'loopback', rttMs: 0, mbps: 20_000, loss: 0, bufferBytes: 8 * 1024 * 1024 }

// ---- sample data, shaped like a real phone's ------------------------------

function rng(seed: number) {
  let a = seed >>> 0
  return () => {
    a = (a + 0x6d2b79f5) >>> 0
    let t = a
    t = Math.imul(t ^ (t >>> 15), t | 1)
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61)
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296
  }
}
const r = rng(42)
const pick = <T>(list: readonly T[]) => list[Math.floor(r() * list.length)]
const FIRST = ['Aarav', 'Vivaan', 'Aditya', 'Ananya', 'Diya', 'Isha', 'Kabir', 'Meera', 'Rohan', 'Saanvi', 'Arjun', 'Priya', 'Rahul', 'Neha', 'Vikram', 'Pooja', 'Karan', 'Sneha', 'Amit', 'Riya']
const LAST = ['Sharma', 'Verma', 'Gupta', 'Iyer', 'Reddy', 'Nair', 'Patel', 'Singh', 'Mehta', 'Rao', 'Kumar', 'Joshi']
const WORDS = 'ok see you at the office tomorrow call me when you are free the delivery is on the way your otp is please share the document meeting moved to friday thanks a lot happy birthday on my way running late payment received for order'.split(' ')
const sentence = (n: number) => Array.from({ length: n }, () => pick(WORDS)).join(' ')
const number = () => `+91 9${Math.floor(r() * 1e9).toString().padStart(9, '0')}`
const name = () => `${pick(FIRST)} ${pick(LAST)}`
const t0 = Date.UTC(2026, 11, 13)

const contacts = Array.from({ length: 600 }, (_, i) => ({ id: String(1000 + i), name: name(), numbers: [number()], starred: r() < 0.05 }))
const callLog = Array.from({ length: 200 }, (_, i) => {
  const c = r() < 0.7 ? pick(contacts) : null
  return { callId: String(90_000 - i), number: c?.numbers[0] ?? number(), ...(c ? { name: c.name } : {}), type: pick(['incoming', 'outgoing', 'missed'] as const), time: t0 - i * 3_600_000, duration: Math.floor(r() * 600_000) }
})
const threads = Array.from({ length: 60 }, (_, i) => {
  const c = pick(contacts)
  return { threadId: String(500 + i), address: c.numbers[0], name: c.name, snippet: sentence(12), time: t0 - i * 7_200_000, unread: r() < 0.1 }
})
const photos = Array.from({ length: 60 }, (_, i) => ({ id: String(30_000 + i), name: `IMG_20261213_${String(100_000 + i)}.jpg`, time: t0 - i * 600_000, width: 4080, height: 3072, size: 2_000_000 + Math.floor(r() * 3_000_000), mime: 'image/jpeg' }))
const PKGS = ['com.whatsapp', 'com.google.android.gm', 'com.spotify.music', 'in.swiggy.android', 'com.ubercab', 'org.telegram.messenger', 'com.google.android.youtube', 'com.slack', 'com.phonepe.app', 'net.one97.paytm', 'com.instagram.android', 'com.linkedin.android']
const apps = Array.from({ length: 140 }, (_, i) => ({ pkg: `${pick(PKGS)}.x${i}`, label: `${pick(WORDS)} ${pick(WORDS)}`.replace(/^./, (c) => c.toUpperCase()) }))
const notifs = Array.from({ length: 30 }, (_, i) => ({ key: `0|${pick(PKGS)}|${i}|null|10${i}`, pkg: pick(PKGS), appName: 'WhatsApp', title: name(), text: sentence(14), time: t0 - i * 60_000, canReply: true, actions: [{ id: 'a0', title: 'Reply' }, { id: 'a1', title: 'Mark as read' }], silent: false }))
const chats = Array.from({ length: 40 }, (_, i) => ({ id: `c${i}`, title: sentence(5), updated: t0 - i * 86_400_000 }))
const screentime = Array.from({ length: 7 }, (_, d) => ({ date: `2026-12-${String(13 - d).padStart(2, '0')}`, apps: Array.from({ length: 15 }, () => ({ pkg: pick(PKGS), label: pick(WORDS), minutes: Math.floor(r() * 90) })) }))
const syncItems = (n: number) => Array.from({ length: n }, (_, i) => ({ id: `s${i}`, title: sentence(6), done: r() < 0.3, updated: t0 - i * 1000 }))
/** A JPEG-like thumbnail: random bytes compress about as badly as JPEG does. */
const thumb = (seed: number) => {
  const g = rng(seed)
  return Buffer.from(Array.from({ length: 9_000 }, () => Math.floor(g() * 256))).toString('base64')
}

/** What the phone answers each request with. */
export const ANSWERS: Record<string, (m: Wire) => object> = {
  'device.status': () => ({ battery: 76, charging: false, ringer: 'normal', dnd: false, dndSync: true }),
  'deep.state': () => ({ active: false }),
  'notif.list': () => ({ items: notifs }),
  'sync.list': (m) => ({ items: syncItems(m.kind === 'notes' ? 30 : 15) }),
  'apps.list': () => ({ apps }),
  'chats.list': () => ({ chats }),
  'photos.recent': () => ({ photos }),
  'screentime.days': () => ({ days: screentime }),
  // As the phone does: the revision the computer holds gets `unchanged`.
  'contacts.list': (m) => (m.rev === 'r1' ? { rev: 'r1', unchanged: true } : { rev: 'r1', contacts }),
  'calllog.list': () => ({ calls: callLog }),
  'sms.threads': () => ({ threads }),
  'photos.thumb': (m) => ({ data: thumb(Number(m.photoId)) }),
}

// ---- a connected pair ------------------------------------------------------

interface Pair {
  desktop: Peer
  phone: Peer
  proxy: Proxy
  /** ms from the TCP dial to the phone's hello on the computer. */
  connectMs: number
  close(): Promise<void>
}

const now = () => performance.now()
const wait = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms))
const DESKTOP_KEY: KeyPair = generateKeyPair()
const PHONE_KEY: KeyPair = generateKeyPair()

interface PhoneSide {
  server: Server
  port: number
  /** The phone's end of the next connection. */
  next(): Promise<Peer>
}

async function phoneServer(): Promise<PhoneSide> {
  let waiting: ((peer: Peer) => void) | null = null
  const server = createServer(async (socket) => {
    socket.setNoDelay(true)
    try {
      const { channel } = await respond(socket, PHONE_KEY, Buffer.from(JSON.stringify({ name: 'Bench phone', platform: 'android' })))
      const peer = new Peer(channel, 'phone')
      peer.onMessage = (m) => answer(peer, m)
      peer.send({ t: 'hello', features: ['notifications', 'device', 'deep', 'sync', 'apps', 'chats', 'photos', 'screentime', 'contacts', 'calllog', 'sms', ...LINK_FEATURES] })
      waiting?.(peer)
      waiting = null
    } catch {
      // A dial the race dropped.
    }
  })
  await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve))
  return { server, port: (server.address() as AddressInfo).port, next: () => new Promise((resolve) => (waiting = resolve)) }
}

/** The bench phone's handler: canned answers, files, a screen. */
function answer(peer: Peer, m: Wire) {
  const id = typeof m.id === 'number' ? m.id : null
  if (m.t === 'bench.tap') return void (tapArrivals.get(peer)?.(m))
  if (m.t === 'bench.put') {
    const stream = Number(m.stream)
    peer.acceptStream(stream, { data: (c) => (received.set(peer, (received.get(peer) ?? 0) + c.length)), end: (ok) => (putEnds.get(stream)?.(ok), putEnds.delete(stream)) })
    return
  }
  if (id === null) return
  if (m.t === 'bench.get') {
    const stream = peer.allocStream()
    peer.reply(id, { stream })
    const total = Number(m.bytes)
    const block = Buffer.alloc(256 * 1024, 7)
    void peer.sendStream(stream, (function* () {
      for (let sent = 0; sent < total; sent += block.length) yield block.subarray(0, Math.min(block.length, total - sent))
    })())
    return
  }
  if (m.t === 'bench.screen') {
    const stream = peer.allocStream()
    peer.reply(id, { stream })
    startScreen(peer, stream, Number(m.kbps), Number(m.fps), Number(m.ms))
    return
  }
  const make = ANSWERS[m.t]
  if (!make) return peer.replyError(id, 'unsupported', m.t)
  peer.replyTo(m, make(m))
}

const tapArrivals = new WeakMap<Peer, (m: Wire) => void>()
const received = new WeakMap<Peer, number>()
const putEnds = new Map<number, (ok: boolean) => void>()

/**
 * A screen share as the phone sends it: frames at [fps], each one chunk,
 * stamped with when it was made. Like the phone, a frame is skipped while
 * more than 2 frames' worth wait unacknowledged (LiveVideoGate's idea).
 */
function startScreen(peer: Peer, stream: number, kbps: number, fps: number, ms: number) {
  const frameBytes = Math.round((kbps * 125) / fps)
  let sent = 0
  let acked = 0
  const dispatch = (peer as unknown as { dispatch: (m: Wire) => void }).dispatch.bind(peer)
  ;(peer as unknown as { dispatch: (m: Wire) => void }).dispatch = (m: Wire) => {
    if (m.t === 'stream.ack' && Number(m.stream) === stream && typeof m.bytes === 'number') acked = Math.max(acked, m.bytes)
    dispatch(m)
  }
  const started = now()
  const timer = setInterval(() => {
    if (now() - started > ms || peer.closed) {
      clearInterval(timer)
      peer.send({ t: 'stream.end', stream, sha256: '' })
      return
    }
    if (sent - acked > Math.max(4 * frameBytes, LIVE_ACK_EVERY * 2)) return
    const frame = Buffer.alloc(frameBytes)
    frame.writeDoubleLE(now(), 0)
    peer.sendRawChunk(stream, frame)
    sent += frameBytes
  }, 1000 / fps)
}

/** [replies]: the computer's kept lists for the phone, across its connections, as main/link.ts keeps them. */
async function openPair(phoneSide: PhoneSide, profile: LinkProfile, replies: ReplyCache): Promise<Pair> {
  const proxy = await startProxy(phoneSide.port, profile)
  const phoneReady = phoneSide.next()
  const start = now()
  const socket: Socket = await new Promise((resolve, reject) => {
    const s = connect(proxy.port, '127.0.0.1', () => resolve(s))
    s.setNoDelay(true)
    s.once('error', reject)
  })
  const { channel } = await initiate(socket, DESKTOP_KEY, () => Buffer.from(JSON.stringify({ name: 'Bench computer', platform: 'mac', mode: 'connect' })))
  const desktop = new Peer(channel, 'desktop')
  desktop.replies = replies
  const hello = new Promise<void>((resolve) => {
    desktop.onMessage = (m) => {
      if (m.t === 'hello') resolve()
    }
  })
  desktop.send({ t: 'hello', features: LINK_FEATURES })
  const [phone] = await Promise.all([phoneReady, hello])
  const connectMs = now() - start
  return {
    desktop,
    phone,
    proxy,
    connectMs,
    close: async () => {
      desktop.close()
      phone.close()
      await proxy.close()
    },
  }
}

// ---- measurements ----------------------------------------------------------

const pct = (values: number[], p: number) => {
  if (!values.length) return NaN
  const sorted = [...values].sort((a, b) => a - b)
  return sorted[Math.min(sorted.length - 1, Math.floor((p / 100) * sorted.length))]
}
const median = (v: number[]) => pct(v, 50)
const round = (n: number, d = 1) => Math.round(n * 10 ** d) / 10 ** d

type Row = { metric: string; value: number; unit: string; note?: string }

/** Every request the computer makes when a phone connects (main/index.ts onConnected), timed to the last answer. */
async function startup(pair: Pair, label = 'connect'): Promise<Row[]> {
  const { desktop, proxy } = pair
  const before = proxy.bytes()
  const start = now()
  const burst = [
    desktop.request('notif.list'),
    desktop.request('device.status'),
    desktop.request('deep.state'),
    ...['tasks', 'spends', 'habits', 'notes'].map((kind) => desktop.request('sync.list', { kind })),
  ]
  await afterBurst(burst)
  const burstMs = now() - start
  await Promise.all([
    desktop.request('apps.list'),
    desktop.request('chats.list'),
    desktop.request('photos.recent', { limit: 60 }),
    desktop.request('screentime.days', { days: 7 }),
    desktop.request('contacts.list'),
    desktop.request('calllog.list', { limit: 200 }),
    desktop.request('sms.threads', { limit: 60 }),
  ])
  const allMs = now() - start
  const after = proxy.bytes()
  return [
    { metric: `${label}: dial to hello (handshake)`, value: round(pair.connectMs), unit: 'ms' },
    { metric: `${label}: first requests answered`, value: round(burstMs), unit: 'ms' },
    { metric: `${label}: every list loaded`, value: round(allMs + pair.connectMs), unit: 'ms', note: 'dial to last list' },
    { metric: `${label}: bytes from the phone`, value: after.down - before.down, unit: 'B' },
  ]
}

/** A small request and its answer, one at a time. */
async function roundTrips(pair: Pair, n: number): Promise<Row[]> {
  const times: number[] = []
  for (let i = 0; i < n; i++) {
    const start = now()
    await pair.desktop.request('device.status')
    times.push(now() - start)
  }
  return [
    { metric: 'request round trip, median', value: round(median(times)), unit: 'ms' },
    { metric: 'request round trip, p95', value: round(pct(times, 95)), unit: 'ms' },
  ]
}

/** Each list asked again when nothing changed (as on a calllog.changed or sms.new, or reopening a page). */
async function lists(pair: Pair): Promise<Row[]> {
  const rows: Row[] = []
  const asks: [string, object, string][] = [
    ['calllog.list', { limit: 200 }, ''],
    ['sms.threads', { limit: 60 }, ''],
    ['photos.recent', { limit: 60 }, ''],
    ['apps.list', {}, ''],
    ['contacts.list', {}, ''],
    // As main/index.ts asks it: with the revision it holds.
    ['contacts.list', { rev: 'r1' }, ' with rev'],
    ['notif.list', {}, ''],
  ]
  for (const [t, params, label] of asks) {
    const first = await pair.desktop.request(t, params) // the first load
    const before = pair.proxy.bytes()
    const start = now()
    const again = await pair.desktop.request(t, params)
    const ms = now() - start
    const bytes = pair.proxy.bytes().down - before.down
    // `same` must hand back the whole list, as the first answer had it.
    const { re: _a, ...firstData } = first
    const { re: _b, ...againData } = again
    if (JSON.stringify(firstData) !== JSON.stringify(againData)) throw new Error(`${t} came back different`)
    rows.push({ metric: `${t}${label} again: bytes`, value: bytes, unit: 'B' }, { metric: `${t}${label} again: time`, value: round(ms), unit: 'ms' })
  }
  return rows
}

/** 60 photo thumbnails, asked all at once as the Photos page does. */
async function thumbnails(pair: Pair): Promise<Row[]> {
  const before = pair.proxy.bytes()
  const start = now()
  await Promise.all(photos.map((p) => pair.desktop.request('photos.thumb', { photoId: p.id })))
  return [
    { metric: '60 thumbnails: time', value: round(now() - start), unit: 'ms' },
    { metric: '60 thumbnails: bytes', value: pair.proxy.bytes().down - before.down, unit: 'B' },
  ]
}

/** Touch events at 60 a second for [ms], timed one way, with a file to the phone beside them when [loaded]. */
async function taps(pair: Pair, ms: number, label: string, loaded = false): Promise<Row[]> {
  const delays: number[] = []
  tapArrivals.set(pair.phone, (m) => delays.push(now() - Number(m.at)))
  const load = loaded ? fileBeside(pair) : null
  await wait(loaded ? 500 : 0)
  const end = now() + ms
  while (now() < end) {
    pair.desktop.send({ t: 'bench.tap', at: now(), x: 0.5, y: 0.5 })
    await wait(1000 / 60)
  }
  // Every tap sent must land before the file stops, or the slowest are missed.
  const sent = Math.round(ms / (1000 / 60))
  for (let i = 0; i < 100 && delays.length < sent * 0.95; i++) await wait(50)
  await load?.stop()
  tapArrivals.delete(pair.phone)
  return [
    { metric: `tap one way${label}, median`, value: round(median(delays)), unit: 'ms' },
    { metric: `tap one way${label}, p95`, value: round(pct(delays, 95)), unit: 'ms' },
  ]
}

/** A file from the computer to the phone; [stop] cancels it part way. */
async function put(pair: Pair, bytes: number, stop?: AbortSignal): Promise<number> {
  const stream = pair.desktop.allocStream()
  const done = new Promise<boolean>((resolve) => putEnds.set(stream, resolve))
  pair.desktop.send({ t: 'bench.put', stream })
  stop?.addEventListener('abort', () => pair.desktop.cancelOutgoing(stream))
  const block = Buffer.alloc(256 * 1024, 3)
  const start = now()
  const finished = await pair.desktop.sendStream(stream, (function* () {
    for (let sent = 0; sent < bytes; sent += block.length) yield block.subarray(0, Math.min(block.length, bytes - sent))
  })())
  if (finished) await done
  return now() - start
}

/** Waits until nothing has moved either way for a while, so one measurement's leftovers don't slow the next. */
async function quiet(pair: Pair) {
  let last = -1
  for (let i = 0; i < 200; i++) {
    const { up, down } = pair.proxy.bytes()
    if (up + down === last) return
    last = up + down
    await wait(400)
  }
}

/** A big file to the phone that runs until the measurement beside it is over. */
function fileBeside(pair: Pair): { stop: () => Promise<void> } {
  const abort = new AbortController()
  const running = put(pair, 1e9, abort.signal)
  return {
    stop: async () => {
      abort.abort()
      await running
      await quiet(pair)
    },
  }
}

/** A file from the phone to the computer. */
async function get(pair: Pair, bytes: number): Promise<number> {
  const start = now()
  const reply = await pair.desktop.request('bench.get', { bytes })
  await new Promise<void>((resolve) => pair.desktop.acceptStream(Number(reply.stream), { data: () => {}, end: () => resolve() }))
  return now() - start
}

async function files(pair: Pair, bytes: number): Promise<Row[]> {
  const up = await put(pair, bytes)
  const down = await get(pair, bytes)
  const mb = bytes / 1e6
  return [
    { metric: 'file to phone', value: round(mb / (up / 1000)), unit: 'MB/s' },
    { metric: 'file from phone', value: round(mb / (down / 1000)), unit: 'MB/s' },
  ]
}

/** A 4 Mbit/s, 30 fps screen share for [ms], frame by frame, with a file to the phone beside it when [loaded]. */
async function screen(pair: Pair, ms: number, label: string, loaded = false): Promise<Row[]> {
  const delays: number[] = []
  let frames = 0
  const load = loaded ? fileBeside(pair) : null
  if (loaded) await wait(500)
  const reply = await pair.desktop.request('bench.screen', { kbps: 4000, fps: 30, ms })
  await new Promise<void>((resolve) =>
    pair.desktop.acceptStream(
      Number(reply.stream),
      {
        data: (chunk) => {
          frames++
          delays.push(now() - chunk.readDoubleLE(0))
        },
        end: () => resolve(),
      },
      { ackEvery: LIVE_ACK_EVERY },
    ),
  )
  await load?.stop()
  return [
    { metric: `screen frame one way${label}, median`, value: round(median(delays)), unit: 'ms' },
    { metric: `screen frame one way${label}, p95`, value: round(pct(delays, 95)), unit: 'ms' },
    { metric: `screen frames shown${label}`, value: round((frames / ((ms / 1000) * 30)) * 100), unit: '%' },
  ]
}

/** Coming back on Tailscale away from home: the saved Wi-Fi address goes unanswered, Tailscale answers. */
async function awayDial(phoneSide: PhoneSide, profile: LinkProfile): Promise<Row[]> {
  const proxy = await startProxy(phoneSide.port, profile)
  const start = now()
  const won = await raceHosts<Socket, Peer>(
    ['192.168.1.23', '100.101.102.103'],
    {
      connect: (host, timeoutMs, signal) =>
        new Promise((resolve, reject) => {
          if (host.startsWith('192.')) {
            // No answer on a network the phone isn't on.
            const timer = setTimeout(() => reject(new Error('timed out')), timeoutMs)
            signal.addEventListener('abort', () => (clearTimeout(timer), reject(new Error('aborted'))))
            return
          }
          const s = connect(proxy.port, '127.0.0.1', () => resolve(s))
          s.setNoDelay(true)
          s.once('error', reject)
        }),
      handshake: async (socket, _host, claim) => {
        const ready = phoneSide.next()
        const { channel } = await initiate(socket, DESKTOP_KEY, () => {
          if (!claim()) throw new Error('lost the race')
          return Buffer.from(JSON.stringify({ name: 'Bench computer', platform: 'mac', mode: 'connect' }))
        })
        const peer = new Peer(channel, 'desktop')
        await ready
        return peer
      },
      destroy: (socket) => socket.destroy(),
    },
    // This computer is on another network (10.0.0.0/24), as the app's dial sees it.
    timingFor(['192.168.1.23', '100.101.102.103'], (host) => nearHost(host, [], ['10.0.0.5/24'], [])),
  )
  const ms = now() - start
  won.value.close()
  await proxy.close()
  return [{ metric: 'away from home: dial to connected', value: round(ms), unit: 'ms' }]
}

// ---- run -------------------------------------------------------------------

async function runProfile(phoneSide: PhoneSide, profile: LinkProfile): Promise<Row[]> {
  const rows: Row[] = []
  const fileBytes = QUICK ? 4e6 : profile.mbps < 50 ? 16e6 : 64e6
  const replies = new ReplyCache()
  const pair = await openPair(phoneSide, profile, replies)
  try {
    rows.push(...(await startup(pair)))
    rows.push(...(await roundTrips(pair, QUICK ? 10 : 40)))
    rows.push(...(await lists(pair)))
    rows.push(...(await thumbnails(pair)))
    rows.push(...(await taps(pair, QUICK ? 500 : 1500, ', idle')))
    rows.push(...(await taps(pair, QUICK ? 1000 : 3000, ' during a file to the phone', true)))
    rows.push(...(await files(pair, fileBytes)))
    rows.push(...(await screen(pair, QUICK ? 1500 : 4000, ', idle')))
    rows.push(...(await screen(pair, QUICK ? 1500 : 4000, ' during a file to the phone', true)))
  } finally {
    await pair.close()
  }
  // The phone comes back (a Wi-Fi drop, the computer woke): the same burst, with the lists from before kept.
  const again = await openPair(phoneSide, profile, replies)
  try {
    rows.push(...(await startup(again, 'reconnect')))
  } finally {
    await again.close()
  }
  if (profile.name !== 'loopback') rows.push(...(await awayDial(phoneSide, PROFILES.tailscale!)))
  return rows
}

const results: Record<string, Row[]> = {}
const phoneSide = await phoneServer()
for (const name of PROFILE_NAMES) {
  const profile = name === 'loopback' ? LOOPBACK : PROFILES[name]
  if (!profile) throw new Error(`unknown profile ${name}`)
  results[name] = await runProfile(phoneSide, profile)
  console.log(`\n## ${name}${profile.rttMs ? ` (${profile.rttMs} ms round trip, ${profile.mbps} Mbit/s, ${profile.loss * 100}% loss)` : ''}`)
  for (const row of results[name]) console.log(`${row.metric.padEnd(52)} ${String(row.value).padStart(10)} ${row.unit}`)
}
phoneSide.server.close()
if (JSON_OUT) writeFileSync(JSON_OUT, JSON.stringify(results, null, 2))
process.exit(0)
