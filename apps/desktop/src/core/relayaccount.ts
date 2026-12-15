import WebSocket from 'ws'
import { keepAlive, type RelayAccess, type RelayRole } from './relay'

/**
 * The account connection (docs/companion-protocol-relay.md, "Your devices"):
 * one WebSocket to the relay while signed in, through which this computer
 * sees every device signed in with the same Google account, calls a phone
 * into the pair's room, and hears a phone ask to pair.
 */

/** A device on the account, connected now, as the relay lists it. */
export interface AccountDevice {
  /** Its static public key, lowercase hex: the same device on every route. */
  key: string
  name: string
  platform: string
  role: RelayRole
  /** When its connection opened (Unix ms): a new value means it just came back. */
  since: number
}

const MIN_RETRY_MS = 2000
const MAX_RETRY_MS = 5 * 60_000
/** A connection that lasted this long and closed was no failure: it opens again at once. */
const STEADY_MS = 60_000
const OPEN_MS = 10_000
const PING_MS = 30_000
const KEY_RE = /^[0-9a-f]{64}$/

export interface RelayAccountOptions {
  /** Where the relay is and the token; null while signed out, and then nothing is open. */
  access: () => RelayAccess | null
  /** This device's static public key, hex. */
  key: string
  name: string
  platform: string
  role: RelayRole
  pingMs?: number
  /** Every new list, and an empty one when the connection is lost. */
  onDevices?: (devices: readonly AccountDevice[]) => void
  /** A phone on the account asks this computer to pair. */
  onPair?: (from: string) => void
  /** The relay turned the token away (401): signed out. */
  onRefused?: () => void
}

/** The relay's `devices`, checked: it crossed a network. */
export function devicesOf(value: unknown): AccountDevice[] | null {
  if (!Array.isArray(value)) return null
  const devices: AccountDevice[] = []
  for (const item of value) {
    if (typeof item !== 'object' || item === null) continue
    const { key, name, platform, role, since } = item as Record<string, unknown>
    if (typeof key !== 'string' || !KEY_RE.test(key) || (role !== 'phone' && role !== 'computer') || typeof since !== 'number') continue
    devices.push({ key, name: typeof name === 'string' ? name : '', platform: typeof platform === 'string' ? platform : '', role, since })
  }
  return devices
}

export class RelayAccount {
  devices: readonly AccountDevice[] = []
  private ws: WebSocket | null = null
  private timer: ReturnType<typeof setTimeout> | null = null
  private retryMs = MIN_RETRY_MS
  private running = false

  constructor(private readonly options: RelayAccountOptions) {}

  /** Opens the connection while signed in, and keeps it open. */
  start() {
    this.running = true
    this.kick()
  }

  stop() {
    this.running = false
    this.drop()
  }

  /** A change of network, a wake, or signing in or out: a new connection now, or none while signed out. */
  kick() {
    if (!this.running) return
    this.retryMs = MIN_RETRY_MS
    this.drop()
    this.open()
  }

  get connected(): boolean {
    return this.ws?.readyState === WebSocket.OPEN
  }

  /** The device with this key, while it is on the account. */
  device(key: string): AccountDevice | undefined {
    return this.devices.find((d) => d.key === key)
  }

  /** Calls the phone [to] into the room in [region] (`pair`: to pair). False while not connected. */
  call(to: string, region: string, pair = false): boolean {
    const ws = this.ws
    if (!ws || ws.readyState !== WebSocket.OPEN) return false
    ws.send(JSON.stringify({ t: 'call', to, region, ...(pair ? { pair: true } : {}) }))
    return true
  }

  private drop() {
    if (this.timer) clearTimeout(this.timer)
    this.timer = null
    // Its close and messages are not heard: it is no longer this connection.
    this.ws?.terminate()
    this.ws = null
    this.setDevices([])
  }

  private setDevices(devices: readonly AccountDevice[]) {
    if (!devices.length && !this.devices.length) return
    this.devices = devices
    this.options.onDevices?.(devices)
  }

  private open() {
    const access = this.options.access()
    if (!access) return
    const url = new URL('/v1/account', access.url.replace(/^http/, 'ws'))
    url.search = new URLSearchParams({ key: this.options.key, role: this.options.role, platform: this.options.platform, name: this.options.name }).toString()
    const ws = new WebSocket(url, { headers: { authorization: `Bearer ${access.token}` }, handshakeTimeout: OPEN_MS, perMessageDeflate: false })
    this.ws = ws
    let openedAt = 0
    let refused = 0
    ws.on('error', () => {})
    ws.on('unexpected-response', (_request, response) => {
      refused = response.statusCode ?? 0
      ws.terminate()
    })
    ws.once('open', () => {
      openedAt = Date.now()
      keepAlive(ws, this.options.pingMs ?? PING_MS)
    })
    ws.on('message', (data, isBinary) => {
      if (!isBinary && this.ws === ws) this.heard(String(data))
    })
    ws.once('close', (code) => {
      if (this.ws !== ws) return
      this.ws = null
      this.setDevices([])
      if (refused === 401) return this.options.onRefused?.()
      // Another connection with this key took over: two of these fighting would only replace each other.
      if (code === 4001 || !this.running) return
      const steady = openedAt > 0 && Date.now() - openedAt >= STEADY_MS
      const wait = steady ? 0 : this.retryMs
      this.retryMs = steady ? MIN_RETRY_MS : Math.min(this.retryMs * 2, MAX_RETRY_MS)
      this.timer = setTimeout(() => {
        this.timer = null
        if (this.running && !this.ws) this.open()
      }, wait)
    })
  }

  private heard(text: string) {
    let message: Record<string, unknown>
    try {
      message = (JSON.parse(text) ?? {}) as Record<string, unknown>
    } catch {
      return
    }
    if (message.t === 'devices') {
      const devices = devicesOf(message.devices)
      if (devices) this.setDevices(devices)
    } else if (message.t === 'pair' && typeof message.from === 'string' && KEY_RE.test(message.from)) {
      this.options.onPair?.(message.from)
    }
  }
}
