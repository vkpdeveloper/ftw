// USB mode: the same encrypted link, carried over the cable. When the phone is
// plugged in with USB debugging on and this computer has adb (Android
// platform-tools), `adb forward tcp:0 tcp:47811` opens a local port that ends
// at the phone's own link port. The computer dials that port like any other
// address and runs the same Noise_XX handshake, so the phone's key is checked
// exactly as over Wi-Fi: the cable alone proves nothing. adb is only looked
// for, never downloaded, and without it nothing changes.

import { execFile, spawn } from 'node:child_process'
import { existsSync } from 'node:fs'
import { homedir } from 'node:os'
import { posix, win32 } from 'node:path'
import type { CableState } from '../shared/routes'

/** The phone's link port; the same number as discovery's PHONE_PORT, kept here so this file stands alone. */
const LINK_PORT = 47811
/**
 * How often the device list is checked by hand besides `adb track-devices`,
 * which tells of a plug or unplug as it happens. Without adb this only
 * looks again for adb, every LOOK_AGAIN_MS.
 */
export const USB_SAFETY_POLL_MS = 60_000
/** The first wait before `adb track-devices` starts again after it ended; doubled each time it ends without a word. */
const TRACK_RESTART_MS = 1000
const TRACK_RESTART_MAX_MS = 60_000
/** After this many ends in a row without a word, adb is taken as gone and looked for again later. */
const TRACK_GIVE_UP = 6
/** How often adb is looked for again when it was not found, in case it was installed since. */
const LOOK_AGAIN_MS = 5 * 60_000
const PEEK_EVERY_MS = 2 * 60_000
const PEEK_RETRY_MS = 10_000
const PEEK_RETRY_MAX_MS = 60_000

/** A dial address that means "the forwarded port [port] on this computer". */
export const USB_PREFIX = 'usb:'
export const usbHost = (port: number) => `${USB_PREFIX}${port}`
export const isUsbHost = (host: string) => host.startsWith(USB_PREFIX)

/** The socket address to connect to for [host]: a USB host is the forwarded port on this computer's loopback. */
export function endpointOf(host: string, port: number): { host: string; port: number } {
  if (!isUsbHost(host)) return { host, port }
  const forwarded = Number(host.slice(USB_PREFIX.length))
  return { host: '127.0.0.1', port: Number.isInteger(forwarded) && forwarded > 0 && forwarded < 65536 ? forwarded : port }
}

/**
 * Where adb may live, tried in order until one answers. An app opened from
 * Finder, the Dock, at login or from the Start menu does not get the shell's
 * PATH, so the usual install spots are listed by full path: the SDK named by
 * ANDROID_HOME or ANDROID_SDK_ROOT, Android Studio's SDK, Homebrew, the
 * system package, then whatever PATH has.
 */
export function adbCommands(platform: NodeJS.Platform = process.platform, env: NodeJS.ProcessEnv = process.env, home = homedir()): string[] {
  const win = platform === 'win32'
  const join = win ? win32.join : posix.join
  const exe = win ? 'adb.exe' : 'adb'
  const sdks = [env.ANDROID_HOME, env.ANDROID_SDK_ROOT].filter((s): s is string => !!s)
  if (platform === 'darwin') sdks.push(join(home, 'Library', 'Android', 'sdk'))
  else if (win) sdks.push(join(env.LOCALAPPDATA || join(home, 'AppData', 'Local'), 'Android', 'Sdk'))
  else sdks.push(join(home, 'Android', 'Sdk'))
  const fromSdk = sdks.map((sdk) => join(sdk, 'platform-tools', exe))
  const system =
    platform === 'darwin'
      ? ['/opt/homebrew/bin/adb', '/usr/local/bin/adb']
      : win
        ? []
        : ['/usr/bin/adb', '/usr/local/bin/adb']
  return [...new Set([...fromSdk, ...system, exe])]
}

export interface AdbDevice {
  serial: string
  /** device, unauthorized, offline, no permissions, ... */
  state: string
  model?: string
  product?: string
  transportId?: string
  /** The USB port, where adb names one (not on every system). */
  usb?: string
}

/** The devices in `adb devices -l` (or `adb devices`) output. */
export function parseDevices(output: string): AdbDevice[] {
  const devices: AdbDevice[] = []
  for (const raw of output.split(/\r?\n/)) {
    const line = raw.trim()
    if (!line || line.startsWith('List of devices') || line.startsWith('*') || line.startsWith('adb ')) continue
    const match = /^(\S+)\s+(.*)$/.exec(line)
    if (!match) continue
    const [, serial, rest] = match
    if (rest.startsWith('no permissions')) {
      devices.push({ serial, state: 'no permissions' })
      continue
    }
    const [state, ...props] = rest.split(/\s+/)
    const device: AdbDevice = { serial, state }
    for (const prop of props) {
      const at = prop.indexOf(':')
      if (at <= 0) continue
      const key = prop.slice(0, at)
      const value = prop.slice(at + 1)
      if (key === 'model') device.model = value.replace(/_/g, ' ')
      else if (key === 'product') device.product = value
      else if (key === 'transport_id') device.transportId = value
      else if (key === 'usb') device.usb = value
    }
    devices.push(device)
  }
  return devices
}

/**
 * Whether [device] is a phone on a cable. Wireless debugging (an address or
 * an mDNS name as the serial) already goes over Wi-Fi, and an emulator is no
 * cable, so neither counts.
 */
export function isCabled(device: AdbDevice): boolean {
  const s = device.serial
  if (s.startsWith('emulator-')) return false
  if (s.includes(':') || s.includes('._adb-tls-') || s.includes('._adb._tcp')) return false
  return true
}

/** Local port per serial of the forwards to the phone's link port, from `adb forward --list`. */
export function parseForwards(output: string, remotePort = LINK_PORT): Map<string, number> {
  const ports = new Map<string, number>()
  for (const line of output.split(/\r?\n/)) {
    const [serial, local, remote] = line.trim().split(/\s+/)
    if (!serial || remote !== `tcp:${remotePort}`) continue
    const port = /^tcp:(\d+)$/.exec(local ?? '')
    if (port && !ports.has(serial)) ports.set(serial, Number(port[1]))
  }
  return ports
}

/** The local port `adb forward tcp:0 ...` printed, or null. */
export function parseForwardPort(output: string): number | null {
  const port = Number(output.trim().split(/\s+/)[0])
  return Number.isInteger(port) && port > 0 && port < 65536 ? port : null
}

/** A phone on the cable whose link port is forwarded. */
export interface UsbPhone {
  serial: string
  /** The phone's name from its handshake, or adb's model name until that is read. */
  name: string
  /** The dial address, [usbHost] of the forwarded port. */
  host: string
  /** The phone's key fingerprint, once a peek read it; how it is told apart from another phone. */
  fingerprint?: string
}

/** What adb sees, for the note in Settings. */
export interface UsbState {
  adb: boolean
  devices: AdbDevice[]
}

/** The cable as Home words it while the phone is away (shared/routes.ts). */
export function cableState(state: UsbState): CableState {
  const cabled = state.devices.filter(isCabled)
  if (!state.adb) return 'no_adb'
  if (cabled.some((d) => d.state === 'device')) return 'device'
  if (cabled.some((d) => d.state === 'unauthorized')) return 'unauthorized'
  if (cabled.some((d) => d.state === 'no permissions')) return 'no_permissions'
  if (cabled.some((d) => d.state === 'offline')) return 'offline'
  return 'none'
}

/** One line for Settings on how to use the cable, or how it is going. */
export function usbNote(state: UsbState): string {
  const cabled = state.devices.filter(isCabled)
  if (!state.adb) return 'For the shortest delay, plug the phone in with USB debugging on. Needs adb (Android platform-tools) on this computer.'
  if (cabled.some((d) => d.state === 'device')) return 'Phone plugged in: used ahead of Wi-Fi and Tailscale.'
  if (cabled.some((d) => d.state === 'unauthorized')) return 'Allow USB debugging on the phone to use the cable.'
  if (cabled.some((d) => d.state === 'no permissions')) return 'adb cannot open the phone. Check its USB permissions (udev rules on Linux).'
  return 'For the shortest delay, plug the phone in with USB debugging on (Developer options).'
}

/**
 * Reads the stream `adb track-devices` prints: each message is four hex
 * digits giving its length in bytes, then that many bytes, the device list
 * as `adb devices -l` prints it without its header. The first message is
 * the list as it is; another follows each change. Anything that is not a
 * length (an old adb's "* daemon started" line) is skipped up to its newline.
 */
export class TrackParser {
  private buffer = Buffer.alloc(0)
  private start = 0
  private end = 0

  /** The complete messages in [chunk] and what came before it. */
  push(chunk: Buffer | string): string[] {
    const bytes = typeof chunk === 'string' ? Buffer.from(chunk, 'utf8') : chunk
    if (this.start && (this.end + bytes.length > this.buffer.length || this.start * 2 >= this.buffer.length)) {
      this.buffer.copy(this.buffer, 0, this.start, this.end)
      this.end -= this.start
      this.start = 0
    }
    if (this.end + bytes.length > this.buffer.length) {
      const next = Buffer.allocUnsafe(Math.max(1024, this.buffer.length * 2, this.end + bytes.length))
      this.buffer.copy(next, 0, 0, this.end)
      this.buffer = next
    }
    bytes.copy(this.buffer, this.end)
    this.end += bytes.length
    const out: string[] = []
    while (this.end - this.start >= 4) {
      const head = this.buffer.toString('latin1', this.start, this.start + 4)
      if (!/^[0-9a-fA-F]{4}$/.test(head)) {
        const newline = this.buffer.subarray(this.start, this.end).indexOf(0x0a)
        if (newline < 0) {
          if (this.end - this.start > 64 * 1024) this.start = this.end
          break
        }
        this.start += newline + 1
        continue
      }
      const size = parseInt(head, 16)
      if (this.end - this.start < 4 + size) break
      out.push(this.buffer.toString('utf8', this.start + 4, this.start + 4 + size))
      this.start += 4 + size
    }
    if (this.start === this.end) {
      this.start = this.end = 0
      if (this.buffer.length > 128 * 1024) this.buffer = Buffer.alloc(0)
    }
    return out
  }
}

/** A long-running child such as `adb track-devices`: its output comes to [data], and [ended] once when it is gone. */
export type Track = (bin: string, args: string[], on: { data(chunk: Buffer): void; ended(): void }) => { kill(): void }

const spawnTrack: Track = (bin, args, on) => {
  let done = false
  const ended = () => {
    if (done) return
    done = true
    on.ended()
  }
  try {
    const child = spawn(bin, args, { stdio: ['ignore', 'pipe', 'ignore'], windowsHide: true })
    child.stdout?.on('data', (chunk: Buffer) => on.data(chunk))
    child.on('error', ended)
    child.on('close', ended)
    return { kill: () => child.kill() }
  } catch {
    setTimeout(ended, 0)
    return { kill: () => {} }
  }
}

export type Run = (bin: string, args: string[]) => Promise<{ ok: boolean; stdout: string }>

const execRun: Run = (bin, args) =>
  new Promise((resolve) => {
    execFile(bin, args, { timeout: 5000, maxBuffer: 1024 * 1024, windowsHide: true }, (error, stdout) => {
      resolve({ ok: !error, stdout: String(stdout ?? '') })
    })
  })

export type Peek = (host: string, port: number) => Promise<{ name: string; fingerprint?: string } | null>

/**
 * Keeps the list of phones on a cable: finds adb, follows `adb track-devices`
 * (one long-running adb rather than `adb devices` on a timer), forwards each
 * phone's link port (reusing a forward that is already there) and reads each
 * phone's key with a handshake peek. [onChange] fires when the list changes.
 */
export class UsbRoutes {
  private adb: string | null = null
  private lookedAt = -Infinity
  private phones: UsbPhone[] = []
  private devices: AdbDevice[] = []
  private seen = ''
  private readonly peeked = new Map<string, { host: string; fingerprint?: string; name?: string; at: number; misses: number }>()
  private timer: ReturnType<typeof setInterval> | null = null
  private running = false
  /** The work waiting to run: a fresh `adb devices` list, or a list the tracker gave. */
  private queued: { devices?: AdbDevice[] } | null = null
  private working: Promise<void> | null = null
  private tracker: { kill(): void } | null = null
  private trackRestart: ReturnType<typeof setTimeout> | null = null
  private trackQuiet = 0
  /** Whether to ask for the long list (`-l`); an adb too old for it is asked without. */
  private trackLong = true
  private peekTimer: ReturnType<typeof setTimeout> | null = null
  onChange: () => void = () => {}
  /** The phone key a live session over [host] has, so a connected phone is not peeked again. */
  sessionOn: (host: string) => string | undefined = () => undefined

  constructor(
    private readonly peek: Peek,
    private readonly run: Run = execRun,
    private readonly commands: () => string[] = () => adbCommands(),
    private readonly exists: (path: string) => boolean = existsSync,
    private readonly now: () => number = Date.now,
    private readonly track: Track = spawnTrack,
  ) {}

  start() {
    this.running = true
    void this.poll()
    this.timer = setInterval(() => this.safetyPoll(), USB_SAFETY_POLL_MS)
  }

  stop() {
    this.running = false
    if (this.timer) clearInterval(this.timer)
    this.timer = null
    if (this.trackRestart) clearTimeout(this.trackRestart)
    this.trackRestart = null
    if (this.peekTimer) clearTimeout(this.peekTimer)
    this.peekTimer = null
    const tracker = this.tracker
    this.tracker = null
    tracker?.kill()
  }

  list(): UsbPhone[] {
    return this.phones
  }

  /** adb and the serial of the phone with key [fingerprint] on the cable now, for Dev Mode's installs, logs and shell. */
  adbFor(fingerprint: string): { bin: string; serial: string } | null {
    const phone = fingerprint ? this.phones.find((p) => p.fingerprint === fingerprint) : undefined
    return phone && this.adb ? { bin: this.adb, serial: phone.serial } : null
  }

  state(): UsbState {
    return { adb: !!this.adb, devices: this.devices }
  }

  private async findAdb(): Promise<string | null> {
    if (this.adb) return this.adb
    if (this.now() - this.lookedAt < LOOK_AGAIN_MS) return null
    this.lookedAt = this.now()
    for (const bin of this.commands()) {
      const bare = !bin.includes('/') && !bin.includes('\\')
      if (!bare && !this.exists(bin)) continue
      if ((await this.run(bin, ['version'])).ok) {
        this.adb = bin
        return bin
      }
    }
    return null
  }

  /** Lists the devices with `adb devices -l` and brings the forwards up to date. */
  poll(): Promise<void> {
    return this.enqueue({})
  }

  /** A phone just connected somewhere: one on the cable whose key was not read yet likely answers now, so it is read now. */
  phoneConnected() {
    let any = false
    for (const [serial, entry] of this.peeked) {
      if (entry.fingerprint) continue
      this.peeked.set(serial, { ...entry, at: -Infinity })
      any = true
    }
    if (any && this.running) void this.enqueue({ devices: this.devices })
  }

  /** A fresh `adb devices` look now and then, in case the tracker stops telling of changes while it still runs. */
  private safetyPoll() {
    void this.poll()
  }

  /** A later job replaces one still waiting: either way the newest list is what counts. */
  private enqueue(job: { devices?: AdbDevice[] }): Promise<void> {
    this.queued = job
    if (this.working) return this.working
    const working = (async () => {
      try {
        while (this.queued) {
          const next = this.queued
          this.queued = null
          await this.step(next)
        }
      } finally {
        this.working = null
      }
    })()
    // The loop always awaits a step first, so its finally runs after this.
    this.working = working
    return working
  }

  private async step(job: { devices?: AdbDevice[] }): Promise<void> {
    try {
      const adb = await this.findAdb()
      if (job.devices) {
        this.devices = job.devices
      } else {
        const listed = adb ? await this.run(adb, ['devices', '-l']) : null
        this.devices = listed?.ok ? parseDevices(listed.stdout) : []
      }
      const ready = this.devices.filter((d) => d.state === 'device' && isCabled(d))
      const next: UsbPhone[] = []
      if (adb && ready.length) {
        const forwards = parseForwards((await this.run(adb, ['forward', '--list'])).stdout)
        for (const device of ready) {
          let port = forwards.get(device.serial) ?? null
          if (port === null) {
            const made = await this.run(adb, ['-s', device.serial, 'forward', 'tcp:0', `tcp:${LINK_PORT}`])
            port = made.ok ? parseForwardPort(made.stdout) : null
          }
          if (port === null) continue
          const host = usbHost(port)
          const known = await this.identify(device.serial, host, port)
          next.push({ serial: device.serial, name: known.name ?? device.model ?? 'Android phone', host, fingerprint: known.fingerprint })
        }
      }
      for (const serial of this.peeked.keys()) if (!next.some((p) => p.serial === serial)) this.peeked.delete(serial)
      // The note in Settings follows adb and each device's state too, such as a phone that still has to allow debugging.
      const seen = JSON.stringify({ next, adb: !!this.adb, devices: this.devices.map((d) => [d.serial, d.state]) })
      this.phones = next
      if (seen !== this.seen) {
        this.seen = seen
        this.onChange()
      }
      if (adb) this.follow(adb)
      this.peekLater()
    } catch (error) {
      console.warn('usb:', error instanceof Error ? error.message : error)
    }
  }

  /** Starts `adb track-devices` once adb is known, so a plug or unplug is heard as it happens. */
  private follow(adb: string) {
    if (!this.running || this.tracker || this.trackRestart) return
    const parser = new TrackParser()
    let heard = false
    const args = this.trackLong ? ['track-devices', '-l'] : ['track-devices']
    const tracker = this.track(adb, args, {
      data: (chunk) => {
        if (this.tracker !== tracker) return
        for (const message of parser.push(chunk)) {
          heard = true
          this.trackQuiet = 0
          void this.enqueue({ devices: parseDevices(message) })
        }
      },
      ended: () => {
        if (this.tracker !== tracker) return
        this.tracker = null
        if (!this.running) return
        if (!heard) {
          this.trackQuiet++
          // An adb older than `track-devices -l` ends at once: the next try asks without -l, and the one after with it again.
          this.trackLong = !this.trackLong
        }
        if (this.trackQuiet >= TRACK_GIVE_UP) {
          // adb is gone or broken: look for it again after LOOK_AGAIN_MS, as at the start.
          this.trackQuiet = 0
          this.adb = null
          this.lookedAt = this.now()
          void this.enqueue({ devices: [] })
          return
        }
        const wait = Math.min(TRACK_RESTART_MAX_MS, TRACK_RESTART_MS * 2 ** this.trackQuiet)
        this.trackRestart = setTimeout(() => {
          this.trackRestart = null
          // Whatever changed while it was down comes in its first message.
          if (this.running && this.adb) this.follow(this.adb)
        }, wait)
      },
    })
    this.tracker = tracker
  }

  /** A phone on the cable whose key was not read yet (its app off, say) is read again when due, without a timer otherwise. */
  private peekLater() {
    if (this.peekTimer) clearTimeout(this.peekTimer)
    this.peekTimer = null
    if (!this.running) return
    const now = this.now()
    let due = Infinity
    for (const phone of this.phones) {
      if (phone.fingerprint) continue
      const entry = this.peeked.get(phone.serial)
      if (entry) due = Math.min(due, entry.at + peekWait(entry) - now)
    }
    if (due === Infinity) return
    this.peekTimer = setTimeout(() => {
      this.peekTimer = null
      void this.enqueue({ devices: this.devices })
    }, Math.max(1000, due))
  }

  /** The phone's key at [host], read once in a while; a phone whose session runs over it is not peeked. */
  private async identify(serial: string, host: string, port: number): Promise<{ fingerprint?: string; name?: string }> {
    const now = this.now()
    const cached = this.peeked.get(serial)
    const live = this.sessionOn(host)
    if (live) {
      const entry = { host, fingerprint: live, name: cached?.fingerprint === live ? cached.name : undefined, at: now, misses: 0 }
      this.peeked.set(serial, entry)
      return entry
    }
    const fresh = cached && cached.host === host && now - cached.at < peekWait(cached)
    if (fresh) return cached
    const found = await this.peek('127.0.0.1', port).catch(() => null)
    const misses = found?.fingerprint ? 0 : cached && cached.host === host ? cached.misses + 1 : 1
    const entry = { host, fingerprint: found?.fingerprint, name: found?.name, at: now, misses }
    this.peeked.set(serial, entry)
    return entry
  }
}

/** A key that was read is read again every PEEK_EVERY_MS; one that was not, after PEEK_RETRY_MS, then less often, up to PEEK_RETRY_MAX_MS. */
function peekWait(entry: { fingerprint?: string; misses: number }): number {
  if (entry.fingerprint) return PEEK_EVERY_MS
  return Math.min(PEEK_RETRY_MAX_MS, PEEK_RETRY_MS * 2 ** Math.max(0, entry.misses - 1))
}
