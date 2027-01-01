import { afterEach, describe, expect, test } from 'bun:test'
import { createServer, type AddressInfo } from 'node:net'
import WebSocket, { WebSocketServer } from 'ws'
import { initiate, respond } from '../src/core/channel'
import { fingerprint, generateKeyPair } from '../src/core/noise'
import { Peer, type Wire } from '../src/core/peer'
import { needsRefresh, openRelay, pkce, RELAY_ACK_EVERY, RELAY_HOST, RELAY_WINDOW, RelayRefused, relayRoom } from '../src/core/relay'
import type { Discovery } from '../src/main/discovery'
import { PairingAttempt, PhoneLink, raceHosts, type Local, type PairAsk, type RaceTiming } from '../src/main/link'
import type { PairedPhone } from '../src/main/store'

const wait = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms))
async function until(check: () => boolean, ms = 2000) {
  const end = Date.now() + ms
  while (!check()) {
    if (Date.now() > end) throw new Error('timed out')
    await wait(5)
  }
}

const servers: WebSocketServer[] = []
afterEach(() => {
  for (const server of servers.splice(0)) {
    for (const client of server.clients) client.terminate()
    server.close()
  }
})

/** A relay in one process: pairs a phone and a computer in a room, says `peer`, and passes everything between them. */
async function fakeRelay(options: { refuse?: (role: string) => number | null } = {}) {
  const rooms = new Map<string, Partial<Record<string, WebSocket>>>()
  const server = new WebSocketServer({
    port: 0,
    host: '127.0.0.1',
    verifyClient: (info, done) => {
      const status = options.refuse?.(new URL(info.req.url ?? '/', 'http://relay').searchParams.get('role') ?? '')
      return status ? done(false, status) : done(true)
    },
  })
  servers.push(server)
  server.on('connection', (ws, request) => {
    const url = new URL(request.url ?? '/', 'http://relay')
    const room = rooms.get(url.searchParams.get('room')!) ?? {}
    rooms.set(url.searchParams.get('room')!, room)
    const role = url.searchParams.get('role')!
    const other = role === 'phone' ? 'computer' : 'phone'
    room[role] = ws
    ws.send(JSON.stringify(room[other] ? { t: 'peer' } : { t: 'wait', region: 'apac-se' }))
    room[other]?.send(JSON.stringify({ t: 'peer' }))
    ws.on('message', (data, isBinary) => room[other]?.send(data, { binary: isBinary }))
    ws.on('close', () => room[other]?.close(4000))
  })
  await new Promise((resolve) => server.once('listening', resolve))
  return { url: `http://127.0.0.1:${(server.address() as AddressInfo).port}`, token: 'test', rooms }
}

const open = { room: '00'.repeat(16), openMs: 1000, peerMs: 1000, pingMs: 30_000 }

test('the room comes from both static keys, phone first (spec test vector)', () => {
  const phone = Buffer.from(Array.from({ length: 32 }, (_, i) => i))
  const computer = Buffer.from(Array.from({ length: 32 }, (_, i) => i + 32))
  expect(relayRoom(phone, computer)).toBe('37188e4b8c1a4041eee79d6010b1ab43')
})

test('PKCE S256 (RFC 7636 test vector), and a fresh verifier is 32 random bytes', () => {
  expect(pkce('dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk').challenge).toBe('E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM')
  const { verifier, challenge } = pkce()
  expect(verifier).toMatch(/^[A-Za-z0-9_-]{43}$/)
  expect(challenge).toMatch(/^[A-Za-z0-9_-]{43}$/)
})

test('a token is refreshed once it has fewer than 10 days left', () => {
  const day = 24 * 60 * 60_000
  expect(needsRefresh(20 * day, 0)).toBe(false)
  expect(needsRefresh(10 * day, 1)).toBe(true)
})

test('the Noise handshake and the session run over the relay as over TCP', async () => {
  const access = await fakeRelay()
  const phoneKey = generateKeyPair()
  const computerKey = generateKeyPair()
  const [phoneSide, computerSide] = await Promise.all([
    openRelay(access, { ...open, role: 'phone' }),
    wait(20).then(() => openRelay(access, { ...open, role: 'computer' })),
  ])
  let seenKey: Buffer | null = null
  const [phone, computer] = await Promise.all([
    respond(phoneSide, phoneKey, Buffer.from('{}')),
    initiate(computerSide, computerKey, (_payload, remoteStatic) => {
      seenKey = remoteStatic
      return Buffer.from('{}')
    }),
  ])
  expect(seenKey!.equals(phoneKey.publicKey)).toBe(true)
  // 16 MiB in 32 KiB messages, more than the window several times over.
  const chunks = Array.from({ length: (4 * RELAY_WINDOW) / (32 << 10) }, (_, i) => Buffer.alloc(32 << 10, i % 256))
  const heard: Buffer[] = []
  phone.channel.onMessage = (m) => heard.push(m)
  computer.channel.send(Buffer.from('hello'))
  for (const chunk of chunks) computer.channel.send(chunk)
  await until(() => heard.length === chunks.length + 1, 10_000)
  expect(heard[0]!.toString()).toBe('hello')
  expect(Buffer.concat(heard.slice(1)).equals(Buffer.concat(chunks))).toBe(true)
  expect(computerSide.remoteAddress).toBe(RELAY_HOST)
  computer.channel.close()
  phone.channel.close()
})

test('a sender keeps at most the window unacked, in messages of at most 64 KiB, and the rest counts as waiting to be written', async () => {
  // The other side is the test itself, as a raw WebSocket: it acks only when told to.
  const server = new WebSocketServer({ port: 0, host: '127.0.0.1' })
  servers.push(server)
  const sizes: number[] = []
  let phone!: WebSocket
  server.on('connection', (ws) => {
    phone = ws
    ws.on('message', (data, isBinary) => isBinary && sizes.push((data as Buffer).length))
    ws.send(JSON.stringify({ t: 'peer' }))
  })
  await new Promise((resolve) => server.once('listening', resolve))
  const socket = await openRelay({ url: `http://127.0.0.1:${(server.address() as AddressInfo).port}`, token: 't' }, { ...open, role: 'computer' })
  const total = 3 * RELAY_WINDOW
  let written = false
  socket.write(Buffer.alloc(total), () => (written = true))
  const sent = () => sizes.reduce((a, b) => a + b, 0)
  await until(() => sent() === RELAY_WINDOW)
  await wait(50)
  expect(sent()).toBe(RELAY_WINDOW)
  expect(Math.max(...sizes)).toBe(64 << 10)
  expect(socket.writableLength).toBe(total)
  expect(written).toBe(false)
  // An ack for more than was sent, or a stale one, changes nothing.
  phone.send(JSON.stringify({ t: 'ack', n: total }))
  await wait(30)
  expect(sent()).toBe(RELAY_WINDOW)
  phone.send(JSON.stringify({ t: 'ack', n: 512 << 10 }))
  await until(() => sent() === RELAY_WINDOW + (512 << 10))
  // Acked as it arrives, the rest flows and the write completes once all of it left.
  while (!written) {
    phone.send(JSON.stringify({ t: 'ack', n: sent() }))
    await wait(10)
  }
  expect(sent()).toBe(total)
  expect(socket.writableLength).toBe(0)
  socket.destroy()
})

test('a corked batch of small chunks keeps its byte order across outbox compaction', async () => {
  const server = new WebSocketServer({ port: 0, host: '127.0.0.1' })
  servers.push(server)
  const received: Buffer[] = []
  server.on('connection', (ws) => {
    ws.on('message', (data, isBinary) => {
      if (isBinary) received.push(data as Buffer)
    })
    ws.send(JSON.stringify({ t: 'peer' }))
  })
  await new Promise((resolve) => server.once('listening', resolve))
  const socket = await openRelay({ url: `http://127.0.0.1:${(server.address() as AddressInfo).port}`, token: 't' }, { ...open, role: 'computer' })
  const chunks = Array.from({ length: 4096 }, (_, i) => Buffer.alloc(32, i % 256))
  socket.cork()
  for (const chunk of chunks) socket.write(chunk)
  socket.uncork()
  await until(() => received.reduce((sum, chunk) => sum + chunk.length, 0) === 4096 * 32)
  expect(Buffer.concat(received).equals(Buffer.concat(chunks))).toBe(true)
  socket.destroy()
})

test('a receiver acks every 128 KiB with the count since peer', async () => {
  const server = new WebSocketServer({ port: 0, host: '127.0.0.1' })
  servers.push(server)
  const acks: number[] = []
  let phone!: WebSocket
  server.on('connection', (ws) => {
    phone = ws
    ws.on('message', (data, isBinary) => !isBinary && acks.push(JSON.parse(String(data)).n))
    ws.send(JSON.stringify({ t: 'peer' }))
  })
  await new Promise((resolve) => server.once('listening', resolve))
  const socket = await openRelay({ url: `http://127.0.0.1:${(server.address() as AddressInfo).port}`, token: 't' }, { ...open, role: 'computer' })
  let got = 0
  socket.on('data', (chunk: Buffer) => (got += chunk.length))
  for (let i = 0; i < 5; i++) phone.send(Buffer.alloc(60 << 10), { binary: true })
  await until(() => got === 5 * (60 << 10))
  expect(acks).toEqual([3 * (60 << 10)])
  expect(acks[0]).toBeGreaterThanOrEqual(RELAY_ACK_EVERY)
  socket.destroy()
})

test('waiting in the room ends after peerMs, a refusal says its status, and the close code is kept', async () => {
  const access = await fakeRelay()
  await expect(openRelay(access, { ...open, role: 'computer', peerMs: 50 })).rejects.toThrow('not in the room')
  const refused = await fakeRelay({ refuse: () => 401 })
  const error = await openRelay(refused, { ...open, role: 'computer' }).catch((e: unknown) => e)
  expect(error).toBeInstanceOf(RelayRefused)
  expect((error as RelayRefused).status).toBe(401)

  const [phone, computer] = await Promise.all([openRelay(access, { ...open, role: 'phone' }), wait(20).then(() => openRelay(access, { ...open, role: 'computer' }))])
  const closed = new Promise((resolve) => computer.once('close', resolve))
  phone.destroy()
  await closed
  expect(computer.closeCode).toBe(4000)
})

test('the relay starts last in the race, or at once when every other route failed', async () => {
  const timing: RaceTiming = { staggerMs: 30, tailnetAfterMs: 60, relayAfterMs: 60, lanGraceMs: 100, lanConnectMs: 400, tailnetConnectMs: 400 }
  const run = async (plan: Record<string, 'slow' | 'fail' | 'win'>) => {
    const t0 = Date.now()
    const started: Record<string, number> = {}
    const won = await raceHosts<string, string>(
      Object.keys(plan),
      {
        connect: (host, _ms, signal) =>
          new Promise((resolve, reject) => {
            started[host] = Date.now() - t0
            if (plan[host] === 'fail') return reject(new Error('refused'))
            if (plan[host] === 'win') return resolve(host)
            signal.addEventListener('abort', () => reject(new Error('cancelled')))
          }),
        handshake: async (host, _h, claim) => (claim() ? host : Promise.reject(new Error('lost'))),
        destroy: () => {},
      },
      timing,
    )
    return { won: won.host, started }
  }
  const late = await run({ '192.168.1.20': 'slow', '100.101.2.3': 'slow', [RELAY_HOST]: 'win' })
  expect(late.won).toBe(RELAY_HOST)
  expect(late.started[RELAY_HOST]).toBeGreaterThanOrEqual(115)
  const alone = await run({ '192.168.1.20': 'fail', '100.101.2.3': 'fail', [RELAY_HOST]: 'win' })
  expect(alone.started[RELAY_HOST]).toBeLessThan(50)
  const only = await run({ [RELAY_HOST]: 'win' })
  expect(only.started[RELAY_HOST]).toBeLessThan(30)
})

const nowhere = { lanPhones: () => [], tailnetPhones: () => [], usbPhones: () => [] } as unknown as Discovery

/** This computer on the relay: signed in, with the account's device list in [listed] and every `call` in [calls]. */
function relayLocal(url: string, onCall: (call: { to: string; region: string; pair: boolean }) => void = () => {}) {
  const listed = new Map<string, { since: number }>()
  const calls: { to: string; region: string; pair: boolean }[] = []
  const signedIn = { on: true }
  const local: Local = {
    key: generateKeyPair(),
    name: 'Mac',
    platform: 'macos',
    version: '1',
    features: () => [],
    relay: {
      access: () => (signedIn.on ? { url, token: 't', account: 'acct-1' } : null),
      refused() {},
      device: (key) => listed.get(key),
      call: (to, region, pair = false) => {
        calls.push({ to, region, pair })
        onCall({ to, region, pair })
        return true
      },
    },
  }
  return { local, listed, calls, signedIn }
}

/** The phone answering a call: it joins the room and runs the responder with [payload] as msg 2. */
async function answerInRoom(relay: { url: string; token: string }, room: string, key: ReturnType<typeof generateKeyPair>, payload: object) {
  const socket = await openRelay(relay, { ...open, room, role: 'phone' })
  const { channel, initiatorPayload } = await respond(socket, key, Buffer.from(JSON.stringify(payload)))
  return { peer: new Peer(channel, 'phone'), computer: JSON.parse(initiatorPayload.toString()) as Record<string, unknown> }
}

test('a link dials over the relay only while the phone is on the account, calls it into the room, and says its account in hello', async () => {
  const relay = await fakeRelay()
  const phoneKey = generateKeyPair()
  const phoneHex = phoneKey.publicKey.toString('hex')
  const phone: PairedPhone = { id: fingerprint(phoneKey.publicKey), publicKey: phoneHex, name: 'Pixel', platform: 'android', pairedAt: 0, lastSeen: 0, lastPath: null, addresses: [] }
  let phoneSide: Peer | null = null
  const heard: Wire[] = []
  const { local, listed, calls, signedIn } = relayLocal(relay.url, ({ region }) => {
    expect(region).toBe('apac-se')
    void answerInRoom(relay, room, phoneKey, {}).then(({ peer }) => {
      phoneSide = peer
      peer.onMessage = (m) => void heard.push(m)
    })
  })
  const room = relayRoom(phoneKey.publicKey, local.key.publicKey)
  const connected: Wire[] = []
  const saved: PairedPhone[] = []
  const hooks = { onMessage() {}, onConnected: (_l: PhoneLink, hello: Wire) => void connected.push(hello), onDisconnected() {}, onChange() {}, onUnpaired() {}, onPhoneUpdated: (p: PairedPhone) => void saved.push(p) }
  const link = new PhoneLink(phone, local, nowhere, hooks)
  link.start()

  // Not on the account: the relay is no route, and nothing opens there.
  await wait(80)
  expect(relay.rooms.size).toBe(0)
  expect(calls).toEqual([])

  // On the account: dialed at once, over the relay.
  listed.set(phoneHex, { since: 1 })
  link.accountChanged()
  await until(() => heard.some((m) => m.t === 'hello'))
  expect(calls).toEqual([{ to: phoneHex, region: 'apac-se', pair: false }])
  expect(heard.find((m) => m.t === 'hello')!.relay).toBe('acct-1')
  expect(link.sessionHost).toBe(RELAY_HOST)
  expect(link.live.path).toBe('relay')
  expect(saved.at(-1)!.lastPath).toBe('relay')
  expect(saved.at(-1)!.addresses).toEqual([])

  phoneSide!.send({ t: 'hello', v: 1, app: '1', features: [], relay: 'acct-2' })
  await until(() => connected.length === 1)
  expect(link.relayOtherAccount).toBe(true)
  phoneSide!.send({ t: 'hello', v: 1, app: '1', features: [], relay: 'acct-1' })
  await until(() => connected.length === 2)
  expect(link.relayOtherAccount).toBe(false)

  // Signed out: the session on the relay ends, and nothing stays there.
  signedIn.on = false
  link.relayChanged()
  await until(() => link.peer === null)
  await wait(50)
  expect(relay.rooms.get(room)?.computer?.readyState).not.toBe(WebSocket.OPEN)
  link.stop()
})

test('a call lost on its way to the phone rings again once the phone is back on the account, well before the room gives up', async () => {
  const relay = await fakeRelay()
  const phoneKey = generateKeyPair()
  const phoneHex = phoneKey.publicKey.toString('hex')
  const phone: PairedPhone = { id: fingerprint(phoneKey.publicKey), publicKey: phoneHex, name: 'Pixel', platform: 'android', pairedAt: 0, lastSeen: 0, lastPath: null, addresses: [] }
  let room = ''
  const { local, listed, calls } = relayLocal(relay.url, () => {
    // The first call went to the phone's account connection on the Wi-Fi it just left.
    if (calls.length > 1) void answerInRoom(relay, room, phoneKey, {})
  })
  room = relayRoom(phoneKey.publicKey, local.key.publicKey)
  listed.set(phoneHex, { since: 1 })
  const link = new PhoneLink(phone, local, nowhere, { onMessage() {}, onConnected() {}, onDisconnected() {}, onChange() {}, onUnpaired() {}, onPhoneUpdated() {} })
  link.start()
  await until(() => calls.length === 1)
  // Its account connection opens again on the new network.
  listed.set(phoneHex, { since: 2 })
  link.accountChanged()
  // Well before the room gives up on the first call (RELAY_PEER_MS, 8 s).
  await until(() => link.sessionHost === RELAY_HOST, 4000)
  expect(calls).toHaveLength(2)
  link.stop()
})

test('a phone that comes onto the account list is dialed: it joined, came back, or this computer reconnected', () => {
  const phone: PairedPhone = { id: 'aa11', publicKey: 'ab'.repeat(32), name: 'Pixel', platform: 'android', pairedAt: 0, lastSeen: 0, lastPath: null, addresses: [] }
  const { local, listed } = relayLocal('http://127.0.0.1:1')
  const link = new PhoneLink(phone, local, nowhere, { onMessage() {}, onConnected() {}, onDisconnected() {}, onChange() {}, onUnpaired() {}, onPhoneUpdated() {} })
  let kicks = 0
  Object.assign(link, { kick: () => kicks++ })
  link.accountChanged()
  expect(kicks).toBe(0)
  listed.set(phone.publicKey, { since: 10 })
  link.accountChanged()
  expect(kicks).toBe(1)
  // Another device joined: the same phone, nothing to do.
  link.accountChanged()
  expect(kicks).toBe(1)
  // The list went empty while this computer's own connection was down, and came back the same.
  listed.clear()
  link.accountChanged()
  expect(kicks).toBe(1)
  listed.set(phone.publicKey, { since: 10 })
  link.accountChanged()
  expect(kicks).toBe(2)
  // The phone reconnected: a new network, a wake.
  listed.set(phone.publicKey, { since: 20 })
  link.accountChanged()
  expect(kicks).toBe(3)
})

describe('pairing over the relay', () => {
  const phoneKey = generateKeyPair()
  const phoneHex = phoneKey.publicKey.toString('hex')

  async function pairing(phonePayload: object, answerKey = phoneKey) {
    const relay = await fakeRelay()
    const answered: Promise<Awaited<ReturnType<typeof answerInRoom>>>[] = []
    const { local, calls } = relayLocal(relay.url, () => {
      const answer = answerInRoom(relay, relayRoom(phoneKey.publicKey, local.key.publicKey), answerKey, phonePayload)
      // A phone the computer turns away sees its connection close.
      answer.catch(() => {})
      answered.push(answer)
    })
    const attempt = new PairingAttempt(local, { name: 'Pixel', host: RELAY_HOST, port: 0, relayKey: phoneHex })
    const asks: PairAsk[] = []
    const result = attempt.run((ask) => void asks.push(ask))
    // Settled at once, so a failure does not go unheard while the test waits for something else.
    result.catch(() => {})
    await until(() => answered.length > 0)
    return { attempt, result, asks, calls, phone: answered[0]! }
  }

  test('from the computer: the phone is called to pair, sees the code, and its pair.ok pairs', async () => {
    const { result, asks, calls, phone } = await pairing({ name: 'Pixel', platform: 'android', pairing: true })
    expect(calls).toEqual([{ to: phoneHex, region: 'apac-se', pair: true }])
    const { peer, computer } = await phone
    expect(computer.mode).toBe('pair')
    await until(() => asks.length === 1)
    expect(asks[0]!.here).toBe(false)
    expect(asks[0]!.code).toMatch(/^\d{6}$/)
    peer.send({ t: 'pair.ok', phoneName: 'Pixel 9' })
    const paired = await result
    expect(paired.host).toBe(RELAY_HOST)
    expect(paired.phone).toMatchObject({ name: 'Pixel 9', publicKey: phoneHex, lastPath: 'relay', addresses: [] })
    paired.peer.close()
  })

  test('from the phone: the computer asks the person, says pair.ok first, and a phone that does not wait is turned away', async () => {
    const asked = { name: 'Pixel', platform: 'android', pairing: true, confirm: 'computer' }
    const first = await pairing(asked)
    const { peer } = await first.phone
    await until(() => first.asks.length === 1)
    expect(first.asks[0]!.here).toBe(true)
    const heard: Wire[] = []
    peer.onMessage = (m) => void heard.push(m)
    expect(first.attempt.approve()).toBe(true)
    await until(() => heard.some((m) => m.t === 'pair.ok'))
    peer.send({ t: 'pair.ok' })
    const paired = await first.result
    expect(paired.phone.publicKey).toBe(phoneHex)
    paired.peer.close()

    const second = await pairing(asked)
    const early = await second.phone
    await until(() => second.asks.length === 1)
    early.peer.send({ t: 'pair.ok' })
    await expect(second.result).rejects.toThrow('Pairing failed')
  })

  test('only the phone the account listed may answer in the room', async () => {
    const { result } = await pairing({ pairing: true }, generateKeyPair())
    await expect(result).rejects.toThrow('A different phone answered')
  })

  test('the relay failing pairs a phone found on the Wi-Fi at its address, and a relay-only phone fails', async () => {
    // The phone on the Wi-Fi, with its Pair a computer page open.
    const answered: Promise<{ peer: Peer; computer: Record<string, unknown> }>[] = []
    const server = createServer((socket) => {
      answered.push(
        respond(socket, phoneKey, Buffer.from(JSON.stringify({ name: 'Pixel', pairing: true }))).then(({ channel, initiatorPayload }) => ({
          peer: new Peer(channel, 'phone'),
          computer: JSON.parse(initiatorPayload.toString()) as Record<string, unknown>,
        })),
      )
    })
    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve))
    const port = (server.address() as AddressInfo).port
    // Nothing listens at the relay's address.
    const { local } = relayLocal('http://127.0.0.1:1')
    try {
      const attempt = new PairingAttempt(local, { name: 'Pixel', host: '127.0.0.1', port, relayKey: phoneHex })
      const asks: PairAsk[] = []
      const result = attempt.run((ask) => void asks.push(ask))
      result.catch(() => {})
      await until(() => answered.length > 0)
      const { peer, computer } = await answered[0]!
      expect(computer.mode).toBe('pair')
      await until(() => asks.length === 1)
      expect(asks[0]!.here).toBe(false)
      peer.send({ t: 'pair.ok' })
      const paired = await result
      expect(paired.host).toBe('127.0.0.1')
      expect(paired.phone).toMatchObject({ publicKey: phoneHex, lastPath: 'lan', addresses: ['127.0.0.1'] })
      paired.peer.close()

      const away = new PairingAttempt(local, { name: 'Pixel', host: RELAY_HOST, port: 0, relayKey: phoneHex })
      await expect(away.run()).rejects.toThrow('Could not reach the phone.')
    } finally {
      server.close()
    }
  })
})

test('a relay session moves to Tailscale once the phone is seen there, and never back to the relay', async () => {
  const phone: PairedPhone = { id: 'aa11', publicKey: '00', name: 'Pixel', platform: 'android', pairedAt: 0, lastSeen: 0, lastPath: null, addresses: [], tailscaleName: 'pixel.tail1.ts.net' }
  const tailnet: { name: string; dnsName: string; ip: string; fingerprint?: string }[] = []
  const discovery = { lanPhones: () => [], tailnetPhones: () => tailnet, usbPhones: () => [] } as unknown as Discovery
  const { local } = relayLocal('x')
  const link = new PhoneLink(phone, local, discovery, { onMessage() {}, onConnected() {}, onDisconnected() {}, onChange() {}, onUnpaired() {}, onPhoneUpdated() {} })
  const raced: string[][] = []
  const closed: string[] = []
  Object.assign(link, {
    peer: { close: (error?: Error) => closed.push(error?.message ?? '') },
    host: RELAY_HOST,
    race: async (hosts: string[]) => {
      raced.push(hosts)
      return { value: { close() {} }, host: hosts[0] }
    },
    adopt: (peer: unknown, to: string) => Object.assign(link, { peer, host: to }),
  })
  // Not on the tailnet yet: nothing to move to.
  await link.reroute(['192.168.1.5'])
  expect(raced).toEqual([])
  tailnet.push({ name: 'pixel', dnsName: 'pixel.tail1.ts.net.', ip: '100.64.0.9' })
  await link.reroute(['192.168.1.5'])
  expect(raced).toEqual([['100.64.0.9']])
  expect(closed).toEqual(['moved to Tailscale'])
  expect(link.sessionHost).toBe('100.64.0.9')
  link.stop()
})
