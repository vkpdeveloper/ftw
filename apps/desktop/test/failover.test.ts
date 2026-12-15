import { expect, jest, test } from 'bun:test'
import type { SecureChannel } from '../src/core/channel'
import { generateKeyPair } from '../src/core/noise'
import { Peer, PING_EVERY_MS, SLOW_PING, SUSPECT_MS, WATCH_PING_EVERY_MS, WATCH_SILENCE_LIMIT_MS } from '../src/core/peer'
import { RELAY_HOST } from '../src/core/relay'
import type { Discovery } from '../src/main/discovery'
import { failoverTiming, PhoneLink, raceHosts, type Local } from '../src/main/link'
import type { PairedPhone } from '../src/main/store'

/** Two peers joined in memory; [cut] stops everything between them, as a phone leaving the Wi-Fi does, without either side closing. */
function pair() {
  let cut = false
  const make = () => {
    const channel = {
      onMessage: (_plaintext: Buffer) => {},
      onClose: (_error?: Error) => {},
      closed: false,
      other: null as null | { onMessage: (plaintext: Buffer) => void; closed: boolean },
      send(plaintext: Buffer) {
        if (!cut && channel.other && !channel.other.closed) channel.other.onMessage(plaintext)
      },
      close(error?: Error) {
        if (channel.closed) return
        channel.closed = true
        channel.onClose(error)
      },
      pendingBytes: 0,
      waitForRoom: async () => {},
    }
    return channel
  }
  const a = make()
  const b = make()
  a.other = b
  b.other = a
  return { desktop: a as unknown as SecureChannel, phone: b as unknown as SecureChannel, cut: (on = true) => (cut = on) }
}

const phone: PairedPhone = { id: 'abc', publicKey: '00', name: 'Pixel', platform: 'android', pairedAt: 0, lastSeen: 0, lastPath: null, addresses: [] }
const local: Local = { key: generateKeyPair(), name: 'Mac', platform: 'macos', version: '1', features: () => [] }
const discovery = { lanPhones: () => [], tailnetPhones: () => [], usbPhones: () => [] } as unknown as Discovery
const hooks = { onMessage() {}, onConnected() {}, onDisconnected() {}, onChange() {}, onUnpaired() {}, onPhoneUpdated() {} }

type Won = { value: Peer; host: string }
interface Race {
  hosts: string[]
  failed: string | null
  cancel?: AbortSignal
  resolve: (won: Won) => void
  reject: (error: Error) => void
}

/** Lets the link's awaits run. */
async function settle() {
  for (let i = 0; i < 10; i++) await Promise.resolve()
}

/** A link with a session over [host] to a phone in use (it lists slowPing and its screen is on), whose dials are [races]. */
function session(host = '192.168.1.20', over: Local = local) {
  const link = new PhoneLink(phone, over, discovery, hooks)
  const races: Race[] = []
  const scheduled: number[] = []
  Object.assign(link, {
    race: (hosts: string[], _outcomes: unknown, failed: string | null = null, cancel?: AbortSignal) =>
      new Promise<Won>((resolve, reject) => races.push({ hosts, failed, cancel, resolve, reject })),
    schedule: (delay: number) => void scheduled.push(delay),
  })
  const wifi = pair()
  const phoneSide = new Peer(wifi.phone, 'phone')
  const first = new Peer(wifi.desktop, 'desktop')
  link.adopt(first, host)
  // Its hello brings a ping at once, whose answer starts the close watch.
  phoneSide.send({ t: 'hello', v: 1, app: '1', features: [SLOW_PING] })
  return { link, races, scheduled, wifi, first, phoneSide }
}

/** A relay session whose phone is on the account with `since` 1; [comeBack] gives it a new `since`, as a phone on a new network has. */
function relaySession() {
  const listed = new Map([[phone.publicKey, { since: 1 }]])
  const onRelay: Local = {
    ...local,
    relay: { access: () => ({ url: 'http://relay', token: 't', account: 'acct-1' }), refused() {}, device: (key) => listed.get(key), call: () => true },
  }
  const s = session(RELAY_HOST, onRelay)
  const comeBack = () => {
    listed.set(phone.publicKey, { since: 2 })
    s.link.accountChanged()
  }
  return { ...s, comeBack }
}

/** A session on another route, for a race to win with. */
function another(host: string): Won {
  return { value: new Peer(pair().desktop, 'desktop'), host }
}

function withFakeTimers(body: () => Promise<void>) {
  return async () => {
    jest.useFakeTimers()
    try {
      await body()
    } finally {
      jest.useRealTimers()
    }
  }
}

test(
  'a phone that left the Wi-Fi, even right after connecting, is dialed on every route within a second and a quarter, and the first that answers takes over',
  withFakeTimers(async () => {
    const { link, races, wifi, first } = session()
    const closed: string[] = []
    first.onClose = ((close) => (error?: Error) => {
      closed.push(error?.message ?? '')
      close(error)
    })(first.onClose)
    wifi.cut()
    jest.advanceTimersByTime(WATCH_PING_EVERY_MS)
    expect(races).toEqual([])
    jest.advanceTimersByTime(SUSPECT_MS)
    expect(races).toHaveLength(1)
    expect(races[0].failed).toBe('lan')
    // Still on the Wi-Fi while the other routes are dialed.
    expect(link.sessionHost).toBe('192.168.1.20')
    const tailscale = another('100.64.0.9')
    races[0].resolve(tailscale)
    await settle()
    expect(link.peer).toBe(tailscale.value)
    expect(link.sessionHost).toBe('100.64.0.9')
    expect(closed).toEqual(['no reply'])
    link.stop()
  }),
)

test(
  'a session that answers again stays, and the dials beside it are called off',
  withFakeTimers(async () => {
    const { link, races, wifi, first } = session()
    wifi.cut()
    jest.advanceTimersByTime(WATCH_PING_EVERY_MS + SUSPECT_MS)
    expect(races).toHaveLength(1)
    wifi.cut(false)
    jest.advanceTimersByTime(WATCH_PING_EVERY_MS)
    expect(races[0].cancel?.aborted).toBe(true)
    // A route that claimed the race just before is dropped.
    const late = another('100.64.0.9')
    races[0].resolve(late)
    await settle()
    expect(link.peer).toBe(first)
    expect(late.value.closed).toBe(true)
    link.stop()
  }),
)

test(
  "the phone saying it joined this Wi-Fi while a failover dials moves the session there once that failover ends",
  withFakeTimers(async () => {
    const { link, races, wifi, phoneSide } = session('100.64.0.9')
    // The phone joins the Wi-Fi: its Tailscale session stalls a moment, and the failover starts.
    wifi.cut()
    jest.advanceTimersByTime(WATCH_PING_EVERY_MS + SUSPECT_MS)
    expect(races).toHaveLength(1)
    wifi.cut(false)
    phoneSide.send({ t: 'lan', lan: ['192.168.1.20'] })
    expect(link.phoneLan).toEqual(['192.168.1.20'])
    // What the app does with `lan`: it waits for the failover, which the session answering called off.
    void link.reroute(['192.168.1.5'], true)
    expect(races).toHaveLength(1)
    expect(races[0].cancel?.aborted).toBe(true)
    races[0].reject(new Error('called off'))
    await settle()
    expect(races).toHaveLength(2)
    expect(races[1].hosts).toEqual(['192.168.1.20'])
    races[1].resolve(another('192.168.1.20'))
    await settle()
    expect(link.sessionHost).toBe('192.168.1.20')
    link.stop()
  }),
)

test(
  "the phone's `lan` is shown, as where its Wi-Fi is",
  withFakeTimers(async () => {
    let changes = 0
    const link = new PhoneLink(phone, local, discovery, { ...hooks, onChange: () => changes++ })
    const wifi = pair()
    const phoneSide = new Peer(wifi.phone, 'phone')
    link.adopt(new Peer(wifi.desktop, 'desktop'), '100.64.0.9')
    const before = changes
    phoneSide.send({ t: 'lan', lan: [] })
    expect(link.phoneLan).toEqual([])
    expect(changes).toBe(before + 1)
    link.stop()
  }),
)

test(
  'a session that goes quiet while a move to a better route dials fails over once that move gets nowhere',
  withFakeTimers(async () => {
    const { link, races, wifi, first } = session('100.64.0.9')
    const mover = link as unknown as { move(peer: Peer, hosts: string[], why: string): Promise<string> }
    const move = mover.move(first, ['192.168.1.20'], 'moved to the same Wi-Fi')
    expect(races).toHaveLength(1)
    wifi.cut()
    jest.advanceTimersByTime(WATCH_PING_EVERY_MS + SUSPECT_MS)
    expect(first.quiet).toBe(true)
    expect(races).toHaveLength(1)
    races[0].reject(new Error('no address answered'))
    expect(await move).toBe('failed')
    expect(races).toHaveLength(2)
    expect(races[1].failed).toBe('tailscale')
    link.stop()
  }),
)

test(
  'a session that drops while its failover dials is replaced by what answers, with no second dial meanwhile',
  withFakeTimers(async () => {
    const { link, races, scheduled, wifi } = session()
    wifi.cut()
    jest.advanceTimersByTime(WATCH_PING_EVERY_MS + SUSPECT_MS)
    jest.advanceTimersByTime(WATCH_SILENCE_LIMIT_MS)
    expect(link.peer).toBeNull()
    expect(scheduled).toEqual([])
    // Nor from a network change meanwhile.
    void (link as unknown as { attempt(): Promise<void> }).attempt()
    expect(races).toHaveLength(1)
    const relay = another(RELAY_HOST)
    races[0].resolve(relay)
    await settle()
    expect(link.peer).toBe(relay.value)
    link.stop()
  }),
)

test(
  'a failover that reaches nothing after its session dropped dials again at once',
  withFakeTimers(async () => {
    const { link, races, scheduled, wifi } = session()
    wifi.cut()
    jest.advanceTimersByTime(WATCH_PING_EVERY_MS + SUSPECT_MS + WATCH_SILENCE_LIMIT_MS)
    races[0].reject(new Error('no address answered'))
    await settle()
    expect(scheduled).toEqual([0])
    link.stop()
  }),
)

test(
  'a session that ran a while and dropped is dialed again at once, on every route; one that dropped right away waits',
  withFakeTimers(async () => {
    const { link, races, scheduled, first } = session()
    jest.advanceTimersByTime(PING_EVERY_MS)
    first.close(new Error('connection reset'))
    expect(scheduled).toEqual([0])
    void (link as unknown as { attempt(): Promise<void> }).attempt()
    expect(races.at(-1)?.failed).toBe('lan')

    const young = new Peer(pair().desktop, 'desktop')
    link.adopt(young, '192.168.1.20')
    young.close(new Error('connection reset'))
    expect(scheduled).toEqual([0, 2000])
    link.stop()
  }),
)

test(
  'a quiet relay session is not joined again in its room, which would end it there, until the phone comes back to the account on a new network',
  withFakeTimers(async () => {
    const { link, races, scheduled, wifi, first, comeBack } = relaySession()
    wifi.cut()
    jest.advanceTimersByTime(WATCH_PING_EVERY_MS + SUSPECT_MS)
    expect(races).toHaveLength(1)
    expect(races[0].hosts).not.toContain(RELAY_HOST)
    expect(first.closed).toBe(false)
    comeBack()
    expect(first.closed).toBe(true)
    expect(races[0].cancel?.aborted).toBe(true)
    races[0].reject(new Error('cancelled'))
    await settle()
    expect(scheduled.at(-1)).toBe(0)
    void (link as unknown as { attempt(): Promise<void> }).attempt()
    expect(races[1]).toMatchObject({ hosts: [RELAY_HOST], failed: 'relay' })
    link.stop()
  }),
)

test(
  'a relay session that answered after the phone came back to the account, even within the same millisecond, is not joined again when it later goes quiet',
  withFakeTimers(async () => {
    const { link, races, wifi, first, comeBack } = relaySession()
    jest.advanceTimersByTime(1_000)
    // The probe goes and is answered at once: the session outlived the phone's reconnect.
    comeBack()
    expect(first.closed).toBe(false)
    wifi.cut()
    jest.advanceTimersByTime(WATCH_PING_EVERY_MS + SUSPECT_MS)
    expect(races).toHaveLength(1)
    expect(races[0].hosts).not.toContain(RELAY_HOST)
    link.stop()
  }),
)

test(
  'a relay session that heard nothing after the phone came back to the account, though it did just before, gets the relay beside it',
  withFakeTimers(async () => {
    const { link, races, wifi, phoneSide, comeBack } = relaySession()
    jest.advanceTimersByTime(1_000)
    phoneSide.send({ t: 'pong', screenOff: false })
    wifi.cut()
    comeBack()
    jest.advanceTimersByTime(WATCH_PING_EVERY_MS + SUSPECT_MS)
    expect(races).toHaveLength(1)
    expect(races[0].hosts).toContain(RELAY_HOST)
    link.stop()
  }),
)

test(
  'after the Wi-Fi failed, Tailscale dials beside it at once and the relay half a second later; with no Tailscale, or after Tailscale failed, the relay goes at once',
  withFakeTimers(async () => {
    /** When each host's dial started, in ms after the race did, over the first second; [connects] connect at once and their handshake stalls. */
    const startedAt = async (hosts: string[], failed: 'lan' | 'tailscale' = 'lan', connects: string[] = []) => {
      const t0 = Date.now()
      const started: Record<string, number> = {}
      const cancel = new AbortController()
      const race = raceHosts<string, string>(
        hosts,
        {
          connect: (host, _ms, signal) =>
            new Promise((resolve, reject) => {
              started[host] = Date.now() - t0
              if (connects.includes(host)) resolve(host)
              signal.addEventListener('abort', () => reject(new Error('cancelled')))
            }),
          handshake: () => new Promise<string>(() => {}),
          destroy: () => {},
        },
        failoverTiming(hosts, failed),
        cancel.signal,
      ).catch((error: Error) => error.message)
      await settle()
      jest.advanceTimersByTime(1000)
      cancel.abort()
      expect(await race).toBe('cancelled')
      return started
    }
    expect(await startedAt(['192.168.1.20', '100.64.0.9', RELAY_HOST])).toEqual({ '192.168.1.20': 0, '100.64.0.9': 0, [RELAY_HOST]: 500 })
    // A Wi-Fi address that connects and then stalls holds nothing back.
    expect(await startedAt(['192.168.1.20', '100.64.0.9', RELAY_HOST], 'lan', ['192.168.1.20'])).toEqual({
      '192.168.1.20': 0,
      '100.64.0.9': 0,
      [RELAY_HOST]: 500,
    })
    expect(await startedAt(['192.168.1.20', RELAY_HOST])).toEqual({ '192.168.1.20': 0, [RELAY_HOST]: 0 })
    expect(await startedAt(['100.64.0.9', RELAY_HOST], 'tailscale')).toEqual({ '100.64.0.9': 0, [RELAY_HOST]: 0 })
  }),
)
