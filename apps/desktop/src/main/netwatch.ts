// Notices when this computer's own network addresses change (a Wi-Fi joined
// or left, a cable plugged in, a wake from sleep), without looking every
// second. Where the system can tell of a change as it happens (macOS's
// `route monitor`, Linux's `ip monitor address`), one long-running process
// says so and the addresses are then looked at every second for a moment;
// otherwise, and as a fallback, they are looked at on a slower timer.
import { spawn } from 'node:child_process'

/** While a change may be under way: once a second, as before. */
export const NET_FAST_MS = 1000
/** The first look after the monitor tells of a change, once its burst of lines is out. */
export const NET_FIRST_LOOK_MS = 100
/** How long the one-second looks go on after a sign of change. */
export const NET_BURST_MS = 5000
/** The fallback while the system's monitor runs. */
export const NET_SLOW_MS = 20_000
/** With no monitor to tell of changes (Windows). */
export const NET_POLL_MS = 2000
const MONITOR_RESTART_MS = 5000
const MONITOR_RESTART_MAX_MS = 5 * 60_000
/** A monitor that ends this many times in a row without a word is not started again. */
const MONITOR_GIVE_UP = 5

/**
 * A new set of addresses counts once it held for two looks in a row, so a
 * blip while the Wi-Fi reconnects drops nothing.
 */
export class SettledChange {
  private pending: string | null = null

  constructor(private last: string) {}

  /** Whether a change is waiting for its second look. */
  get waiting(): boolean {
    return this.pending !== null
  }

  see(now: string): 'same' | 'pending' | 'changed' {
    if (now === this.last) {
      this.pending = null
      return 'same'
    }
    if (now !== this.pending) {
      this.pending = now
      return 'pending'
    }
    this.pending = null
    this.last = now
    return 'changed'
  }
}

/** When to look next: every second during a burst or while a change waits, else the fallback. */
export function nextLookMs(s: { now: number; fastUntil: number; waiting: boolean; monitored: boolean }): number {
  if (s.waiting || s.now < s.fastUntil) return NET_FAST_MS
  return s.monitored ? NET_SLOW_MS : NET_POLL_MS
}

/** The system's own change monitor here, or null where there is none. */
export function monitorCommand(platform: NodeJS.Platform = process.platform): { bin: string; args: string[] } | null {
  if (platform === 'darwin') return { bin: '/sbin/route', args: ['-n', 'monitor'] }
  if (platform === 'linux') return { bin: 'ip', args: ['monitor', 'address'] }
  return null
}

/**
 * Whether a line from the monitor means addresses may have changed. macOS's
 * route monitor also reports every neighbour and route it learns, so only
 * address and interface messages count there; every line `ip monitor
 * address` prints is about an address.
 */
export function addressEvent(line: string, platform: NodeJS.Platform = process.platform): boolean {
  if (platform === 'darwin') return /\bRTM_(NEWADDR|DELADDR|IFINFO)\b/.test(line)
  return line.trim().length > 0
}

export class NetWatch {
  /**
   * The addresses just changed, before the change held ([SettledChange]):
   * sessions are checked now, since one over an address that went is dead.
   */
  onStir: () => void = () => {}
  private readonly settled: SettledChange
  private timer: ReturnType<typeof setTimeout> | null = null
  private dueAt = Infinity
  private fastUntil = 0
  private running = false
  private monitor: { kill(): void } | null = null
  private monitorRestart: ReturnType<typeof setTimeout> | null = null
  private monitorQuiet = 0

  constructor(
    private readonly signature: () => string,
    private readonly onChange: () => void,
    private readonly platform: NodeJS.Platform = process.platform,
  ) {
    this.settled = new SettledChange(signature())
  }

  start() {
    this.running = true
    this.startMonitor()
    this.schedule()
  }

  stop() {
    this.running = false
    if (this.timer) clearTimeout(this.timer)
    this.timer = null
    if (this.monitorRestart) clearTimeout(this.monitorRestart)
    this.monitorRestart = null
    const monitor = this.monitor
    this.monitor = null
    monitor?.kill()
  }

  /** Something suggests the network changed (the monitor, a wake): look every second for a moment. [soon]: the first look comes at once. */
  burst(soon = false) {
    if (!this.running) return
    this.fastUntil = Date.now() + NET_BURST_MS
    this.schedule(soon ? NET_FIRST_LOOK_MS : undefined)
  }

  private look() {
    this.timer = null
    this.dueAt = Infinity
    if (!this.running) return
    const seen = this.settled.see(this.signature())
    if (seen === 'pending') this.onStir()
    if (seen === 'changed') {
      // A change often comes in steps (link, then address): keep looking closely for a moment.
      this.fastUntil = Date.now() + NET_BURST_MS
      this.onChange()
    }
    this.schedule()
  }

  private schedule(soon?: number) {
    if (!this.running) return
    const now = Date.now()
    const wait = soon ?? nextLookMs({ now, fastUntil: this.fastUntil, waiting: this.settled.waiting, monitored: this.monitor !== null })
    // Only ever sooner: a burst moves a far look closer, never a close one further.
    if (this.timer && this.dueAt <= now + wait) return
    if (this.timer) clearTimeout(this.timer)
    this.dueAt = now + wait
    this.timer = setTimeout(() => this.look(), wait)
  }

  private startMonitor() {
    this.monitorRestart = null
    const command = monitorCommand(this.platform)
    if (!command || !this.running) return
    let heard = false
    let ended = false
    let buffer = ''
    const done = () => {
      if (ended) return
      ended = true
      if (this.monitor !== handle) return
      this.monitor = null
      if (!this.running) return
      if (heard) this.monitorQuiet = 0
      else this.monitorQuiet++
      // Missed changes while it was down are caught by the look this schedules.
      this.burst()
      if (this.monitorQuiet >= MONITOR_GIVE_UP) return
      const wait = Math.min(MONITOR_RESTART_MAX_MS, MONITOR_RESTART_MS * 2 ** this.monitorQuiet)
      this.monitorRestart = setTimeout(() => this.startMonitor(), wait)
    }
    let handle: { kill(): void }
    try {
      const child = spawn(command.bin, command.args, { stdio: ['ignore', 'pipe', 'ignore'] })
      child.stdout?.setEncoding('utf8')
      child.stdout?.on('data', (text: string) => {
        heard = true
        buffer += text
        let at: number
        let changed = false
        while ((at = buffer.indexOf('\n')) >= 0) {
          if (addressEvent(buffer.slice(0, at), this.platform)) changed = true
          buffer = buffer.slice(at + 1)
        }
        if (buffer.length > 64 * 1024) buffer = ''
        if (changed) this.burst(true)
      })
      child.on('error', done)
      child.on('close', done)
      handle = { kill: () => child.kill() }
    } catch {
      handle = { kill: () => {} }
      this.monitor = handle
      done()
      return
    }
    this.monitor = handle
  }
}
