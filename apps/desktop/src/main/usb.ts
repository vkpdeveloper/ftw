// USB mode: the same encrypted link, carried over the cable. When the phone is
// plugged in with USB debugging on and this computer has adb (Android
// platform-tools), `adb forward tcp:0 tcp:47811` opens a local port that ends
// at the phone's own link port. The computer dials that port like any other
// address and runs the same Noise_XX handshake, so the phone's key is checked
// exactly as over Wi-Fi: the cable alone proves nothing. adb is only looked
// for, never downloaded, and without it nothing changes.

import { execFile } from 'node:child_process'
import { existsSync } from 'node:fs'
import { homedir } from 'node:os'
import { posix, win32 } from 'node:path'
import type { CableState } from '../shared/routes'

/** The phone's link port; the same number as discovery's PHONE_PORT, kept here so this file stands alone. */
const LINK_PORT = 47811
/** How often plugged-in phones are checked: a plug or unplug shows within this. */
export const USB_POLL_MS = 3000
/** How often adb is looked for again when it was not found, in case it was installed since. */
const LOOK_AGAIN_MS = 5 * 60_000
const PEEK_EVERY_MS = 2 * 60_000
const PEEK_RETRY_MS = 10_000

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

export type Run = (bin: string, args: string[]) => Promise<{ ok: boolean; stdout: string }>

const execRun: Run = (bin, args) =>
  new Promise((resolve) => {
    execFile(bin, args, { timeout: 5000, maxBuffer: 1024 * 1024, windowsHide: true }, (error, stdout) => {
      resolve({ ok: !error, stdout: String(stdout ?? '') })
    })
  })

export type Peek = (host: string, port: number) => Promise<{ name: string; fingerprint?: string } | null>

/**
 * Keeps the list of phones on a cable: finds adb, polls `adb devices -l`,
 * forwards each phone's link port (reusing a forward that is already there)
 * and reads each phone's key with a handshake peek. [onChange] fires when the
 * list changes.
 */
export class UsbRoutes {
  private adb: string | null = null
  private lookedAt = -Infinity
  private polling = false
  private phones: UsbPhone[] = []
  private devices: AdbDevice[] = []
  private seen = ''
  private readonly peeked = new Map<string, { host: string; fingerprint?: string; name?: string; at: number }>()
  private timer: ReturnType<typeof setInterval> | null = null
  onChange: () => void = () => {}
  /** The phone key a live session over [host] has, so a connected phone is not peeked again. */
  sessionOn: (host: string) => string | undefined = () => undefined

  constructor(
    private readonly peek: Peek,
    private readonly run: Run = execRun,
    private readonly commands: () => string[] = () => adbCommands(),
    private readonly exists: (path: string) => boolean = existsSync,
    private readonly now: () => number = Date.now,
  ) {}

  start() {
    void this.poll()
    this.timer = setInterval(() => void this.poll(), USB_POLL_MS)
  }

  stop() {
    if (this.timer) clearInterval(this.timer)
    this.timer = null
  }

  list(): UsbPhone[] {
    return this.phones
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

  async poll(): Promise<void> {
    if (this.polling) return
    this.polling = true
    try {
      const adb = await this.findAdb()
      const listed = adb ? await this.run(adb, ['devices', '-l']) : null
      this.devices = listed?.ok ? parseDevices(listed.stdout) : []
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
    } catch (error) {
      console.warn('usb:', error instanceof Error ? error.message : error)
    } finally {
      this.polling = false
    }
  }

  /** The phone's key at [host], read once in a while; a phone whose session runs over it is not peeked. */
  private async identify(serial: string, host: string, port: number): Promise<{ fingerprint?: string; name?: string }> {
    const now = this.now()
    const cached = this.peeked.get(serial)
    const live = this.sessionOn(host)
    if (live) {
      const entry = { host, fingerprint: live, name: cached?.fingerprint === live ? cached.name : undefined, at: now }
      this.peeked.set(serial, entry)
      return entry
    }
    const fresh = cached && cached.host === host && now - cached.at < (cached.fingerprint ? PEEK_EVERY_MS : PEEK_RETRY_MS)
    if (fresh) return cached
    const found = await this.peek('127.0.0.1', port).catch(() => null)
    const entry = { host, fingerprint: found?.fingerprint, name: found?.name, at: now }
    this.peeked.set(serial, entry)
    return entry
  }
}
