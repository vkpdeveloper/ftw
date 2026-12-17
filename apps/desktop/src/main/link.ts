import { connect, type Socket } from 'node:net'
import { initiate, type ByteStream } from '../core/channel'
import { openRelay, RELAY_HOST, RelayRefused, relayRoom, type RelayAccess, type RelaySocket } from '../core/relay'
import { fingerprint, pairingCode, type KeyPair } from '../core/noise'
import { ReplyCache } from '../core/lean'
import { Peer, type Wire } from '../core/peer'
import type { LivePhone, PathKind } from '../shared/bridge'
import { FEATURES, type DesktopHandshake, type Feature, type Notif, type Platform } from '../shared/protocol'
import { qrProofMatches } from '../core/pairuri'
import {
  dialHosts,
  inSubnets,
  isPrivateV4,
  isRelayed,
  lanAddressesOf,
  localSubnets,
  localV6Prefixes,
  pathOf,
  PHONE_PORT,
  sameTailnetName,
  tailnetNameOf,
  tailnetVia,
  v6Prefix64,
  type Discovery,
  type TailnetVia,
} from './discovery'
import { endpointOf, isUsbHost } from './usb'
import type { PairedPhone } from './store'
import { dialReport, outcomeOf, type DialReport, type RouteResult } from '../shared/routes'
import { ConnectTimes } from '../shared/linktiming'

const DIAL_TIMEOUT_MS = 4000
const MIN_RETRY_MS = 2000
/** A session this old that drops is dialed again at once; a younger one waits [MIN_RETRY_MS], so a phone that keeps closing is not hammered. */
const STEADY_SESSION_MS = 10_000
/** Tailscale dials start a fresh connect this often beside the ones under way ([dialEager]). */
const REDIAL_MS = 500
/**
 * Dials while nothing says the phone is around back off to this. Its coming
 * back is noticed without them: a change of network, a wake, mDNS, the
 * sweep, the tailnet, the cable or Nearby's beacon each dial at once ([PhoneLink.kick], [PhoneLink.discovered]).
 */
export const MAX_RETRY_MS = 15 * 60_000
/**
 * ... and to this while the phone may be around with nothing to say so: seen
 * somewhere but not answering (CalmOS not running on it yet), or last on this
 * Wi-Fi where mDNS has not shown it, so a network that blocks mDNS would not
 * tell of its return.
 */
export const NEAR_RETRY_MS = 2 * 60_000
const PAIR_WINDOW_MS = 2 * 60_000
const MAX_NOTIFICATIONS = 200
/** How long a new Wi-Fi or Tailscale session runs before it moves to a plugged-in cable. */
const USB_SETTLE_MS = 1000
/** A dial over the relay: this long to open the WebSocket, then this long in the room for the phone it called. */
const RELAY_OPEN_MS = 6000
const RELAY_PEER_MS = 8000
/** Pairing over the relay: the phone may be asleep, and opens its pairing window before it comes. */
const RELAY_PAIR_PEER_MS = 20_000
/** Relay connections ping this often, and count as gone with no pong by the next one. */
const RELAY_PING_MS = 30_000

/** What the link needs of the relay: the sign-in (main/relayauth.ts) and the account connection (core/relayaccount.ts). */
export interface RelayLocal {
  /** Where the relay is, the token, and the relay's id for the account; null while signed out. */
  access(): (RelayAccess & { account: string }) | null
  /** The relay turned the token away (401): signed out. */
  refused(): void
  /** The device with this static public key (hex) on the account's device list, while it is connected there. */
  device(key: string): { since: number } | undefined
  /** Calls the phone [to] into the pair's room in [region] on the account connection; false while that is not open. */
  call(to: string, region: string, pair?: boolean): boolean
}

export interface Local {
  key: KeyPair
  name: string
  platform: Platform
  version: string
  /** What this computer offers right now, for `hello.features`. */
  features: () => readonly Feature[]
  relay?: RelayLocal
}

/** Dials [host], then [fallback] if [host] does not answer. */
export async function dialFirst(
  host: string,
  fallback: string | undefined,
  port: number,
  dialer: (host: string, port: number) => Promise<Socket> = dial,
): Promise<{ socket: Socket; host: string }> {
  try {
    return { socket: await dialer(host, port), host }
  } catch (error) {
    if (!fallback || fallback === host) throw error
    return { socket: await dialer(fallback, port), host: fallback }
  }
}

function dial(host: string, port: number, timeoutMs = DIAL_TIMEOUT_MS, signal?: AbortSignal): Promise<Socket> {
  return new Promise((resolve, reject) => {
    if (signal?.aborted) return reject(new Error('cancelled'))
    // A USB address is the port adb forwards to the phone, on this computer.
    const socket = connect(endpointOf(host, port))
    const fail = (error: Error) => {
      clearTimeout(timer)
      signal?.removeEventListener('abort', cancel)
      socket.destroy()
      reject(error)
    }
    const cancel = () => fail(new Error('cancelled'))
    const timer = setTimeout(() => fail(new Error('timed out')), timeoutMs)
    signal?.addEventListener('abort', cancel, { once: true })
    socket.once('connect', () => {
      clearTimeout(timer)
      signal?.removeEventListener('abort', cancel)
      socket.setNoDelay(true)
      socket.setKeepAlive(true, 15_000)
      resolve(socket)
    })
    socket.once('error', fail)
  })
}

/**
 * [dial], with a fresh connect every [REDIAL_MS] beside the ones under way,
 * the first to connect winning. A Tailscale route that just came back (the
 * phone changed networks) then answers the next SYN, not the system's next
 * retry, which can be seconds away. They all end at the one deadline, and a
 * refusal ends it at once.
 */
function dialEager(host: string, port: number, timeoutMs: number, signal: AbortSignal): Promise<Socket> {
  return new Promise((resolve, reject) => {
    if (signal.aborted) return reject(new Error('cancelled'))
    const deadline = Date.now() + timeoutMs
    const others = new AbortController()
    let done = false
    const end = (error: Error | null, socket?: Socket) => {
      if (done) return void socket?.destroy()
      done = true
      clearInterval(again)
      signal.removeEventListener('abort', cancel)
      others.abort()
      if (socket) resolve(socket)
      else reject(error)
    }
    const cancel = () => end(new Error('cancelled'))
    const start = () => dial(host, port, deadline - Date.now(), others.signal).then((socket) => end(null, socket), (error: Error) => end(error))
    signal.addEventListener('abort', cancel, { once: true })
    const again = setInterval(() => {
      if (deadline - Date.now() > REDIAL_MS) void start()
    }, REDIAL_MS)
    void start()
  })
}

/**
 * The relay route: opens the room of this computer and the phone with key
 * [phoneKey] (hex), calls the phone there on the account connection once the
 * relay says where the room is, and waits [peerMs] for it. [pair] asks it to
 * pair. While it waits, [rings] holds a way to call again: a call that went to
 * a connection of the phone's that had just gone is lost.
 */
export function callIntoRoom(
  local: Local,
  phoneKey: string,
  peerMs: number,
  signal: AbortSignal,
  pair = false,
  rings?: Set<() => void>,
): Promise<RelaySocket> {
  const relay = local.relay
  const access = relay?.access()
  if (!relay || !access) return Promise.reject(new Error('signed out of the relay'))
  const room = relayRoom(Buffer.from(phoneKey, 'hex'), local.key.publicKey)
  let ring: (() => void) | undefined
  return openRelay(access, {
    room,
    role: 'computer',
    openMs: RELAY_OPEN_MS,
    peerMs,
    pingMs: RELAY_PING_MS,
    signal,
    onWait: (region) => {
      if (!region) throw new Error('the relay did not say where the room is')
      if (!relay.call(phoneKey, region, pair)) throw new Error('not connected to the account on the relay')
      ring = () => void relay.call(phoneKey, region, pair)
      rings?.add(ring)
    },
  })
    .catch((error: unknown) => {
      if (error instanceof RelayRefused && error.status === 401) relay.refused()
      throw error
    })
    .finally(() => {
      if (ring) rings?.delete(ring)
    })
}

/** The longest wait between dials for a phone that is away ([MAX_RETRY_MS], [NEAR_RETRY_MS]). */
export function retryCapMs(s: {
  /** mDNS, the sweep, the tailnet or the cable sees it. */
  visible: boolean
  /** One of its Wi-Fi addresses is on this computer's network. */
  lanHere: boolean
  /** mDNS showed it since this network came up, so mDNS works for it here. */
  mdnsSeen: boolean
}): number {
  return s.visible || (s.lanHere && !s.mdnsSeen) ? NEAR_RETRY_MS : MAX_RETRY_MS
}

/** The wait after a dial that found nothing, and the one after that: 2 s, doubling, never past [cap]. */
export function retryWaits(retryMs: number, cap: number): { wait: number; next: number } {
  return { wait: Math.min(retryMs, cap), next: Math.min(retryMs * 2, MAX_RETRY_MS) }
}

export interface RaceTiming {
  /** How long each address dials alone before the next one starts too. */
  staggerMs: number
  /** Wi-Fi starts this long after the USB cable at the latest, or as soon as the cable failed. */
  usbAfterMs?: number
  /** Tailscale starts this long after the first Wi-Fi address at the latest, or as soon as every Wi-Fi address failed. */
  tailnetAfterMs: number
  /** Tailscale holds off this long for a Wi-Fi address that answered and is mid-handshake. */
  lanGraceMs: number
  lanConnectMs: number
  tailnetConnectMs: number
  /** The relay starts this long after Tailscale at the latest, or as soon as every other address failed. */
  relayAfterMs?: number
}

export const RACE_TIMING: RaceTiming = {
  staggerMs: 250,
  usbAfterMs: 500,
  tailnetAfterMs: 1000,
  lanGraceMs: 1500,
  lanConnectMs: 2000,
  tailnetConnectMs: 4000,
  relayAfterMs: 1500,
}

/**
 * The race once a route stopped answering under a session: every route at
 * once, the relay half a second after Tailscale so a Tailscale that answers
 * opens no room ([timingFor] starts the relay at once with no Tailscale). A
 * Wi-Fi address that connects gets no head start for its handshake: the
 * Wi-Fi may be what is failing.
 */
export const FAILOVER_TIMING: RaceTiming = { ...RACE_TIMING, usbAfterMs: 0, tailnetAfterMs: 0, lanGraceMs: 0, relayAfterMs: 500 }

/** [FAILOVER_TIMING] once the route [failed] stopped answering: the relay waits for no Tailscale that just failed. */
export function failoverTiming(hosts: string[], failed: PathKind): RaceTiming {
  return timingFor(hosts, () => false, failed === 'tailscale' ? { ...FAILOVER_TIMING, relayAfterMs: 0 } : FAILOVER_TIMING)
}

/**
 * Whether [host] could be the phone right here: the USB cable, an address
 * mDNS saw it at ([seen]), or one inside this computer's own IPv4 subnets or
 * IPv6 /64s. A saved address from another network is not. An address this
 * cannot place (link-local, a typed name) counts as near, so nothing near is
 * ever judged far.
 */
export function nearHost(host: string, seen: string[], subnets: string[], v6: string[]): boolean {
  const path = pathOf(host)
  if (path === 'usb') return true
  if (path === 'tailscale' || path === 'relay') return false
  if (seen.includes(host)) return true
  if (/^\d+\.\d+\.\d+\.\d+$/.test(host)) return inSubnets(host, subnets)
  const prefix = v6Prefix64(host)
  if (prefix && !host.toLowerCase().startsWith('fe80')) return v6.includes(prefix)
  return true
}

/**
 * [timing] for a dial of [hosts]: away from home, where no Wi-Fi or USB
 * address could be the phone ([near]), Tailscale starts at once instead of
 * waiting out [RaceTiming.tailnetAfterMs] for saved addresses that cannot
 * answer, and so does the relay when there is no Tailscale address to go first.
 */
export function timingFor(hosts: string[], near: (host: string) => boolean, timing: RaceTiming = RACE_TIMING): RaceTiming {
  if (hosts.some((h) => (pathOf(h) === 'lan' || pathOf(h) === 'usb') && near(h))) return timing
  const away = { ...timing, tailnetAfterMs: 0 }
  return hosts.some((h) => pathOf(h) === 'tailscale') ? away : { ...away, relayAfterMs: 0 }
}

export interface RaceSteps<S, T> {
  connect(host: string, timeoutMs: number, signal: AbortSignal): Promise<S>
  /** Must call [claim] once the phone's key checks out, before the last handshake message, and give up when it says false. */
  handshake(socket: S, host: string, claim: () => boolean): Promise<T>
  destroy(socket: S): void
}

/**
 * Dials [hosts] side by side with staggered starts, USB cable first, then the
 * same Wi-Fi: each address gets [RaceTiming.staggerMs] alone, a failure
 * starts the next one at once, Wi-Fi waits for the cable a moment
 * ([RaceTiming.usbAfterMs]), Tailscale waits for the Wi-Fi addresses a
 * little longer, and the relay comes last ([RaceTiming.relayAfterMs]). The
 * first handshake to [claim] wins; every other try is dropped before it sends
 * its last handshake message, so the phone only ever sees one session.
 * [signal] calls the race off, unless an address already claimed it.
 */
export function raceHosts<S, T>(
  hosts: string[],
  steps: RaceSteps<S, T>,
  timing: RaceTiming = RACE_TIMING,
  signal?: AbortSignal,
): Promise<{ value: T; host: string }> {
  type Try = { host: string; lan: boolean; usb: boolean; state: 'waiting' | 'dialing' | 'handshaking' | 'failed'; socket?: S; connectedAt: number; abort: AbortController }
  const tries: Try[] = [...new Set(hosts)].map((host) => ({
    host,
    lan: pathOf(host) === 'lan',
    usb: pathOf(host) === 'usb',
    state: 'waiting',
    connectedAt: 0,
    abort: new AbortController(),
  }))
  const usb = tries.filter((t) => t.usb)
  const lan = tries.filter((t) => t.lan)
  const relay = tries.filter((t) => pathOf(t.host) === 'relay')
  const tail = tries.filter((t) => !t.lan && !t.usb && !relay.includes(t))
  // With no cable, Wi-Fi starts at once and everything runs as it did before USB mode.
  const usbAfterMs = usb.length ? (timing.usbAfterMs ?? 0) : 0
  const startedAt = Date.now()
  const lastStart = new Map<Try[], number>()
  let winner: Try | null = null
  let done = false
  let timer: ReturnType<typeof setTimeout> | null = null

  return new Promise((resolve, reject) => {
    const dropOthers = () => {
      if (timer) clearTimeout(timer)
      timer = null
      for (const t of tries) {
        if (t === winner) continue
        t.abort.abort()
        if (t.socket) steps.destroy(t.socket)
      }
    }
    const claim = (t: Try) => () => {
      if (winner || done) return false
      winner = t
      dropOthers()
      return true
    }
    const finish = (error: Error | null, value?: T) => {
      if (done) return
      done = true
      dropOthers()
      if (error || !winner) reject(error ?? new Error('no address answered'))
      else resolve({ value: value as T, host: winner.host })
    }
    const inFlight = (lane: Try[]) => lane.some((t) => t.state === 'dialing' || t.state === 'handshaking')
    const start = (t: Try, lane: Try[]) => {
      t.state = 'dialing'
      lastStart.set(lane, Date.now())
      steps
        .connect(t.host, t.lan || t.usb ? timing.lanConnectMs : timing.tailnetConnectMs, t.abort.signal)
        .then((socket) => {
          if (done || winner) {
            steps.destroy(socket)
            throw new Error('another address answered first')
          }
          t.socket = socket
          t.state = 'handshaking'
          t.connectedAt = Date.now()
          if (t.lan || t.usb) pump()
          return steps.handshake(socket, t.host, claim(t))
        })
        .then(
          (value) => {
            if (winner === t || claim(t)()) finish(null, value)
          },
          (error: unknown) => {
            if (winner === t) return finish(error instanceof Error ? error : new Error(String(error)))
            t.state = 'failed'
            if (t.socket) steps.destroy(t.socket)
            pump()
          },
        )
    }
    const pump = () => {
      if (done || winner) return
      if (timer) clearTimeout(timer)
      timer = null
      if (tries.every((t) => t.state === 'failed')) return finish(new Error('no address answered'))
      const now = Date.now()
      let wake = Infinity
      const advance = (lane: Try[]) => {
        const next = lane.find((t) => t.state === 'waiting')
        if (!next) return
        const last = lastStart.get(lane)
        const due = last === undefined || !inFlight(lane) ? now : last + timing.staggerMs
        if (due <= now) {
          start(next, lane)
          if (lane.some((t) => t.state === 'waiting')) wake = Math.min(wake, now + timing.staggerMs)
        } else {
          wake = Math.min(wake, due)
        }
      }
      advance(usb)
      const usbSpent = usb.every((t) => t.state === 'failed')
      // The cable is the fastest route: Wi-Fi gives it a head start, and goes at once when it failed (unplugged).
      const lanDue = usbSpent ? now : startedAt + usbAfterMs
      if (lan.some((t) => t.state === 'waiting')) {
        if (lanDue <= now) advance(lan)
        else wake = Math.min(wake, lanDue)
      }
      const lanSpent = lan.every((t) => t.state === 'failed')
      const tailnetDue = lanSpent && usbSpent ? now : startedAt + usbAfterMs + timing.tailnetAfterMs
      // A Wi-Fi or USB address that answered is the phone right here: give its handshake a moment before Tailscale races it.
      const graceUntil = Math.max(0, ...[...usb, ...lan].filter((t) => t.state === 'handshaking').map((t) => t.connectedAt + timing.lanGraceMs))
      const tailnetOpen = Math.max(tailnetDue, graceUntil)
      if (tail.some((t) => t.state === 'waiting')) {
        if (tailnetOpen <= now) advance(tail)
        else wake = Math.min(wake, tailnetOpen)
      }
      const othersSpent = usbSpent && lanSpent && tail.every((t) => t.state === 'failed')
      const relayDue = othersSpent ? now : startedAt + usbAfterMs + timing.tailnetAfterMs + (timing.relayAfterMs ?? 0)
      const relayOpen = Math.max(relayDue, graceUntil)
      if (relay.some((t) => t.state === 'waiting')) {
        if (relayOpen <= now) advance(relay)
        else wake = Math.min(wake, relayOpen)
      }
      if (wake !== Infinity) timer = setTimeout(pump, Math.max(0, wake - now))
    }
    const cancel = () => {
      if (!winner) finish(new Error('cancelled'))
    }
    if (signal?.aborted) return cancel()
    signal?.addEventListener('abort', cancel, { once: true })
    pump()
  })
}

function parseJson(bytes: Buffer): Record<string, unknown> {
  try {
    const value: unknown = JSON.parse(bytes.toString('utf8'))
    return value && typeof value === 'object' ? (value as Record<string, unknown>) : {}
  } catch {
    return {}
  }
}

const handshakePayload = (local: Local, mode: DesktopHandshake['mode'], qr?: true): Buffer =>
  Buffer.from(JSON.stringify({ name: local.name, platform: local.platform, mode, qr } satisfies DesktopHandshake))

export const QR_MISMATCH = 'Not the phone that scanned the code'

/** The phone answered, but its Pair a computer page is not open. Named as the phone names it. */
export const PAIRING_NOT_OPEN = 'Open Pair a computer in CalmOS on your phone, then try again.'

/** Over the relay the phone came to the room without opening pairing for this computer. */
export const RELAY_PAIRING_CLOSED = 'Pairing did not open on the phone. Try again.'

/** Whether [host] is an IPv4 address on the /24 of one of [localAddresses]; non-IPv4 hosts count as reachable. */
export function onLocalSubnet(host: string, localAddresses: string[]): boolean {
  const prefix = (a: string) => (/^\d+\.\d+\.\d+\.\d+$/.test(a) ? a.split('.').slice(0, 3).join('.') : null)
  const want = prefix(host)
  if (!want) return true
  return localAddresses.some((a) => prefix(a) === want)
}

/** How long a move to the same Wi-Fi that did not answer is not tried again at the same addresses. */
export const LAN_RETRY_MS = 2 * 60_000

/** How long a share waits for its session to move to the same Wi-Fi first ([PhoneLink.preferLan]). */
export const PRE_SHARE_WAIT_MS = 1_200

/**
 * The phone's own Wi-Fi addresses from its hello, or from the `lan` it sends
 * when they change (`lan`, newer phones): an empty list for a phone with no
 * Wi-Fi, null for a phone that does not say. Private IPv4 only, at most 4.
 */
export function phoneLanOf(hello: Wire): string[] | null {
  if (!Array.isArray(hello.lan)) return null
  return [...new Set(hello.lan.filter((a): a is string => typeof a === 'string' && isPrivateV4(a)))].slice(0, 4)
}

/** Where the phone's own Wi-Fi is: on this computer's network, another one, none at all; null for a phone that does not say. */
export type PhoneWifi = 'here' | 'elsewhere' | 'none'

export function emptyLive(phone: PairedPhone): LivePhone {
  return {
    id: phone.id,
    name: phone.name,
    connected: false,
    path: phone.lastPath,
    features: [],
    appearance: null,
    device: null,
    media: null,
    liveUpdates: [],
    deep: null,
    profile: null,
    call: null,
    otp: null,
    notifications: [],
    sync: {},
    recentCalls: [],
  }
}

/** Applies a phone event to the live state. Returns false for events that are not state. */
export function reduceLive(live: LivePhone, message: Wire): boolean {
  const { t: _t, ...fields } = message
  switch (message.t) {
    case 'hello': {
      const features = Array.isArray(message.features) ? message.features : []
      live.features = features.filter((f): f is Feature => (FEATURES as readonly string[]).includes(String(f)))
      return true
    }
    case 'appearance':
      live.appearance = fields as unknown as LivePhone['appearance']
      return true
    case 'device.status':
      live.device = fields as unknown as LivePhone['device']
      return true
    case 'media.state':
      live.media = message.title || message.playing ? (fields as unknown as LivePhone['media']) : null
      return true
    case 'live.state':
      live.liveUpdates = Array.isArray(message.items) ? (message.items as LivePhone['liveUpdates']) : []
      return true
    case 'deep.state':
      live.deep = fields as unknown as LivePhone['deep']
      return true
    case 'profile.state':
      live.profile = fields as unknown as LivePhone['profile']
      return true
    case 'call.state':
      live.call = message.state === 'idle' ? null : (fields as unknown as LivePhone['call'])
      return true
    case 'otp':
      live.otp = fields as unknown as LivePhone['otp']
      return true
    case 'notif.posted': {
      const notif = fields as unknown as Notif
      if (typeof notif.key !== 'string') return true
      live.notifications = [notif, ...live.notifications.filter((n) => n.key !== notif.key)].slice(0, MAX_NOTIFICATIONS)
      return true
    }
    case 'notif.removed':
      live.notifications = live.notifications.filter((n) => n.key !== message.key)
      return true
    default:
      return false
  }
}

export interface LinkHooks {
  /** A phone message that is not a reply. Called after state is reduced. */
  onMessage(link: PhoneLink, message: Wire): void
  /** Every hello: the first after connecting, and again when the phone's features change. */
  onConnected(link: PhoneLink, hello: Wire): void
  /** The session on [peer] ended. */
  onDisconnected(link: PhoneLink, peer: Peer): void
  onChange(): void
  onUnpaired(link: PhoneLink): void
  onPhoneUpdated(phone: PairedPhone): void
  /** Tailscale names other paired phones hold, so this phone never dials them. */
  tailnetNamesOfOthers?(link: PhoneLink): Set<string>
  /**
   * Whether the session on [peer] is in the middle of something a route
   * change would end: a screen share or its consent prompt, a recording, the
   * live camera. The phone stops those when their session closes, so a move
   * to a better route waits until this says false. Failures never wait.
   */
  busy?(link: PhoneLink, peer: Peer): boolean
  /** A move to a better route was held back because the session was busy ([PhoneLink.releaseHeld] makes it later). */
  onHeld?(link: PhoneLink): void
}

/** Keeps one paired phone connected: dials every known address, backs off, reconnects. */
export class PhoneLink {
  peer: Peer | null = null
  live: LivePhone
  /** How the current session began, for the connect notice. */
  session = { justPaired: false, awaySince: null as number | null }
  /** When the last session in this run ended. */
  private lostAt: number | null = null
  /** How long dials, moves and failovers took this run, for Copy stats ([ConnectTimes]). */
  readonly connects = new ConnectTimes()
  /** When the next dial is due while away; null while connected or dialing. */
  nextTry: number | null = null
  /** This phone's last lists, kept across its connections so a list asked again can come back as `same`. */
  private readonly replies = new ReplyCache()
  /** How the last dial that found nothing went on each route, for Home while away; null once connected. */
  lastDial: DialReport | null = null
  private retryMs = MIN_RETRY_MS
  private timer: ReturnType<typeof setTimeout> | null = null
  private attempting = false
  private stopped = false
  /** The address the current session runs over. */
  private host: string | null = null
  private rerouting = false
  /** News that asked for a [reroute] while a move or a failover ran: this computer's addresses then. It runs once that one ends. */
  private rerouteNext: string[] | null = null
  /** Calls off the failover under way ([failOver]), once the session it would replace answers again. */
  private failover: AbortController | null = null
  /** The route of a session that just dropped, which may be gone: the next dial goes on every route at once ([failoverTiming]). */
  private dropped: PathKind | null = null
  /** Calls the phone again for each relay try waiting in its room ([callIntoRoom]). */
  private readonly rings = new Set<() => void>()
  /** A kick came in while a dial was running: dial again right after it. */
  private again = false
  /** Whether discovery saw this phone last time it changed. */
  private visible = false
  /** Whether this phone was on the USB cable last time discovery changed. */
  private plugged = false
  /** A move to a better route waits for the session to stop being busy ([LinkHooks.busy]). */
  private held = false
  /** The phone's own Wi-Fi addresses, from its last hello or `lan` ([phoneLanOf]); null while it has not said. */
  phoneLan: string[] | null = null
  /** The last move to the same Wi-Fi that found nothing there: its addresses, and when. */
  private lanFailed: { key: string; at: number } | null = null
  /** The same for a move from the relay to Tailscale. */
  private tailFailed: { key: string; at: number } | null = null
  /** The relay account the phone's last hello named (`relay`); null when it named none. */
  private phoneRelay: string | null = null
  /** When the phone's account connection opened, as last seen in the device list ([accountChanged]); undefined while it is not on it. */
  private accountSince: number | undefined
  /**
   * The session when [accountSince] last changed (the phone came back to the
   * account, most likely on a new network), and how much had come in over it
   * then ([Peer.inputs]).
   */
  private accountChange: { peer: Peer; inputs: number } | null = null

  constructor(
    public phone: PairedPhone,
    private readonly local: Local,
    private readonly discovery: Discovery,
    private readonly hooks: LinkHooks,
  ) {
    this.live = emptyLive(phone)
    this.accountSince = local.relay?.device(phone.publicKey)?.since
  }

  start() {
    this.schedule(0)
  }

  /** Network changed or the computer woke: try again now. */
  kick() {
    if (this.peer || this.stopped) return
    this.retryMs = MIN_RETRY_MS
    if (this.attempting) this.again = true
    else this.schedule(0)
  }

  /** Discovery changed. A phone that just turned up on the Wi-Fi or the tailnet is dialed now, not when the backoff says. */
  discovered() {
    const id = this.phone.id
    const plugged = this.usbHosts().length > 0
    const visible =
      plugged ||
      this.discovery.lanPhones().some((p) => p.fingerprint === id) ||
      this.discovery.tailnetPhones().some((p) => p.fingerprint === id || sameTailnetName(p.dnsName, this.phone.tailscaleName))
    // Plugging in counts as turning up even when the phone was already seen on the Wi-Fi.
    const appeared = (visible && !this.visible) || (plugged && !this.plugged)
    this.visible = visible
    this.plugged = plugged
    if (appeared) this.kick()
  }

  /** The address the session runs over, while connected. */
  get sessionHost(): string | null {
    return this.peer ? this.host : null
  }

  /** The phone's last hello said it is signed in to the relay with another Google account than this computer. */
  get relayOtherAccount(): boolean {
    const mine = this.local.relay?.access()?.account
    return !!mine && this.phoneRelay !== null && this.phoneRelay !== mine
  }

  /**
   * Signing in to the relay or out of it: the phone hears of it in a new
   * hello; signed in, the phone is dialed now; signed out, a session on the
   * relay ends.
   */
  relayChanged() {
    this.sayHello()
    if (this.local.relay?.access()) return this.kick()
    if (this.peer && this.host === RELAY_HOST) this.peer.close(new Error('signed out of the relay'))
  }

  /**
   * The account's device list changed. A phone that came onto it is dialed
   * now, on every route: it came on the relay, came back to it (a new
   * network, a wake: its `since` changed), or this computer's own connection
   * came back, whose list was empty while it was down. A phone with a
   * session most likely changed networks, so the session is checked now
   * ([Peer.probe]), and a relay session that already stopped answering is
   * dropped and dialed again at once. Relay tries still waiting call the
   * phone again, since their call may have gone to a connection that was
   * going away; the phone takes a second call for a room it is joining as
   * the same one.
   */
  accountChanged() {
    for (const ring of this.rings) ring()
    const since = this.local.relay?.device(this.phone.publicKey)?.since
    const before = this.accountSince
    this.accountSince = since
    if (since === undefined || since === before) return
    this.accountChange = this.peer ? { peer: this.peer, inputs: this.peer.inputs } : null
    if (this.peer?.quiet && this.host === RELAY_HOST) {
      this.failover?.abort()
      this.peer.close(new Error('no reply'))
    } else this.peer?.probe()
    this.kick()
  }

  /** The relay is a route only while signed in and the phone is on the account's device list: it could not answer a call otherwise. */
  private get onRelay(): boolean {
    return !!this.local.relay?.access() && !!this.local.relay.device(this.phone.publicKey)
  }

  /** Whether the session runs over Tailscale through a relay (DERP), not directly, as Tailscale last said. */
  get relayed(): boolean {
    const host = this.sessionHost
    if (!host || pathOf(host) !== 'tailscale') return false
    return isRelayed(this.discovery.tailnetPhones().find((p) => p.ip.toLowerCase() === host.toLowerCase()))
  }

  /**
   * Whether the session runs over Tailscale directly to the phone's address on
   * this computer's own network (Tailscale's `CurAddr`), as Tailscale last said:
   * the phone is on the same Wi-Fi, but the session still goes through Tailscale.
   */
  get tailnetOnLan(): boolean {
    return this.tailnetVia === 'lan'
  }

  /** Where Tailscale reaches the phone for a session over Tailscale ([tailnetVia]); null for any other session. */
  get tailnetVia(): TailnetVia | null {
    const host = this.sessionHost
    if (!host || pathOf(host) !== 'tailscale') return null
    return tailnetVia(this.tailnetPeer(host), localSubnets(), localV6Prefixes())
  }

  /** This phone's own tailnet peer, at [host] or by its name. */
  private tailnetPeer(host = this.host) {
    const peers = this.discovery.tailnetPhones()
    return (
      peers.find((p) => !!host && p.ip.toLowerCase() === host.toLowerCase()) ??
      peers.find((p) => p.fingerprint === this.phone.id || sameTailnetName(p.dnsName, this.phone.tailscaleName))
    )
  }

  /** Where the phone's own Wi-Fi is, as its last hello said ([phoneLan]), against this computer's own subnets. */
  phoneWifi(localAddresses: string[]): PhoneWifi | null {
    if (this.phoneLan === null) return null
    if (!this.phoneLan.length) return 'none'
    return this.phoneLan.some((a) => onLocalSubnet(a, localAddresses)) ? 'here' : 'elsewhere'
  }

  /** The last move to the same Wi-Fi was dialed and nothing answered there (a network that keeps devices apart, a firewall). */
  get lanRefused(): boolean {
    return this.lanFailed !== null && Date.now() - this.lanFailed.at < LAN_RETRY_MS
  }

  /**
   * The phone's addresses on this computer's own network, as anything here
   * knows them: what mDNS or the sweep sees now, where Tailscale reaches it
   * directly on this network, and the Wi-Fi addresses the phone itself said.
   * The handshake checks the phone's key, so a wrong one only fails.
   */
  private lanRoutes(localAddresses: string[]): string[] {
    // Only addresses discovery sees this phone at right now; old ones may be another network's.
    const seen = this.discovery
      .lanPhones()
      .filter((p) => p.fingerprint === this.phone.id)
      .flatMap((p) => p.addresses)
    const peer = this.tailnetPeer()
    const near = peer ? lanAddressesOf(peer, localSubnets(), localV6Prefixes()) : []
    const own = this.phoneLan ?? []
    return [...new Set([...seen, ...near, ...own])].filter((h) => pathOf(h) === 'lan' && onLocalSubnet(h, localAddresses))
  }

  /** Whether a move to a better route waits for a share, recording or live camera to end. */
  get routeHeld(): boolean {
    return this.held && this.peer !== null
  }

  /** Whether the session on [peer] is busy with something a move would end. */
  private busy(peer: Peer): boolean {
    return this.hooks.busy?.(this, peer) === true
  }

  /**
   * Makes the move that waited for the session to stop being busy, once it
   * has, if that route is still the better one. Cheap to call often.
   */
  releaseHeld(localAddresses: string[]) {
    const peer = this.peer
    if (!this.held || !peer || this.rerouting) return
    if (this.busy(peer)) return
    this.held = false
    void this.reroute(localAddresses)
  }

  private hold() {
    this.held = true
    this.hooks.onHeld?.(this)
  }

  /** This phone's forwarded USB address, while it is plugged in and its key was read there. */
  private usbHosts(): string[] {
    return this.discovery
      .usbPhones()
      .filter((p) => p.fingerprint === this.phone.id)
      .map((p) => p.host)
  }

  /**
   * The computer's networks or the phones it sees changed. A USB session
   * whose cable was pulled is dropped now, so the next dial (right away) goes
   * over Wi-Fi. A Wi-Fi or Tailscale session moves to the cable once the
   * phone is plugged in. A same-Wi-Fi session whose network this computer has
   * left is dropped now, not after a minute of silence, so the next dial goes
   * over Tailscale. A Tailscale session moves to the same Wi-Fi once the
   * phone is found there, which is faster. Either way the new route is dialed
   * and checked like any reconnect. The two moves are a choice, not a
   * failure: while the session is busy ([LinkHooks.busy]) they wait, and
   * [releaseHeld] makes them once it is not.
   *
   * [fresh] news (this computer changed networks, the phone's Wi-Fi changed)
   * dials addresses that did not answer a moment ago too, and runs once a
   * move or failover under way ends, since that began before the news.
   */
  async reroute(localAddresses: string[], fresh = false) {
    const peer = this.peer
    const host = this.host
    if (!peer || !host || this.stopped) return
    if (this.rerouting) {
      if (fresh) this.rerouteNext = localAddresses
      return
    }
    // What did not answer before the news may now, also once a move held for a share is made.
    if (fresh) {
      this.lanFailed = null
      this.tailFailed = null
    }
    const usb = this.usbHosts()
    if (pathOf(host) === 'usb') {
      if (!usb.includes(host)) peer.close(new Error('unplugged'))
      return
    }
    if (usb.length) {
      await this.move(peer, usb, 'moved to the USB cable')
      if (this.peer !== peer) return
    }
    if (pathOf(host) === 'lan') {
      if (!onLocalSubnet(host, localAddresses)) peer.close(new Error('left that network'))
      return
    }
    const lanHosts = this.lanRoutes(localAddresses)
    // The same addresses that did not answer a moment ago are not dialed again and again.
    const key = [...lanHosts].sort().join(',')
    if (lanHosts.length && !(this.lanFailed?.key === key && Date.now() - this.lanFailed.at < LAN_RETRY_MS)) {
      const outcome = await this.move(peer, lanHosts, 'moved to the same Wi-Fi')
      if (outcome === 'failed') this.lanFailed = { key, at: Date.now() }
      else if (outcome === 'moved') this.lanFailed = null
      if (outcome !== 'failed') return
    }
    // From the relay, Tailscale is the better route too, once the phone is seen on the tailnet.
    if (pathOf(host) !== 'relay' || this.peer !== peer || !this.tailnetPeer()) return
    const tailHosts = this.hosts().filter((h) => pathOf(h) === 'tailscale')
    const tailKey = [...tailHosts].sort().join(',')
    if (!tailHosts.length || (this.tailFailed?.key === tailKey && Date.now() - this.tailFailed.at < LAN_RETRY_MS)) return
    const outcome = await this.move(peer, tailHosts, 'moved to Tailscale')
    if (outcome === 'failed') this.tailFailed = { key: tailKey, at: Date.now() }
    else if (outcome === 'moved') this.tailFailed = null
  }

  /**
   * Before a share starts: a Tailscale session moves to the same Wi-Fi first
   * when the phone is known to be there, since a share holds the session
   * where it is until it ends. Waits at most [waitMs]; a move that takes
   * longer is dropped once the share starts, as any move is.
   */
  async preferLan(localAddresses: string[], waitMs = PRE_SHARE_WAIT_MS): Promise<void> {
    const host = this.sessionHost
    if (!host || (pathOf(host) !== 'tailscale' && pathOf(host) !== 'relay') || !this.lanRoutes(localAddresses).length) return
    let timer: ReturnType<typeof setTimeout> | undefined
    const late = new Promise<void>((resolve) => (timer = setTimeout(resolve, waitMs)))
    await Promise.race([this.reroute(localAddresses), late])
    clearTimeout(timer)
  }

  /**
   * Dials [hosts] beside the session on [peer], and moves to the new one when
   * it answers. A busy session is not moved: the move waits ([releaseHeld]).
   */
  private async move(peer: Peer, hosts: string[], why: string): Promise<'moved' | 'held' | 'failed' | 'skipped'> {
    if (this.rerouting) return 'skipped'
    if (this.busy(peer)) {
      this.hold()
      return 'held'
    }
    this.rerouting = true
    const dialAt = Date.now()
    try {
      const next = await this.race(hosts).catch(() => null)
      if (!next) return 'failed'
      if (this.peer !== peer || this.stopped) {
        next.value.close()
        return 'skipped'
      }
      // A share may have started while the new route was dialed.
      if (this.busy(peer)) {
        next.value.close()
        this.hold()
        return 'held'
      }
      peer.close(new Error(why))
      this.connects.add({ kind: 'move', path: pathOf(next.host), ms: Date.now() - dialAt })
      this.adopt(next.value, next.host)
      return 'moved'
    } finally {
      this.rerouting = false
      // The session went quiet while this dialed, and [failOver] waited for it: it starts now.
      if (this.peer === peer && peer.quiet) void this.failOver(peer)
      else this.rerouteAfter()
    }
  }

  /** Runs the [reroute] that news asked for while a move or a failover ran ([rerouteNext]). */
  private rerouteAfter() {
    const addresses = this.rerouteNext
    this.rerouteNext = null
    if (addresses && this.peer) void this.reroute(addresses, true)
  }

  /**
   * The session on [peer] went quiet ([Peer.onQuiet]): every route is dialed
   * beside it at once ([FAILOVER_TIMING]), and the first to answer takes over
   * if the session is still quiet then, so a phone that left the Wi-Fi is
   * reached over Tailscale or the relay in a second or two. A session that
   * answers first stays, and the dials are called off. A quiet session is of
   * no use, so unlike [move] this never waits for one that is busy.
   */
  private async failOver(peer: Peer) {
    const host = this.host
    if (this.peer !== peer || host === null || this.stopped || this.rerouting) return
    this.rerouting = true
    const failover = new AbortController()
    this.failover = failover
    // Joining the room again ends a relay session there: that is dialed beside only once the phone came back to the
    // account (on a new network) and nothing came in over the session since, so the session is gone anyway.
    const change = this.accountChange
    const silentSince = change?.peer === peer && peer.inputs === change.inputs
    const sameRoom = host === RELAY_HOST && !silentSince
    const hosts = this.hosts().filter((h) => !(sameRoom && h === RELAY_HOST))
    const dialAt = Date.now()
    try {
      const next = await this.race(hosts, undefined, pathOf(host), failover.signal).catch(() => null)
      if (!next) return
      const replaced = this.peer !== peer && this.peer !== null
      if (this.stopped || replaced || (this.peer === peer && !peer.quiet)) {
        next.value.close()
        return
      }
      if (this.peer === peer) peer.close(new Error('no reply'))
      this.connects.add({ kind: 'failover', path: pathOf(next.host), ms: Date.now() - dialAt })
      this.adopt(next.value, next.host)
    } finally {
      this.rerouting = false
      this.failover = null
      // The session closed while this dialed and nothing answered: dial as after any drop.
      if (!this.peer && !this.stopped) this.schedule(0)
      this.rerouteAfter()
    }
  }

  stop() {
    this.stopped = true
    if (this.timer) clearTimeout(this.timer)
    this.peer?.close()
  }

  private schedule(delay: number) {
    if (this.timer) clearTimeout(this.timer)
    this.nextTry = Date.now() + delay
    this.timer = setTimeout(() => {
      this.nextTry = null
      // Home words a dial under way as "Trying now" (nextTry null): publish it as it starts, not only when it ends.
      if (!this.attempting && !this.peer && !this.stopped) this.hooks.onChange()
      void this.attempt()
    }, delay)
    if (delay > 0) this.hooks.onChange()
  }

  private hosts(): string[] {
    const lan = this.discovery
      .lanPhones()
      .filter((p) => p.fingerprint === this.phone.id)
      .flatMap((p) => p.addresses)
    // The phone's own Wi-Fi addresses, where they are on this computer's network: found even where mDNS is blocked.
    const subnets = localSubnets()
    const own = (this.phoneLan ?? []).filter((a) => inSubnets(a, subnets))
    const hosts = dialHosts(
      this.phone,
      [...lan, ...own],
      this.discovery.tailnetPhones(),
      this.hooks.tailnetNamesOfOthers?.(this) ?? new Set(),
      this.usbHosts(),
      subnets,
      localV6Prefixes(),
    )
    // The relay last: it works anywhere the phone is on the account.
    return this.onRelay ? [...hosts, RELAY_HOST] : hosts
  }

  private async attempt() {
    // A failover under way dials every route already, and dials again when it ends with nothing ([failOver]).
    if (this.attempting || this.peer || this.stopped || this.failover) return
    this.attempting = true
    this.again = false
    const failed = this.dropped
    this.dropped = null
    try {
      const hosts = this.hosts()
      const seen = this.seenOn()
      const outcomes = new Map<string, Exclude<RouteResult, 'none'>>()
      const dialAt = Date.now()
      const won = await this.race(hosts, outcomes, failed).catch(() => null)
      if (!won) this.lastDial = dialReport(hosts.map((host) => ({ path: pathOf(host), outcome: outcomes.get(host) })), seen, Date.now())
      if (won && (this.peer || this.stopped)) {
        won.value.close()
        return
      }
      if (won) {
        const now = Date.now()
        this.connects.add({ kind: 'dial', path: pathOf(won.host), ms: now - dialAt, ...(this.lostAt !== null ? { awayMs: now - this.lostAt } : {}) })
        this.adopt(won.value, won.host)
        return
      }
      if (this.again) return this.schedule(0)
      const { wait, next } = retryWaits(this.retryMs, this.retryCap())
      this.schedule(wait)
      this.retryMs = next
    } finally {
      this.attempting = false
    }
  }

  private retryCap(): number {
    const subnets = localSubnets()
    const v6 = localV6Prefixes()
    const saved = [...this.phone.addresses, ...(this.phoneLan ?? [])].filter((a) => pathOf(a) === 'lan')
    return retryCapMs({
      visible: Object.values(this.seenOn()).some(Boolean),
      lanHere: saved.some((a) => nearHost(a, [], subnets, v6)),
      mdnsSeen: !!this.discovery.mdnsSaw?.(this.phone.id),
    })
  }

  /** Where the phone was seen when a dial begins: mDNS or the sweep, the tailnet, the cable. */
  private seenOn(): Record<PathKind, boolean> {
    const id = this.phone.id
    return {
      lan: this.discovery.lanPhones().some((p) => p.fingerprint === id),
      tailscale: this.discovery.tailnetPhones().some((p) => p.fingerprint === id || sameTailnetName(p.dnsName, this.phone.tailscaleName)),
      usb: this.usbHosts().length > 0,
      relay: false,
    }
  }

  /**
   * [outcomes] collects how each address that failed ended, for [lastDial].
   * [failed]: the route that just failed, so none goes first ([failoverTiming]).
   * [cancel] calls the race off.
   */
  private race(
    hosts: string[],
    outcomes?: Map<string, Exclude<RouteResult, 'none'>>,
    failed: PathKind | null = null,
    cancel?: AbortSignal,
  ): Promise<{ value: Peer; host: string }> {
    const seen = this.discovery
      .lanPhones()
      .filter((p) => p.fingerprint === this.phone.id)
      .flatMap((p) => p.addresses)
    const subnets = localSubnets()
    const v6 = localV6Prefixes()
    const timing = failed ? failoverTiming(hosts, failed) : timingFor(hosts, (host) => nearHost(host, seen, subnets, v6))
    const connect = (host: string, timeoutMs: number, signal: AbortSignal): Promise<ByteStream> => {
      if (host === RELAY_HOST) return callIntoRoom(this.local, this.phone.publicKey, RELAY_PEER_MS, signal, false, this.rings)
      if (pathOf(host) === 'tailscale') return dialEager(host, PHONE_PORT, timeoutMs, signal)
      return dial(host, PHONE_PORT, timeoutMs, signal)
    }
    return raceHosts<ByteStream, Peer>(hosts, {
      connect: (host, timeoutMs, signal) =>
        connect(host, timeoutMs, signal).catch((error: unknown) => {
          outcomes?.set(host, outcomeOf('connect', error))
          throw error
        }),
      handshake: async (socket, host, claim) => {
        try {
          return await this.connectOn(socket, claim)
        } catch (error) {
          outcomes?.set(host, outcomeOf('handshake', error))
          throw error
        }
      },
      destroy: (socket) => socket.destroy(),
    }, timing, cancel)
  }

  /** Runs the handshake as the initiator on [socket], and checks the phone's key. */
  private async connectOn(socket: ByteStream, claim: () => boolean): Promise<Peer> {
    const { channel } = await initiate(socket, this.local.key, (_payload, remoteStatic) => {
      if (fingerprint(remoteStatic) !== this.phone.id || remoteStatic.toString('hex') !== this.phone.publicKey) {
        throw new Error('a different phone answered')
      }
      if (!claim()) throw new Error('another address answered first')
      return handshakePayload(this.local, 'connect')
    })
    return new Peer(channel, 'desktop')
  }

  /** Takes over a connected peer, from a dial or straight from pairing. */
  adopt(peer: Peer, host: string, early: Wire[] = [], justPaired = false) {
    const startedAt = Date.now()
    this.peer = peer
    this.lastDial = null
    this.held = false
    this.dropped = null
    this.session = { justPaired, awaySince: this.lostAt }
    this.nextTry = null
    this.retryMs = MIN_RETRY_MS
    const path = pathOf(host)
    this.host = host
    this.phone = {
      ...this.phone,
      lastSeen: Date.now(),
      lastPath: path,
      // A USB address is a forward that ends with the cable, and the relay is no address: neither is kept.
      addresses: isUsbHost(host) || host === RELAY_HOST ? this.phone.addresses : [host, ...this.phone.addresses.filter((a) => a !== host)].slice(0, 6),
      // Reached over the tailnet: remember the phone's Tailscale name, so its next address is found too.
      tailscaleName: tailnetNameOf(host, this.discovery.tailnetPhones()) ?? this.phone.tailscaleName,
    }
    this.hooks.onPhoneUpdated(this.phone)
    this.live = { ...emptyLive(this.phone), sync: this.live.sync, connected: true, path }
    peer.replies = this.replies
    peer.onMessage = (message) => {
      if (message.t === 'unpair') {
        this.hooks.onUnpaired(this)
        return
      }
      if (message.t === 'hello') this.phoneRelay = typeof message.relay === 'string' ? message.relay : null
      if (message.t === 'hello' || message.t === 'lan') this.phoneLan = phoneLanOf(message)
      // `lan` is not live state, but the delay panel says where the phone's Wi-Fi is.
      if (reduceLive(this.live, message) || message.t === 'lan') this.hooks.onChange()
      if (message.t === 'hello') this.hooks.onConnected(this, message)
      this.hooks.onMessage(this, message)
    }
    peer.onClose = () => {
      this.peer = null
      this.held = false
      this.lostAt = Date.now()
      this.hooks.onDisconnected(this, peer)
      this.phone = { ...this.phone, lastSeen: Date.now() }
      this.hooks.onPhoneUpdated(this.phone)
      this.live = { ...this.live, connected: false, call: null, media: null, liveUpdates: [] }
      this.hooks.onChange()
      if (this.stopped) return
      this.dropped = path
      // A failover under way takes over: it adopts what answers, or dials again when it ends.
      if (this.failover) return
      // A pulled cable, a phone screen share waiting to be taken back, or a session that ran a while: dial now, not after the usual pause.
      const steady = Date.now() - startedAt >= STEADY_SESSION_MS
      this.schedule(path === 'usb' || peer.live || steady ? 0 : MIN_RETRY_MS)
    }
    peer.onQuiet = (quiet) => {
      if (this.peer !== peer) return
      if (quiet) void this.failOver(peer)
      else this.failover?.abort()
    }
    this.sayHello()
    for (const message of early) peer.onMessage(message)
    this.hooks.onChange()
    // Connected another way (or just paired) while plugged in: move to the cable once this session settled.
    if (path !== 'usb' && this.usbHosts().length) {
      setTimeout(() => {
        if (this.peer === peer && !this.stopped) void this.move(peer, this.usbHosts(), 'moved to the USB cable')
      }, USB_SETTLE_MS)
    }
  }

  /** Sends hello again, so the phone learns a feature changed. */
  sayHello() {
    const relay = this.local.relay?.access()?.account
    this.peer?.send({ t: 'hello', v: 1, app: this.local.version, features: [...this.local.features()], ...(relay ? { relay } : {}) })
  }

  /** Keeps lastSeen fresh while connected. */
  touch() {
    if (this.peer) this.phone = { ...this.phone, lastSeen: Date.now() }
  }
}

export interface PairTarget {
  name: string
  host: string
  port: number
  tailscaleName?: string
  /** Tried when [host] does not answer, such as the phone's Tailscale address after it left the Wi-Fi. */
  fallbackHost?: string
  /**
   * Pairs over the relay first, with the phone that has this static public
   * key (hex) on the account's device list: the pair's room, a `call` with
   * `pair`, and a handshake that must prove this key. When the relay fails,
   * [host] is dialed, unless it is the relay.
   */
  relayKey?: string
}

export interface PairResult {
  phone: PairedPhone
  peer: Peer
  host: string
  /** Messages that arrived right behind pair.ok, before the link took over. */
  early: Wire[]
}

/** How a pairing waits for the person, once both sides can show the code. */
export interface PairAsk {
  code: string
  phoneName: string
  /** When the phone closes its pairing window, as far as the computer knows. */
  until: number
  /** The person confirms on the computer ([PairingAttempt.approve]); otherwise on the phone. */
  here: boolean
}

/**
 * Dials a phone in pair mode. [onCode] fires once both sides can show the
 * code; the promise settles on pair.ok, pair.no, cancel or the 2-minute limit.
 * The phone confirms, as in code pairing, unless the computer is to: with
 * [qrSecret] (it pairs only the phone that scanned this computer's QR code,
 * which proves it in msg 2), or over the relay when the phone's msg 2 says
 * `confirm: "computer"` (the phone asked to pair). Then [approve] sends the
 * computer's pair.ok once the person clicks Pair, and only the phone's pair.ok
 * in answer settles it.
 */
export class PairingAttempt {
  private peer: Peer | null = null
  private socket: ByteStream | null = null
  private cancelled = false
  private readonly abort = new AbortController()
  /** The address that answered: the target's host, its fallback, or the relay. */
  private host: string
  /** The person confirms here, not on the phone. */
  private here = false
  /** The person clicked Pair on the computer. */
  private approved = false
  private settle: ((error: Error | null) => void) | null = null

  constructor(
    private readonly local: Local,
    readonly target: PairTarget,
    private readonly qrSecret?: Buffer,
  ) {
    this.host = target.relayKey ? RELAY_HOST : target.host
  }

  /** The relay for a phone on the account; when that fails, the addresses the phone was found on, if any. */
  private async connect(): Promise<ByteStream> {
    const phoneKey = this.target.relayKey
    if (phoneKey) {
      try {
        return await callIntoRoom(this.local, phoneKey, RELAY_PAIR_PEER_MS, this.abort.signal, true)
      } catch {
        if (this.cancelled) throw new Error('Cancelled')
        if (this.target.host === RELAY_HOST) throw new Error('Could not reach the phone.')
      }
    }
    const { socket, host } = await dialFirst(this.target.host, this.target.fallbackHost, this.target.port)
    this.host = host
    return socket
  }

  async run(onCode: (ask: PairAsk) => void = () => {}): Promise<PairResult> {
    const relayKey = this.target.relayKey
    const socket = await this.connect()
    const viaRelay = this.host === RELAY_HOST
    this.socket = socket
    if (this.cancelled) {
      socket.destroy()
      throw new Error('Cancelled')
    }
    let phoneInfo: Record<string, unknown> = {}
    const { channel } = await initiate(socket, this.local.key, (payload, remoteStatic) => {
      phoneInfo = parseJson(payload)
      if (this.qrSecret) {
        if (!qrProofMatches(this.qrSecret, remoteStatic, phoneInfo.qr)) throw new Error(QR_MISMATCH)
        this.here = true
        return handshakePayload(this.local, 'pair', true)
      }
      // The key came from the account's device list: only that phone may answer, in the room or at its address.
      if (relayKey && remoteStatic.toString('hex') !== relayKey) throw new Error('A different phone answered.')
      // Dialed directly, the phone opens pairing on its Pair a computer page, as in code pairing.
      if (phoneInfo.pairing !== true) throw new Error(viaRelay ? RELAY_PAIRING_CLOSED : PAIRING_NOT_OPEN)
      this.here = viaRelay && phoneInfo.confirm === 'computer'
      return handshakePayload(this.local, 'pair')
    }).catch((error: Error) => {
      const plain = [PAIRING_NOT_OPEN, QR_MISMATCH, RELAY_PAIRING_CLOSED, 'A different phone answered.']
      throw plain.includes(error.message) ? error : new Error('Could not reach the phone.')
    })
    const peer = new Peer(channel, 'desktop')
    this.peer = peer
    const phoneName = typeof phoneInfo.name === 'string' ? phoneInfo.name : this.target.name
    const left = typeof phoneInfo.pairingLeftMs === 'number' && phoneInfo.pairingLeftMs > 0 ? Math.min(phoneInfo.pairingLeftMs, PAIR_WINDOW_MS) : PAIR_WINDOW_MS
    onCode({ code: pairingCode(channel.result.handshakeHash), phoneName, until: Date.now() + left, here: this.here })

    const remoteStatic = channel.result.remoteStatic
    const early: Wire[] = []
    let confirmed = false
    const confirmedName = await new Promise<string>((resolve, reject) => {
      const timer = setTimeout(() => this.cancel('Pairing timed out. Try again.'), PAIR_WINDOW_MS)
      this.settle = (error) => {
        clearTimeout(timer)
        if (error) reject(error)
      }
      peer.onMessage = (message) => {
        if (confirmed) {
          early.push(message)
        } else if (message.t === 'pair.ok') {
          // When the computer confirms it says pair.ok first; a phone that answers before the person clicked Pair is turned away.
          if (this.here && !this.approved) {
            this.cancel('Pairing failed. Try again.')
            return
          }
          confirmed = true
          clearTimeout(timer)
          this.settle = null
          resolve(typeof message.phoneName === 'string' ? message.phoneName : phoneName)
        } else if (message.t === 'pair.no') {
          this.settle?.(new Error('Pairing was cancelled on the phone.'))
          peer.close()
        }
      }
      peer.onClose = () => this.settle?.(new Error('The phone closed the connection.'))
    })

    const phone: PairedPhone = {
      id: fingerprint(remoteStatic),
      publicKey: remoteStatic.toString('hex'),
      name: confirmedName,
      platform: typeof phoneInfo.platform === 'string' ? phoneInfo.platform : 'android',
      pairedAt: Date.now(),
      lastSeen: Date.now(),
      lastPath: pathOf(this.host),
      // A USB address is a forward that ends with the cable, and the relay is no address: neither is kept.
      addresses: isUsbHost(this.host) || this.host === RELAY_HOST ? [] : [this.host],
      tailscaleName: this.target.tailscaleName,
    }
    return { phone, peer, host: this.host, early }
  }

  /** The person clicked Pair on the computer. The phone stores this computer and answers with its own pair.ok. */
  approve(): boolean {
    if (!this.here || !this.peer || this.peer.closed || this.approved || this.cancelled) return false
    this.approved = true
    this.peer.send({ t: 'pair.ok' })
    return true
  }

  cancel(reason = 'Cancelled') {
    this.cancelled = true
    this.abort.abort()
    if (this.peer && !this.peer.closed) this.peer.send({ t: 'pair.no' })
    this.settle?.(new Error(reason))
    this.settle = null
    setTimeout(() => this.peer?.close(), 100)
    if (!this.peer) this.socket?.destroy()
  }
}
