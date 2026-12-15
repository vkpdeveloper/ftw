/**
 * The mirror's diagnostics: the numbers behind the delay readout, for the
 * panel that opens from it and for "Copy stats". Pure; the window feeds it
 * as video arrives, decodes and is dropped, and as clicks are timed
 * (shared/delay.ts). Exists only while the readout shows.
 *
 * - Click to picture over the last [CLICK_LOG] clicks: median and p95.
 * - First tap after idle: a click after [IDLE_MS] with no input, kept apart
 *   with its own median, as a phone and its Wi-Fi that rested answer slower.
 * - What this computer receives (bit rate over [RATE_WINDOW_MS]), decodes
 *   (frames a second, decoder queue) and drops to catch up (frames skipped
 *   and key frames asked with screen.key).
 * - What the phone says of its encoder, from a phone that sends screen.stats
 *   while asked (screen.set with `stats: true`): its bit rate now, frames a
 *   second out of the encoder, frames held back for a slow link, and video
 *   waiting for an ack. "—" for a phone that does not say.
 * - What tells a slow link from a phone whose Wi-Fi dozes: the route the
 *   session runs over; the press's round trip apart for presses sent right
 *   after video arrived (the phone's Wi-Fi was awake) and after a pause (it
 *   may have dozed); and, from newer phones, whether the phone keeps its
 *   Wi-Fi awake (screen.nudge, counted here as they arrive, so the panel
 *   shows whether they ran while it was controlled, not only at the moment
 *   it is read) and which Wi-Fi locks it holds.
 * - Whether the phone is on Wi-Fi or mobile data, and whether a phone that
 *   sends no frames has a still screen or holds its picture back (waiting
 *   for a key frame).
 */

import type { PathKind } from './bridge'
import { DELAY_IDLE_MS, median } from './delay'
import { WIFI } from './home'

/** Clicks the panel takes the median and p95 of. */
export const CLICK_LOG = 100

/** No input for this long makes the next click a first tap after idle. */
export const IDLE_MS = DELAY_IDLE_MS

/** Rates (bit rate, frames a second) are taken over this window. */
export const RATE_WINDOW_MS = 2_000

/** A phone that sends screen.stats sends them this often while asked. */
export const PHONE_STATS_MS = 2_000

/** The phone's numbers are left out once this old: it stopped sending them. */
export const PHONE_STATS_STALE_MS = 3 * PHONE_STATS_MS

/** Shown where a number is not known. */
export const UNKNOWN = '—'

/** The [p] percentile (0..100) by nearest rank; null for none. */
export function percentile(values: readonly number[], p: number): number | null {
  const sorted = values.filter((v) => Number.isFinite(v)).sort((a, b) => a - b)
  if (!sorted.length) return null
  const rank = Math.ceil((Math.min(100, Math.max(0, p)) / 100) * sorted.length)
  return sorted[Math.max(0, rank - 1)]
}

/** Click to picture times, the newest last, kept to the last [CLICK_LOG]; first taps after idle apart. */
export class ClickLog {
  private readonly all: number[] = []
  private readonly idle: number[] = []

  constructor(private readonly keep = CLICK_LOG) {}

  add(total: number, idle: boolean) {
    if (!Number.isFinite(total) || total < 0) return
    push(this.all, total, this.keep)
    if (idle) push(this.idle, total, this.keep)
  }

  get stats(): ClickStats {
    return {
      median: median(this.all),
      p95: percentile(this.all, 95),
      count: this.all.length,
      idleMedian: median(this.idle),
      idleLast: this.idle.length ? this.idle[this.idle.length - 1] : null,
      idleCount: this.idle.length,
    }
  }
}

export interface ClickStats {
  median: number | null
  p95: number | null
  count: number
  /** First taps after idle. */
  idleMedian: number | null
  idleLast: number | null
  idleCount: number
}

function push(list: number[], value: number, keep: number) {
  list.push(value)
  if (list.length > keep) list.splice(0, list.length - keep)
}

/** Press round trips, the newest last, apart by whether the phone's Wi-Fi was surely awake (shared/delay.ts). */
export class LinkLog {
  private readonly awake: number[] = []
  private readonly pause: number[] = []

  constructor(private readonly keep = CLICK_LOG) {}

  add(link: number, awake: boolean) {
    if (!Number.isFinite(link) || link < 0) return
    push(awake ? this.awake : this.pause, link, this.keep)
  }

  get stats(): LinkStats {
    return { awake: median(this.awake), awakeCount: this.awake.length, pause: median(this.pause), pauseCount: this.pause.length }
  }
}

export interface LinkStats {
  /** Presses sent right after video arrived. */
  awake: number | null
  awakeCount: number
  /** Presses sent after a pause in the video. */
  pause: number | null
  pauseCount: number
}

/** Amounts over the last [span] ms: their sum a second, and their largest. */
export class SlidingWindow {
  private readonly items: { at: number; value: number }[] = []
  private first: number | null = null

  constructor(private readonly span = RATE_WINDOW_MS) {}

  add(at: number, value = 1) {
    if (!Number.isFinite(at) || !Number.isFinite(value)) return
    this.first ??= at
    this.items.push({ at, value })
    this.trim(at)
  }

  /** The sum a second; null before anything came. Early on, over the time since the first. */
  perSecond(now: number): number | null {
    if (this.first === null) return null
    this.trim(now)
    const covered = Math.min(this.span, Math.max(now - this.first, MIN_COVERED_MS))
    let sum = 0
    for (const item of this.items) sum += item.value
    return (sum * 1000) / covered
  }

  /** The largest in the window; null when it holds none. */
  max(now: number): number | null {
    this.trim(now)
    let most: number | null = null
    for (const item of this.items) most = most === null ? item.value : Math.max(most, item.value)
    return most
  }

  private trim(now: number) {
    const from = now - this.span
    let drop = 0
    while (drop < this.items.length && this.items[drop].at <= from) drop++
    if (drop) this.items.splice(0, drop)
  }
}

/** A rate from the first moments after the first item is not taken over less than this. */
const MIN_COVERED_MS = 500

/** One screen.stats from the phone: numbers it may leave out. */
export interface PhoneScreenStats {
  /** Bits a second the encoder runs at now. */
  bitrate?: number
  /** Frames out of the encoder in the [ms] since the last. */
  frames?: number
  /** Frames held back for a slow link in that time. */
  dropped?: number
  ms?: number
  /** Video bytes sent and waiting for this computer's ack now. */
  unacked?: number
  /** The phone keeps its Wi-Fi awake now, sending screen.nudge. */
  nudge?: boolean
  /** The Wi-Fi locks the phone holds: lowLatency, highPerf. */
  wifiLock?: string[]
  /** ftw is in front on the phone with its screen on, which Android's low-latency lock needs. */
  inFront?: boolean
  /** The network the phone is on: wifi, mobile, other. */
  net?: string
  /** Its Wi-Fi signal in dBm. */
  rssi?: number
  /** How long the phone's encoder has given no frame, in ms. */
  idleMs?: number
  /** The phone holds frames back now: behind, or waiting for a key frame. */
  held?: boolean
  /** Added here: screen.nudge messages that arrived since the last screen.stats. */
  nudgesSeen?: number
}

/** The numbers in a screen.stats message, each only when it is a number 0 or more; null for no message. */
export function parseScreenStats(message: unknown): PhoneScreenStats | null {
  if (!message || typeof message !== 'object') return null
  const m = message as Record<string, unknown>
  const out: PhoneScreenStats = {}
  for (const key of ['bitrate', 'frames', 'dropped', 'ms', 'unacked', 'idleMs', 'nudgesSeen'] as const) {
    const v = m[key]
    if (typeof v === 'number' && Number.isFinite(v) && v >= 0) out[key] = v
  }
  for (const key of ['nudge', 'inFront', 'held'] as const) if (typeof m[key] === 'boolean') out[key] = m[key]
  if (typeof m.net === 'string' && m.net) out.net = m.net.slice(0, 20)
  if (typeof m.rssi === 'number' && Number.isFinite(m.rssi) && m.rssi < 0 && m.rssi >= -127) out.rssi = m.rssi
  if (Array.isArray(m.wifiLock)) out.wifiLock = m.wifiLock.filter((l): l is string => typeof l === 'string')
  return out
}

/** Whether the phone sends screen.stats: not known yet, no (an older phone), or yes. */
export type PhoneStatsSupport = 'unknown' | 'no' | 'yes'

/** The diagnostics at one moment. */
export interface DiagnosticsSnapshot {
  clicks: ClickStats
  links: LinkStats
  /** Video bits a second received here. */
  received: number | null
  /** Frames decoded a second here. */
  decoded: number | null
  /** The decoder's queue now, and its largest in the window. */
  queue: number
  queuePeak: number | null
  /** Frames this computer skipped to catch up or while waiting for a key frame. */
  skipped: number
  /** Key frames asked of the phone (screen.key). */
  keyAsks: number
  phone: {
    support: PhoneStatsSupport
    bitrate: number | null
    fps: number | null
    /** Frames the phone held back since the panel asked. */
    dropped: number | null
    unacked: number | null
    /** Whether the phone keeps its Wi-Fi awake, and its Wi-Fi locks; null for a phone that does not say. */
    radio: { nudge: boolean; wifiLock: string[]; inFront: boolean | null } | null
    /** screen.nudge messages that arrived since the panel asked; null before any count came. */
    nudges: number | null
    /** The network the phone is on, and its Wi-Fi signal; null for a phone that does not say. */
    network: { net: string; rssi: number | null } | null
    /** How long the encoder gave nothing, and whether frames are held back; null for a phone that does not say. */
    video: { idleMs: number | null; held: boolean } | null
  }
}

/** Gathers the numbers; the window calls it, [now] in ms on one clock (performance.now). */
export class MirrorDiagnostics {
  readonly clicks = new ClickLog()
  readonly links = new LinkLog()
  private readonly bytes = new SlidingWindow()
  private readonly frames = new SlidingWindow()
  private readonly queues = new SlidingWindow()
  private queue = 0
  private skipped = 0
  private keyAsks = 0
  private support: PhoneStatsSupport = 'unknown'
  private phone: {
    at: number
    bitrate: number | null
    fps: number | null
    unacked: number | null
    radio: DiagnosticsSnapshot['phone']['radio']
    network: DiagnosticsSnapshot['phone']['network']
    video: DiagnosticsSnapshot['phone']['video']
  } | null = null
  private phoneDropped: number | null = null
  private nudges: number | null = null

  /** Video bytes came in. */
  received(bytes: number, at: number) {
    this.bytes.add(at, bytes)
  }

  /** A picture came out of the decoder. */
  decoded(at: number) {
    this.frames.add(at)
  }

  /** A frame went into the decoder, with [size] in its queue. */
  queued(size: number, at: number) {
    this.queue = Math.max(0, size)
    this.queues.add(at, this.queue)
  }

  /** A frame was skipped here: the decoder was behind or waited for a key frame. */
  skip() {
    this.skipped++
  }

  /** A key frame was asked of the phone. */
  askedKey() {
    this.keyAsks++
  }

  /** What the phone answered to screen.set with `stats: true`. */
  phoneSupport(yes: boolean) {
    this.support = yes ? 'yes' : 'no'
  }

  /** A screen.stats from the phone. */
  phoneStats(stats: PhoneScreenStats, at: number) {
    this.support = 'yes'
    const fps = stats.frames !== undefined && stats.ms ? (stats.frames * 1000) / stats.ms : null
    const radio = stats.nudge === undefined && stats.wifiLock === undefined ? null : { nudge: stats.nudge === true, wifiLock: stats.wifiLock ?? [], inFront: stats.inFront ?? null }
    const network = stats.net === undefined ? null : { net: stats.net, rssi: stats.rssi ?? null }
    const video = stats.held === undefined ? null : { idleMs: stats.idleMs ?? null, held: stats.held }
    this.phone = { at, bitrate: stats.bitrate ?? null, fps, unacked: stats.unacked ?? null, radio, network, video }
    if (stats.dropped !== undefined) this.phoneDropped = (this.phoneDropped ?? 0) + stats.dropped
    if (stats.nudgesSeen !== undefined) this.nudges = (this.nudges ?? 0) + stats.nudgesSeen
  }

  snapshot(now: number): DiagnosticsSnapshot {
    const fresh = this.phone && now - this.phone.at <= PHONE_STATS_STALE_MS ? this.phone : null
    const bytes = this.bytes.perSecond(now)
    return {
      clicks: this.clicks.stats,
      links: this.links.stats,
      received: bytes === null ? null : bytes * 8,
      decoded: this.frames.perSecond(now),
      queue: this.queue,
      queuePeak: this.queues.max(now),
      skipped: this.skipped,
      keyAsks: this.keyAsks,
      phone: {
        support: this.support,
        bitrate: fresh?.bitrate ?? null,
        fps: fresh?.fps ?? null,
        dropped: this.phoneDropped,
        unacked: fresh?.unacked ?? null,
        radio: fresh?.radio ?? null,
        nudges: this.nudges,
        network: fresh?.network ?? null,
        video: fresh?.video ?? null,
      },
    }
  }
}

export const NO_DIAGNOSTICS: DiagnosticsSnapshot = new MirrorDiagnostics().snapshot(0)

/** One line of the panel. */
export interface DiagnosticsRow {
  label: string
  value: string
}

const ms = (v: number | null) => (v === null ? UNKNOWN : `${Math.round(v)} ms`)
const plural = (n: number, one: string, many = `${one}s`) => `${n} ${n === 1 ? one : many}`

/** Bits a second, as Mbit/s or kbit/s. */
export function formatBitrate(bits: number | null): string {
  if (bits === null || !Number.isFinite(bits)) return UNKNOWN
  if (bits >= 1_000_000) return `${(bits / 1_000_000).toFixed(1)} Mbit/s`
  return `${Math.round(bits / 1000)} kbit/s`
}

/** Bytes, as KB or MB. */
export function formatBytes(bytes: number | null): string {
  if (bytes === null || !Number.isFinite(bytes)) return UNKNOWN
  if (bytes >= 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
  return `${Math.round(bytes / 1024)} KB`
}

const fps = (v: number | null) => (v === null ? UNKNOWN : `${Math.round(v)} fps`)

/** Seconds, rounded, for a time a person reads: "12 s". */
const seconds = (msValue: number) => `${Math.max(1, Math.round(msValue / 1000))} s`

/**
 * The phone encoder's line: its bit rate and frames a second, and for a phone
 * that sends no frames, why: its screen is still (nothing changed for a
 * while, and Android does not repeat it on this phone), or it holds the
 * picture back (behind, or waiting for a key frame).
 */
export function encoderLine(p: DiagnosticsSnapshot['phone']): string {
  if (p.bitrate === null && p.fps === null) return UNKNOWN
  const line = `${formatBitrate(p.bitrate)}, ${fps(p.fps)}`
  const v = p.video
  if (!v) return line
  if (v.held) return `${line}, holding frames back for a key frame`
  if (p.fps !== null && p.fps < 1 && v.idleMs !== null && v.idleMs >= 1000) return `${line}, screen still for ${seconds(v.idleMs)}`
  return line
}

/** The phone's network: "Wi-Fi, -61 dBm", "mobile data, not Wi-Fi"; "—" for a phone that does not say. */
export function networkLine(network: DiagnosticsSnapshot['phone']['network']): string {
  if (!network) return UNKNOWN
  if (network.net === 'wifi') return network.rssi === null ? WIFI : `${WIFI}, ${Math.round(network.rssi)} dBm`
  if (network.net === 'mobile') return `mobile data, not ${WIFI}`
  return `no ${WIFI}`
}

/** The press's round trip right after video and after a pause, with how many of each. */
export function linkSplit(l: LinkStats): string {
  if (!l.awakeCount && !l.pauseCount) return UNKNOWN
  const part = (v: number | null, n: number, what: string) => (n ? `${ms(v)} ${what} (${n})` : `${UNKNOWN} ${what}`)
  return `${part(l.awake, l.awakeCount, 'right after video')}, ${part(l.pause, l.pauseCount, 'after a pause')}`
}

/**
 * Whether the phone keeps its Wi-Fi awake, and which locks it holds; "—" for
 * a phone that does not say. [nudges]: how many keep-awake nudges arrived
 * since the panel asked. The panel is read with the pointer off the mirror,
 * when the phone has stopped (5 s after the last input), so this says whether
 * they ran at all.
 */
export function radioLine(radio: DiagnosticsSnapshot['phone']['radio'], nudges: number | null = null): string {
  if (!radio) return UNKNOWN
  let awake = radio.nudge ? 'kept awake' : 'not kept awake'
  if (!radio.nudge && nudges !== null) awake = nudges > 0 ? `kept awake while controlled (${nudges} nudges), not now` : 'not kept awake (no nudges arrived)'
  const lowLatency = radio.wifiLock.includes('lowLatency')
  let lock: string
  if (lowLatency && radio.inFront === false) lock = 'low-latency lock held, unused while CalmOS is not in front'
  else if (lowLatency) lock = 'low-latency lock held'
  else if (radio.wifiLock.includes('highPerf')) lock = 'high-performance lock held'
  else lock = `no ${WIFI} lock`
  return `${awake}, ${lock}`
}

/** What is known of the route, for [routeLine] (shared/bridge.ts LivePhone). */
export interface RouteFacts {
  relayed?: boolean
  /** Older name: Tailscale reaches the phone directly on this computer's network. */
  tailnetOnLan?: boolean
  tailnetVia?: 'lan' | 'private' | 'internet' | 'relay' | 'unknown'
  phoneWifi?: 'here' | 'elsewhere' | 'none'
  lanRefused?: boolean
  routeHeld?: boolean
}

/**
 * How the session runs, for the panel: "Same Wi-Fi, direct", "USB cable",
 * and over Tailscale how it reaches the phone ("Tailscale, direct on this
 * network", "Tailscale, direct over the internet", "Tailscale, relayed"),
 * then, from a phone that says where its own Wi-Fi is, whether that is this
 * computer's network, which tells a phone that is near from one that is
 * not: "Tailscale, direct over the internet; the phone is on another Wi-Fi".
 * Null while not connected.
 */
export function routeLine(path: PathKind | null | undefined, facts: RouteFacts = {}): string | null {
  if (!path) return null
  if (path === 'usb') return 'USB cable'
  if (path === 'lan') return `Same ${WIFI}, direct`
  if (path === 'relay') return 'Relay'
  const via = facts.relayed ? 'relay' : (facts.tailnetVia ?? (facts.tailnetOnLan ? 'lan' : undefined))
  const how =
    via === 'relay'
      ? 'Tailscale, relayed'
      : via === 'lan'
        ? 'Tailscale, direct on this network'
        : via === 'private'
          ? 'Tailscale, direct over another local network'
          : via === 'internet'
            ? 'Tailscale, direct over the internet'
            : via === 'unknown'
              ? 'Tailscale (Tailscale did not say how)'
              : 'Tailscale, direct'
  const where =
    facts.phoneWifi === 'here'
      ? facts.lanRefused
        ? `the phone is on this ${WIFI} but did not answer there`
        : facts.routeHeld
          ? `the phone is on this ${WIFI}; moving there once the share ends`
          : `the phone is on this ${WIFI}`
      : facts.phoneWifi === 'elsewhere'
        ? `the phone is on another ${WIFI}`
        : facts.phoneWifi === 'none'
          ? `the phone is not on ${WIFI}`
          : null
  return where ? `${how}; ${where}` : how
}

/**
 * The panel's lines for [s]; [delay]: the readout's own medians of the last
 * few clicks; [route]: how the session runs ("Tailscale, direct"), when known.
 */
export function diagnosticsRows(
  s: DiagnosticsSnapshot,
  delay: { link: number | null; phone: number | null; desktop: number | null },
  route: string | null = null,
): DiagnosticsRow[] {
  const c = s.clicks
  const clicks = c.count ? `${ms(c.median)} median, ${ms(c.p95)} p95 (${plural(c.count, 'click')})` : UNKNOWN
  const idle = c.idleCount ? `${ms(c.idleMedian)} median, last ${ms(c.idleLast)} (${plural(c.idleCount, 'tap')})` : UNKNOWN
  const peak = s.queuePeak === null ? '' : `, peak ${s.queuePeak}`
  const p = s.phone
  return [
    { label: 'Route', value: route ?? UNKNOWN },
    { label: 'Click to picture', value: clicks },
    { label: 'First tap after idle', value: idle },
    { label: 'Link round trip', value: ms(delay.link) },
    { label: 'Round trip, split', value: linkSplit(s.links) },
    { label: 'Phone and video (estimate)', value: ms(delay.phone) },
    { label: 'This computer (decode and draw)', value: ms(delay.desktop) },
    { label: 'Video received', value: formatBitrate(s.received) },
    { label: 'Decoded', value: s.decoded === null ? UNKNOWN : `${fps(s.decoded)}, queue ${s.queue}${peak}` },
    { label: 'Dropped here', value: `${plural(s.skipped, 'frame')}, ${plural(s.keyAsks, 'key frame')} asked` },
    { label: 'Phone encoder', value: encoderLine(p) },
    { label: 'Dropped on the phone', value: p.dropped === null ? UNKNOWN : plural(p.dropped, 'frame') },
    { label: 'Waiting for ack', value: formatBytes(p.unacked) },
    { label: 'Phone network', value: networkLine(p.network) },
    { label: `Phone ${WIFI}`, value: radioLine(p.radio, p.nudges) },
  ]
}

/** The rows as plain text to paste, with a line on a phone that sends no numbers of its own. */
export function diagnosticsText(rows: readonly DiagnosticsRow[], support: PhoneStatsSupport): string {
  const lines = ['Phone screen stats', ...rows.map((r) => `${r.label}: ${r.value}`)]
  if (support === 'no') lines.push('The phone does not send its own numbers (an older CalmOS).')
  return lines.join('\n')
}
