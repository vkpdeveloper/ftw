import { afterEach, expect, jest, setSystemTime, test } from 'bun:test'
import { createServer, connect, type Server, type Socket } from 'node:net'
import { initiate, respond, type SecureChannel } from '../src/core/channel'
import { generateKeyPair } from '../src/core/noise'
import { encodeJson, WATCH_PING_EVERY_MS, WATCH_SILENCE_LIMIT_MS, PING_EVERY_MS, Peer, QUIET_LIMIT_MS, SILENCE_LIMIT_MS } from '../src/core/peer'
import { SETTLED_SWEEP_MS, sweepDue, type Discovery } from '../src/main/discovery'
import { PhoneLink, raceHosts, type RaceSteps, type RaceTiming } from '../src/main/link'
import type { PairedPhone } from '../src/main/store'

const timing: RaceTiming = { staggerMs: 30, tailnetAfterMs: 120, lanGraceMs: 150, lanConnectMs: 400, tailnetConnectMs: 400 }
const wait = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms))

/** Fake sockets: [plan] says per host how long the connect and the handshake take, or that they fail. */
function fakeSteps(plan: Record<string, { connect?: number; handshake?: number; fail?: 'connect' | 'handshake' }>) {
  const log = { started: [] as Array<{ host: string; at: number }>, destroyed: new Set<string>(), claimed: [] as string[] }
  const t0 = Date.now()
  const steps: RaceSteps<{ host: string }, string> = {
    connect: (host, _timeoutMs, signal) =>
      new Promise((resolve, reject) => {
        log.started.push({ host, at: Date.now() - t0 })
        const p = plan[host] ?? {}
        const timer = setTimeout(() => (p.fail === 'connect' ? reject(new Error('refused')) : resolve({ host })), p.connect ?? 0)
        signal.addEventListener('abort', () => {
          clearTimeout(timer)
          log.destroyed.add(host)
          reject(new Error('cancelled'))
        })
      }),
    handshake: (socket, host, claim) =>
      new Promise((resolve, reject) => {
        const p = plan[host] ?? {}
        setTimeout(() => {
          if (log.destroyed.has(host)) return reject(new Error('connection closed'))
          if (p.fail === 'handshake') return reject(new Error('a different phone answered'))
          if (!claim()) return reject(new Error('another address answered first'))
          log.claimed.push(host)
          resolve(`session over ${socket.host}`)
        }, p.handshake ?? 0)
      }),
    destroy: (socket) => log.destroyed.add(socket.host),
  }
  return { steps, log }
}

test('the first address to finish its handshake wins and every other try is dropped', async () => {
  const { steps, log } = fakeSteps({
    '192.168.1.20': { connect: 10, handshake: 200 },
    '192.168.1.21': { connect: 5, handshake: 60 },
    '192.168.1.22': { connect: 300 },
  })
  const won = await raceHosts(['192.168.1.20', '192.168.1.21', '192.168.1.22'], steps, timing)
  expect(won).toEqual({ value: 'session over 192.168.1.21', host: '192.168.1.21' })
  expect(log.claimed).toEqual(['192.168.1.21'])
  expect(log.destroyed.has('192.168.1.20')).toBe(true)
  expect(log.started.map((s) => s.host)).toContain('192.168.1.22')
  expect(log.destroyed.has('192.168.1.22')).toBe(true)
  expect(log.destroyed.has('192.168.1.21')).toBe(false)
  await wait(250)
  // The slower handshake never claims after losing.
  expect(log.claimed).toEqual(['192.168.1.21'])
})

test('addresses start staggered, and a failure starts the next one at once', async () => {
  const { steps, log } = fakeSteps({
    '192.168.1.20': { connect: 5, fail: 'connect' },
    '192.168.1.21': { connect: 1000 },
    '192.168.1.22': { connect: 5, handshake: 5 },
  })
  const slower = { ...timing, staggerMs: 300 }
  const won = await raceHosts(['192.168.1.20', '192.168.1.21', '192.168.1.22'], steps, slower)
  expect(won.host).toBe('192.168.1.22')
  const at = Object.fromEntries(log.started.map((s) => [s.host, s.at]))
  expect(at['192.168.1.21'] - at['192.168.1.20']).toBeLessThan(slower.staggerMs / 2)
  expect(at['192.168.1.22']).toBeGreaterThanOrEqual(slower.staggerMs - 5)
})

test('Wi-Fi wins over a faster Tailscale address: Tailscale waits its turn', async () => {
  const { steps, log } = fakeSteps({
    '192.168.1.20': { connect: 20, handshake: 60 },
    '100.101.2.3': { connect: 0, handshake: 0 },
  })
  const won = await raceHosts(['192.168.1.20', '100.101.2.3'], steps, timing)
  expect(won.host).toBe('192.168.1.20')
  expect(log.started.map((s) => s.host)).toEqual(['192.168.1.20'])
})

test('Tailscale holds off for a Wi-Fi address that answered and is still in its handshake', async () => {
  const { steps, log } = fakeSteps({
    '192.168.1.20': { connect: 10, handshake: timing.tailnetAfterMs + 20 },
    '100.101.2.3': { connect: 0, handshake: 0 },
  })
  const won = await raceHosts(['192.168.1.20', '100.101.2.3'], steps, timing)
  expect(won.host).toBe('192.168.1.20')
  expect(log.started.map((s) => s.host)).toEqual(['192.168.1.20'])
})

test('Tailscale starts after its head start when Wi-Fi does not answer, and right away once every Wi-Fi address failed', async () => {
  const silent = fakeSteps({ '192.168.1.20': { connect: 1000 }, '100.101.2.3': { connect: 5, handshake: 5 } })
  const won = await raceHosts(['192.168.1.20', '100.101.2.3'], silent.steps, timing)
  expect(won.host).toBe('100.101.2.3')
  const tailAt = silent.log.started.find((s) => s.host === '100.101.2.3')!.at
  expect(tailAt).toBeGreaterThanOrEqual(timing.tailnetAfterMs - 5)
  expect(silent.log.destroyed.has('192.168.1.20')).toBe(true)

  const refused = fakeSteps({ '192.168.1.20': { connect: 5, fail: 'connect' }, '100.101.2.3': { connect: 5, handshake: 5 } })
  await raceHosts(['192.168.1.20', '100.101.2.3'], refused.steps, timing)
  expect(refused.log.started.find((s) => s.host === '100.101.2.3')!.at).toBeLessThan(timing.tailnetAfterMs)
})

test('only Tailscale addresses dial at once', async () => {
  const { steps, log } = fakeSteps({ '100.101.2.3': { connect: 5, handshake: 5 } })
  await raceHosts(['100.101.2.3'], steps, timing)
  expect(log.started[0].at).toBeLessThan(timing.tailnetAfterMs)
})

test('a race where nothing answers, or the wrong phone does, fails', async () => {
  const { steps } = fakeSteps({ '192.168.1.20': { fail: 'connect' }, '100.101.2.3': { fail: 'handshake' } })
  await expect(raceHosts(['192.168.1.20', '100.101.2.3'], steps, timing)).rejects.toThrow()
  await expect(raceHosts([], steps, timing)).rejects.toThrow()
})

const servers: Server[] = []
afterEach(() => {
  for (const server of servers.splice(0)) server.close()
})

test('with the real handshake, the phone gets one session when two addresses answer at once', async () => {
  const phone = generateKeyPair()
  const desktop = generateKeyPair()
  const sessions: string[] = []
  const failed: string[] = []
  const listen = (name: string) =>
    new Promise<number>((resolve) => {
      const server = createServer((socket) => {
        respond(socket, phone, Buffer.from('{}')).then(
          () => sessions.push(name),
          () => failed.push(name),
        )
      })
      servers.push(server)
      server.listen(0, '127.0.0.1', () => resolve((server.address() as { port: number }).port))
    })
  const ports: Record<string, number> = { '192.168.1.20': await listen('192.168.1.20'), '192.168.1.21': await listen('192.168.1.21') }
  const steps: RaceSteps<Socket, SecureChannel> = {
    connect: (host) =>
      new Promise((resolve, reject) => {
        const socket = connect({ host: '127.0.0.1', port: ports[host] })
        socket.once('connect', () => resolve(socket))
        socket.once('error', reject)
      }),
    handshake: async (socket, _host, claim) => {
      const { channel } = await initiate(socket, desktop, () => {
        if (!claim()) throw new Error('another address answered first')
        return Buffer.from(JSON.stringify({ mode: 'connect' }))
      })
      return channel
    },
    destroy: (socket) => socket.destroy(),
  }
  const won = await raceHosts(['192.168.1.20', '192.168.1.21'], steps, { ...timing, staggerMs: 0 })
  await wait(200)
  expect(sessions).toEqual([won.host])
  expect(failed).toEqual(['192.168.1.20', '192.168.1.21'].filter((h) => h !== won.host))
  won.value.close()
})

function fakeDiscovery(state: { lan: Array<{ fingerprint?: string }>; tailnet: Array<{ dnsName: string; fingerprint?: string }> }) {
  return {
    lanPhones: () => state.lan.map((p) => ({ name: 'Pixel', fingerprint: p.fingerprint, addresses: ['192.168.1.20'], port: 47811 })),
    tailnetPhones: () => state.tailnet.map((p) => ({ name: 'pixel', dnsName: p.dnsName, ip: '100.101.2.3', fingerprint: p.fingerprint })),
    usbPhones: () => [],
  } as unknown as Discovery
}

test('a paired phone that turns up is dialed at once, once per appearance', () => {
  const state = { lan: [] as Array<{ fingerprint?: string }>, tailnet: [] as Array<{ dnsName: string; fingerprint?: string }> }
  const phone: PairedPhone = { id: 'abc', publicKey: '00', name: 'Pixel', platform: 'android', pairedAt: 0, lastSeen: 0, lastPath: null, addresses: [], tailscaleName: 'pixel.tail1234.ts.net' }
  const local = { key: generateKeyPair(), name: 'Mac', platform: 'macos' as const, version: '1', features: () => [] }
  const hooks = { onMessage() {}, onConnected() {}, onDisconnected() {}, onChange() {}, onUnpaired() {}, onPhoneUpdated() {} }
  const link = new PhoneLink(phone, local, fakeDiscovery(state), hooks)
  let kicks = 0
  link.kick = () => void kicks++

  link.discovered()
  expect(kicks).toBe(0)
  state.lan = [{ fingerprint: 'someone-else' }]
  link.discovered()
  expect(kicks).toBe(0)
  state.lan = [{ fingerprint: 'abc' }]
  link.discovered()
  expect(kicks).toBe(1)
  link.discovered()
  expect(kicks).toBe(1)
  state.lan = []
  link.discovered()
  state.tailnet = [{ dnsName: 'Pixel.tail1234.ts.net' }]
  link.discovered()
  expect(kicks).toBe(2)
})

test('the sweep slows to every few minutes once every paired phone is connected over Wi-Fi', () => {
  const now = 10 * SETTLED_SWEEP_MS
  const lanLink = { id: 'a', name: 'A', host: '192.168.1.20' }
  const base = { mdns: 0, swept: 1, lastSweepAt: now - 30_000, now }
  expect(sweepDue({ ...base, links: [] })).toBe(true)
  expect(sweepDue({ ...base, links: [lanLink] })).toBe(false)
  expect(sweepDue({ ...base, links: [lanLink], lastSweepAt: now - SETTLED_SWEEP_MS })).toBe(true)
  // A phone away, or on Tailscale where a Wi-Fi route may turn up: the usual 30 seconds.
  expect(sweepDue({ ...base, links: [lanLink, { id: 'b', name: 'B', host: null }] })).toBe(true)
  expect(sweepDue({ ...base, links: [{ ...lanLink, host: '100.101.2.3' }] })).toBe(true)
  // mDNS sees the phones and the sweep found none: no sweep, as before.
  expect(sweepDue({ ...base, mdns: 1, swept: 0, links: [] })).toBe(false)
})

function fakeChannel() {
  const sent: string[] = []
  const channel = {
    onMessage: (_plaintext: Buffer) => {},
    onClose: (_error?: Error) => {},
    closed: false,
    send(plaintext: Buffer) {
      sent.push(JSON.parse(plaintext.subarray(1).toString('utf8')).t)
    },
    close(error?: Error) {
      if (channel.closed) return
      channel.closed = true
      channel.onClose(error)
    },
    pendingBytes: 0,
  }
  return { channel, sent, hear: (t: string) => channel.onMessage(encodeJson({ t })[0]) }
}

test('pings every 10 s and calls a phone that answers pings gone after 25 s of silence', () => {
  jest.useFakeTimers()
  try {
    const { channel, sent, hear } = fakeChannel()
    const peer = new Peer(channel as unknown as SecureChannel, 'desktop')
    jest.advanceTimersByTime(PING_EVERY_MS)
    expect(sent).toEqual(['ping'])
    hear('pong')
    jest.advanceTimersByTime(PING_EVERY_MS)
    expect(sent).toEqual(['ping', 'ping'])
    jest.advanceTimersByTime(SILENCE_LIMIT_MS - PING_EVERY_MS)
    expect(peer.closed).toBe(false)
    jest.advanceTimersByTime(10_000)
    expect(peer.closed).toBe(true)
  } finally {
    jest.useRealTimers()
  }
})

test('a side that never answered a ping, like a phone while pairing, gets the old minute', () => {
  jest.useFakeTimers()
  try {
    const { channel } = fakeChannel()
    const peer = new Peer(channel as unknown as SecureChannel, 'desktop')
    jest.advanceTimersByTime(QUIET_LIMIT_MS - 5_000)
    expect(peer.closed).toBe(false)
    jest.advanceTimersByTime(10_000)
    expect(peer.closed).toBe(true)
  } finally {
    jest.useRealTimers()
  }
})

test('after this computer slept, the phone gets a fresh ping to answer before the session drops', () => {
  jest.useFakeTimers()
  try {
    const { channel, sent, hear } = fakeChannel()
    const peer = new Peer(channel as unknown as SecureChannel, 'desktop')
    jest.advanceTimersByTime(PING_EVERY_MS)
    hear('pong')
    setSystemTime(new Date(Date.now() + 5 * 60_000))
    jest.advanceTimersByTime(5_000)
    expect(peer.closed).toBe(false)
    expect(sent.at(-1)).toBe('ping')
    hear('pong')
    jest.advanceTimersByTime(20_000)
    expect(peer.closed).toBe(false)
    jest.advanceTimersByTime(15_000)
    expect(peer.closed).toBe(true)
  } finally {
    setSystemTime()
    jest.useRealTimers()
  }
})

test('while the phone screen streams, a quiet link is pinged every half second and 6 s of silence drops it', () => {
  jest.useFakeTimers()
  try {
    const { channel, sent, hear } = fakeChannel()
    const peer = new Peer(channel as unknown as SecureChannel, 'desktop')
    jest.advanceTimersByTime(PING_EVERY_MS)
    hear('pong')
    sent.length = 0
    peer.live = true
    jest.advanceTimersByTime(WATCH_PING_EVERY_MS)
    expect(sent).toEqual(['ping'])
    hear('pong')
    jest.advanceTimersByTime(WATCH_SILENCE_LIMIT_MS)
    expect(peer.closed).toBe(false)
    expect(sent.length).toBeGreaterThanOrEqual(3)
    jest.advanceTimersByTime(1_000)
    expect(peer.closed).toBe(true)
  } finally {
    jest.useRealTimers()
  }
})

test('a streaming link that keeps talking stays up, and the usual limits come back when the stream ends', () => {
  jest.useFakeTimers()
  try {
    const { channel, hear } = fakeChannel()
    const peer = new Peer(channel as unknown as SecureChannel, 'desktop')
    jest.advanceTimersByTime(PING_EVERY_MS)
    hear('pong')
    peer.live = true
    for (let i = 0; i < 30; i++) {
      jest.advanceTimersByTime(1_000)
      hear('pong')
    }
    expect(peer.closed).toBe(false)
    peer.live = false
    jest.advanceTimersByTime(WATCH_SILENCE_LIMIT_MS + 5_000)
    expect(peer.closed).toBe(false)
    jest.advanceTimersByTime(SILENCE_LIMIT_MS)
    expect(peer.closed).toBe(true)
  } finally {
    jest.useRealTimers()
  }
})

test('a phone that never answered a ping keeps the quiet minute even while streaming', () => {
  jest.useFakeTimers()
  try {
    const { channel } = fakeChannel()
    const peer = new Peer(channel as unknown as SecureChannel, 'desktop')
    peer.live = true
    jest.advanceTimersByTime(QUIET_LIMIT_MS - 5_000)
    expect(peer.closed).toBe(false)
    jest.advanceTimersByTime(10_000)
    expect(peer.closed).toBe(true)
  } finally {
    jest.useRealTimers()
  }
})
