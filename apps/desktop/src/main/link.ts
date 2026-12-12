import { connect, type Socket } from 'node:net'
import { initiate } from '../core/channel'
import { fingerprint, pairingCode, type KeyPair } from '../core/noise'
import { Peer, type Wire } from '../core/peer'
import type { LivePhone } from '../shared/bridge'
import { FEATURES, type DesktopHandshake, type Feature, type Notif, type Platform } from '../shared/protocol'
import { qrProofMatches } from '../core/pairuri'
import { dialHosts, pathOf, PHONE_PORT, tailnetNameOf, type Discovery } from './discovery'
import type { PairedPhone } from './store'

const DIAL_TIMEOUT_MS = 4000
const MIN_RETRY_MS = 2000
const MAX_RETRY_MS = 60_000
const PAIR_WINDOW_MS = 2 * 60_000
const MAX_NOTIFICATIONS = 200

export interface Local {
  key: KeyPair
  name: string
  platform: Platform
  version: string
  /** What this computer offers right now, for `hello.features`. */
  features: () => readonly Feature[]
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

function dial(host: string, port: number): Promise<Socket> {
  return new Promise((resolve, reject) => {
    const socket = connect({ host, port })
    const timer = setTimeout(() => {
      socket.destroy()
      reject(new Error('timed out'))
    }, DIAL_TIMEOUT_MS)
    socket.once('connect', () => {
      clearTimeout(timer)
      socket.setNoDelay(true)
      socket.setKeepAlive(true, 15_000)
      resolve(socket)
    })
    socket.once('error', (error) => {
      clearTimeout(timer)
      reject(error)
    })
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

/** Whether [host] is an IPv4 address on the /24 of one of [localAddresses]; non-IPv4 hosts count as reachable. */
export function onLocalSubnet(host: string, localAddresses: string[]): boolean {
  const prefix = (a: string) => (/^\d+\.\d+\.\d+\.\d+$/.test(a) ? a.split('.').slice(0, 3).join('.') : null)
  const want = prefix(host)
  if (!want) return true
  return localAddresses.some((a) => prefix(a) === want)
}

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
}

/** Keeps one paired phone connected: dials every known address, backs off, reconnects. */
export class PhoneLink {
  peer: Peer | null = null
  live: LivePhone
  /** How the current session began, for the connect notice. */
  session = { justPaired: false, awaySince: null as number | null }
  /** When the last session in this run ended. */
  private lostAt: number | null = null
  /** When the next dial is due while away; null while connected or dialing. */
  nextTry: number | null = null
  private retryMs = MIN_RETRY_MS
  private timer: ReturnType<typeof setTimeout> | null = null
  private attempting = false
  private stopped = false
  /** The address the current session runs over. */
  private host: string | null = null
  private rerouting = false

  constructor(
    public phone: PairedPhone,
    private readonly local: Local,
    private readonly discovery: Discovery,
    private readonly hooks: LinkHooks,
  ) {
    this.live = emptyLive(phone)
  }

  start() {
    this.schedule(0)
  }

  /** Network changed or the computer woke: try again now. */
  kick() {
    if (this.peer || this.stopped) return
    this.retryMs = MIN_RETRY_MS
    this.schedule(0)
  }

  /**
   * The computer's networks changed. A same-Wi-Fi session whose network this
   * computer has left is dropped now, not after a minute of silence, so the
   * next dial goes over Tailscale. A Tailscale session moves to the same
   * Wi-Fi once the phone is found there, which is faster. Either way the new
   * route is dialed and checked like any reconnect.
   */
  async reroute(localAddresses: string[]) {
    const peer = this.peer
    const host = this.host
    if (!peer || !host || this.stopped || this.rerouting) return
    if (pathOf(host) === 'lan') {
      if (!onLocalSubnet(host, localAddresses)) peer.close(new Error('left that network'))
      return
    }
    this.rerouting = true
    try {
      // Only addresses discovery sees this phone at right now; old ones may be another network's.
      const seen = this.discovery
        .lanPhones()
        .filter((p) => p.fingerprint === this.phone.id)
        .flatMap((p) => p.addresses)
      for (const lanHost of seen.filter((h) => pathOf(h) === 'lan' && onLocalSubnet(h, localAddresses))) {
        const next = await this.connectTo(lanHost).catch(() => null)
        if (!next) continue
        if (this.peer !== peer || this.stopped) {
          next.close()
          return
        }
        peer.close(new Error('moved to the same Wi-Fi'))
        this.adopt(next, lanHost)
        return
      }
    } finally {
      this.rerouting = false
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
      void this.attempt()
    }, delay)
    if (delay > 0) this.hooks.onChange()
  }

  private hosts(): string[] {
    const lan = this.discovery
      .lanPhones()
      .filter((p) => p.fingerprint === this.phone.id)
      .flatMap((p) => p.addresses)
    return dialHosts(this.phone, lan, this.discovery.tailnetPhones(), this.hooks.tailnetNamesOfOthers?.(this) ?? new Set())
  }

  private async attempt() {
    if (this.attempting || this.peer || this.stopped) return
    this.attempting = true
    try {
      for (const host of this.hosts()) {
        try {
          const peer = await this.connectTo(host)
          this.adopt(peer, host)
          return
        } catch {
          // Try the next address.
        }
      }
      this.schedule(this.retryMs)
      this.retryMs = Math.min(this.retryMs * 2, MAX_RETRY_MS)
    } finally {
      this.attempting = false
    }
  }

  private async connectTo(host: string): Promise<Peer> {
    const socket = await dial(host, PHONE_PORT)
    const { channel } = await initiate(socket, this.local.key, (_payload, remoteStatic) => {
      if (fingerprint(remoteStatic) !== this.phone.id || remoteStatic.toString('hex') !== this.phone.publicKey) {
        throw new Error('a different phone answered')
      }
      return handshakePayload(this.local, 'connect')
    })
    return new Peer(channel, 'desktop')
  }

  /** Takes over a connected peer, from a dial or straight from pairing. */
  adopt(peer: Peer, host: string, early: Wire[] = [], justPaired = false) {
    this.peer = peer
    this.session = { justPaired, awaySince: this.lostAt }
    this.nextTry = null
    this.retryMs = MIN_RETRY_MS
    const path = pathOf(host)
    this.host = host
    this.phone = {
      ...this.phone,
      lastSeen: Date.now(),
      lastPath: path,
      addresses: [host, ...this.phone.addresses.filter((a) => a !== host)].slice(0, 6),
      // Reached over the tailnet: remember the phone's Tailscale name, so its next address is found too.
      tailscaleName: tailnetNameOf(host, this.discovery.tailnetPhones()) ?? this.phone.tailscaleName,
    }
    this.hooks.onPhoneUpdated(this.phone)
    this.live = { ...emptyLive(this.phone), sync: this.live.sync, connected: true, path }
    peer.onMessage = (message) => {
      if (message.t === 'unpair') {
        this.hooks.onUnpaired(this)
        return
      }
      if (reduceLive(this.live, message)) this.hooks.onChange()
      if (message.t === 'hello') this.hooks.onConnected(this, message)
      this.hooks.onMessage(this, message)
    }
    peer.onClose = () => {
      this.peer = null
      this.lostAt = Date.now()
      this.hooks.onDisconnected(this, peer)
      this.phone = { ...this.phone, lastSeen: Date.now() }
      this.hooks.onPhoneUpdated(this.phone)
      this.live = { ...this.live, connected: false, call: null, media: null, liveUpdates: [] }
      this.hooks.onChange()
      if (!this.stopped) this.schedule(MIN_RETRY_MS)
    }
    this.sayHello()
    for (const message of early) peer.onMessage(message)
    this.hooks.onChange()
  }

  /** Sends hello again, so the phone learns a feature changed. */
  sayHello() {
    this.peer?.send({ t: 'hello', v: 1, app: this.local.version, features: [...this.local.features()] })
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
}

export interface PairResult {
  phone: PairedPhone
  peer: Peer
  host: string
  /** Messages that arrived right behind pair.ok, before the link took over. */
  early: Wire[]
}

/**
 * Dials a phone in pair mode. [onCode] fires once both sides can show the
 * code; the promise settles on pair.ok, pair.no, cancel or the 2-minute limit.
 * With [qrSecret] it pairs only the phone that scanned this computer's QR
 * code, which proves it in msg 2. Then the person confirms on the computer
 * instead of the phone: [onCode] asks them, [approve] sends the computer's
 * pair.ok, and only the phone's pair.ok in answer settles it.
 */
export class PairingAttempt {
  private peer: Peer | null = null
  private socket: Socket | null = null
  private cancelled = false
  /** The address that answered: the target's host, or its fallback. */
  private host: string
  /** QR only: the person clicked Pair on the computer. */
  private approved = false
  private settle: ((error: Error | null) => void) | null = null

  constructor(
    private readonly local: Local,
    readonly target: PairTarget,
    private readonly qrSecret?: Buffer,
  ) {
    this.host = target.host
  }

  /** [until] is when the phone closes its pairing window, as far as the computer knows. */
  async run(onCode: (code: string, phoneName: string, until: number) => void = () => {}): Promise<PairResult> {
    const { socket, host } = await dialFirst(this.target.host, this.target.fallbackHost, this.target.port)
    this.host = host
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
        return handshakePayload(this.local, 'pair', true)
      }
      if (phoneInfo.pairing !== true) throw new Error('Open pairing on your phone first, then try again.')
      return handshakePayload(this.local, 'pair')
    }).catch((error: Error) => {
      throw error.message.startsWith('Open pairing') || error.message === QR_MISMATCH ? error : new Error('Could not reach the phone.')
    })
    const peer = new Peer(channel, 'desktop')
    this.peer = peer
    const phoneName = typeof phoneInfo.name === 'string' ? phoneInfo.name : this.target.name
    const left = typeof phoneInfo.pairingLeftMs === 'number' && phoneInfo.pairingLeftMs > 0 ? Math.min(phoneInfo.pairingLeftMs, PAIR_WINDOW_MS) : PAIR_WINDOW_MS
    onCode(pairingCode(channel.result.handshakeHash), phoneName, Date.now() + left)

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
          // By QR the computer says pair.ok first; a phone that answers before the person clicked Pair is turned away.
          if (this.qrSecret && !this.approved) {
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
      addresses: [this.host],
      tailscaleName: this.target.tailscaleName,
    }
    return { phone, peer, host: this.host, early }
  }

  /** QR only: the person clicked Pair on the computer. The phone stores this computer and answers with its own pair.ok. */
  approve() {
    if (!this.qrSecret || !this.peer || this.peer.closed || this.approved || this.cancelled) return
    this.approved = true
    this.peer.send({ t: 'pair.ok' })
  }

  cancel(reason = 'Cancelled') {
    this.cancelled = true
    if (this.peer && !this.peer.closed) this.peer.send({ t: 'pair.no' })
    this.settle?.(new Error(reason))
    this.settle = null
    setTimeout(() => this.peer?.close(), 100)
    if (!this.peer) this.socket?.destroy()
  }
}
