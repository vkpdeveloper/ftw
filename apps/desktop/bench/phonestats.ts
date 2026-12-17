// The pure half of bench/phone-bench.ts: reading what the phone and the app
// say (adb's battery and batterystats dumps, `ps`, the phone screen's Copy
// stats), turning two battery readings into drain, and comparing a run with
// the 0.1.80 baseline or with an earlier run. Nothing here talks to a phone.

// ---- measures -----------------------------------------------------------------

export type Better = 'lower' | 'higher'

export interface MeasureInfo {
  label: string
  unit: string
  better: Better
}

/** Every number a run can hold, by key. A phase's own measures are named `phase.<phase>.<part>` ([phaseMeasure]). */
export const MEASURES: Record<string, MeasureInfo> = {
  'link.rttMs': { label: 'Link round trip', unit: 'ms', better: 'lower' },
  'link.rttAwakeMs': { label: 'Round trip right after video', unit: 'ms', better: 'lower' },
  'link.rttPauseMs': { label: 'Round trip after a pause', unit: 'ms', better: 'lower' },
  'link.connectMedianMs': { label: 'Connect, dial to secure session (median)', unit: 'ms', better: 'lower' },
  'link.connectP95Ms': { label: 'Connect, dial to secure session (p95)', unit: 'ms', better: 'lower' },
  'link.backAfterDropMs': { label: 'Back after a drop (median)', unit: 'ms', better: 'lower' },
  'mirror.clickMedianMs': { label: 'Click to picture (median)', unit: 'ms', better: 'lower' },
  'mirror.clickP95Ms': { label: 'Click to picture (p95)', unit: 'ms', better: 'lower' },
  'mirror.idleTapMs': { label: 'First tap after idle (median)', unit: 'ms', better: 'lower' },
  'mirror.firstPictureMs': { label: 'First picture after asking', unit: 'ms', better: 'lower' },
  'mirror.droppedOnPhone': { label: 'Frames dropped on the phone', unit: 'frames', better: 'lower' },
  'mirror.droppedHere': { label: 'Frames dropped on the Mac', unit: 'frames', better: 'lower' },
  'mirror.waitingAckKB': { label: 'Waiting for ack', unit: 'KB', better: 'lower' },
  'bar.replyMedianMs': { label: 'Bar: Enter to reply (median)', unit: 'ms', better: 'lower' },
  'bar.replyP95Ms': { label: 'Bar: Enter to reply (p95)', unit: 'ms', better: 'lower' },
  'mcp.sessionStartMs': { label: 'MCP: first call, starts the agent session', unit: 'ms', better: 'lower' },
  'mcp.callMedianMs': { label: 'MCP: any call (median)', unit: 'ms', better: 'lower' },
  'mcp.callP95Ms': { label: 'MCP: any call (p95)', unit: 'ms', better: 'lower' },
  'mcp.roundMs': { label: 'MCP: one round of the script (median)', unit: 'ms', better: 'lower' },
}

/** What each phase measures: battery for all, and for an agent phase the speed of its calls too. */
export const PHASE_PARTS = {
  phoneMa: { label: 'phone drain', unit: 'mA', better: 'lower' },
  appMah: { label: 'CalmOS energy (batterystats)', unit: 'mAh/h', better: 'lower' },
  appCpu: { label: 'CalmOS CPU', unit: 's/min', better: 'lower' },
  levelPerHour: { label: 'battery level drop', unit: '%/h', better: 'lower' },
  callMs: { label: 'MCP call (median)', unit: 'ms', better: 'lower' },
  roundMs: { label: 'one round of the script (median)', unit: 'ms', better: 'lower' },
} satisfies Record<string, MeasureInfo>
export type PhasePart = keyof typeof PHASE_PARTS

/** `phase.<phase>.<part>`, e.g. phase.idle.appMah. */
export const phaseMeasure = (phase: string, part: PhasePart) => `phase.${phase}.${part}`

/** What a key means, phase measures included; null for one this version doesn't know. */
export function measureInfo(key: string): MeasureInfo | null {
  if (MEASURES[key]) return MEASURES[key]
  const m = /^phase\.([a-z0-9-]+)\.([A-Za-z]+)$/.exec(key)
  if (m && m[2] in PHASE_PARTS) {
    const part = PHASE_PARTS[m[2] as PhasePart]
    return { ...part, label: `${m[1]}: ${part.label}` }
  }
  if (/^mcp\.tool\.[a-z_]+\.(median|p95)Ms$/.test(key)) {
    const [, , tool, which] = key.split('.')
    return { label: `MCP: ${tool} (${which === 'medianMs' ? 'median' : 'p95'})`, unit: 'ms', better: 'lower' }
  }
  return null
}

export type Metrics = Record<string, number>

// ---- numbers ------------------------------------------------------------------

/** The [p] percentile (0..100) by nearest rank; null for none. */
export function percentile(values: readonly number[], p: number): number | null {
  const sorted = values.filter((v) => Number.isFinite(v)).sort((a, b) => a - b)
  if (!sorted.length) return null
  const rank = Math.ceil((Math.min(100, Math.max(0, p)) / 100) * sorted.length)
  return sorted[Math.max(0, rank - 1)]
}

/** "171 ms", "1.2 s", "8200" -> ms; null for "—" or anything else. */
export function parseMs(text: string | undefined): number | null {
  if (!text) return null
  const m = /(-?\d+(?:\.\d+)?)\s*(ms|s)?\b/.exec(text)
  if (!m) return null
  const v = Number(m[1])
  return m[2] === 's' ? v * 1000 : v
}

// ---- the phone screen's Copy stats ---------------------------------------------

export interface CopyStats {
  route: string | null
  metrics: Metrics
  /** MCP tools from the "Phone agents" block: round trip median and p95, ms, and the phone's settle median. */
  agents: Record<string, { n: number; median: number | null; p95: number | null; settle: number | null }>
}

/**
 * Reads the text "Copy stats" puts on the clipboard (shared/diagnostics.ts,
 * shared/bartiming.ts, main/mcp/timings.ts, shared/linktiming.ts), from any
 * version: a line it doesn't have is left out.
 */
export function parseCopyStats(text: string): CopyStats {
  const rows = new Map<string, string>()
  const agents: CopyStats['agents'] = {}
  for (const raw of text.split(/\r?\n/)) {
    const line = raw.trim()
    const agent = /^([a-z_.]{1,40}) \((\d+)\): round trip ([\d.]+|—)\/([\d.]+|—)(.*)$/.exec(line)
    if (agent) {
      const settle = /settle ([\d.]+)\//.exec(agent[5])
      agents[agent[1]] = { n: Number(agent[2]), median: num(agent[3]), p95: num(agent[4]), settle: settle ? Number(settle[1]) : null }
      continue
    }
    const i = line.indexOf(': ')
    if (i > 0 && !rows.has(line.slice(0, i))) rows.set(line.slice(0, i), line.slice(i + 2))
  }
  const metrics: Metrics = {}
  const put = (key: string, value: number | null) => {
    if (value !== null && Number.isFinite(value)) metrics[key] = value
  }
  const pair = (label: string): [number | null, number | null] => {
    const v = rows.get(label)
    const m = v ? /([\d.]+) ms median, ([\d.]+|—) ms p95/.exec(v) : null
    return m ? [Number(m[1]), num(m[2])] : [null, null]
  }
  const [clickMedian, clickP95] = pair('Click to picture')
  put('mirror.clickMedianMs', clickMedian)
  put('mirror.clickP95Ms', clickP95)
  const idle = rows.get('First tap after idle')
  put('mirror.idleTapMs', idle && idle !== '—' ? parseMs(idle) : null)
  put('link.rttMs', parseMs(rows.get('Link round trip')))
  const split = rows.get('Round trip, split') ?? ''
  const awake = /([\d.]+) ms right after video/.exec(split)
  const pause = /([\d.]+) ms after a pause/.exec(split)
  put('link.rttAwakeMs', awake ? Number(awake[1]) : null)
  put('link.rttPauseMs', pause ? Number(pause[1]) : null)
  put('mirror.firstPictureMs', parseMs(rows.get('First picture after asking')))
  const onPhone = /(\d+) frames?/.exec(rows.get('Dropped on the phone') ?? '')
  put('mirror.droppedOnPhone', onPhone ? Number(onPhone[1]) : null)
  const here = /^(\d+) frames?/.exec(rows.get('Dropped here') ?? '')
  put('mirror.droppedHere', here ? Number(here[1]) : null)
  const ack = /([\d.]+) (KB|MB)/.exec(rows.get('Waiting for ack') ?? '')
  put('mirror.waitingAckKB', ack ? Number(ack[1]) * (ack[2] === 'MB' ? 1024 : 1) : null)
  const [replyMedian, replyP95] = pair('Enter to reply')
  put('bar.replyMedianMs', replyMedian)
  put('bar.replyP95Ms', replyP95)
  const [connectMedian, connectP95] = pair('Connect (dial to secure session)')
  put('link.connectMedianMs', connectMedian)
  put('link.connectP95Ms', connectP95)
  const back = /([\d.]+) ms median/.exec(rows.get('Back after a drop') ?? '')
  put('link.backAfterDropMs', back ? Number(back[1]) : null)
  const route = rows.get('Route')
  return { route: route && route !== '—' ? route : null, metrics, agents }
}

const num = (s: string): number | null => (s === '—' ? null : Number.isFinite(Number(s)) ? Number(s) : null)

// ---- adb: battery, batterystats, ps ---------------------------------------------

export interface BatteryState {
  level: number | null
  /** µAh left, from the fuel gauge; null where the phone doesn't say. */
  chargeUah: number | null
  /** On a charger, USB, dock or wireless: drain can't be read then. */
  plugged: boolean
  /** °C */
  temperature: number | null
}

/** `adb shell dumpsys battery`. */
export function parseBattery(text: string): BatteryState {
  const field = (name: string) => {
    const m = new RegExp(`^\\s*${name}:\\s*(.+?)\\s*$`, 'mi').exec(text)
    return m ? m[1] : null
  }
  const plugged = ['AC powered', 'USB powered', 'Wireless powered', 'Dock powered'].some((name) => field(name) === 'true')
  const level = Number(field('level'))
  const scale = Number(field('scale') ?? 100)
  let charge = Number(field('Charge counter'))
  // The fuel gauge says µAh; a few phones say mAh (a 5000 mAh battery reads 5000, not 5,000,000).
  if (Number.isFinite(charge) && charge > 0 && charge < 100_000) charge *= 1000
  const temp = Number(field('temperature'))
  return {
    level: Number.isFinite(level) && scale > 0 ? (level * 100) / scale : null,
    chargeUah: Number.isFinite(charge) && charge > 0 ? charge : null,
    plugged,
    temperature: Number.isFinite(temp) ? temp / 10 : null,
  }
}

/** `pm list packages -U <pkg>`: the app's uid, e.g. 10234. */
export function parseUid(text: string, pkg: string): number | null {
  for (const line of text.split(/\r?\n/)) {
    const m = /^package:(\S+)\s+uid:(\d+)/.exec(line.trim())
    if (m && m[1] === pkg) return Number(m[2])
  }
  return null
}

/** batterystats' name for a uid: 10234 -> u0a234. */
export function uidName(uid: number): string {
  const user = Math.floor(uid / 100_000)
  const app = uid % 100_000
  return app >= 10_000 ? `u${user}a${app - 10_000}` : String(app)
}

/**
 * The app's estimated energy in mAh from `dumpsys batterystats`'s "Estimated
 * power use" section since the phone was unplugged: "UID u0a234: 1.23 ..."
 * (Android 12 and later) or "Uid u0a234: 1.23 ..." (older).
 */
export function parseAppMah(text: string, uid: number): number | null {
  const name = uidName(uid)
  const m = new RegExp(`^\\s*(?:UID|Uid)\\s+${name}:\\s*([\\d.]+)`, 'm').exec(text)
  return m ? Number(m[1]) : null
}

/** "1:02:03", "12:34.56" (TIME+: minutes:seconds.hundredths), "00:01:02" -> seconds. */
export function parseCpuTime(text: string): number | null {
  const parts = text.trim().split(':').map(Number)
  if (!parts.length || parts.some((p) => !Number.isFinite(p))) return null
  return parts.reduce((total, p) => total * 60 + p, 0)
}

/**
 * CPU seconds of every process of [pkg] (`pkg` and `pkg:service`) from
 * `ps -A -o TIME+,NAME`. A process that started or ended between two reads
 * makes the difference low; the bench says so when the pids changed.
 */
export function parseAppCpu(text: string, pkg: string): { seconds: number; processes: number } | null {
  let seconds = 0
  let processes = 0
  for (const line of text.split(/\r?\n/)) {
    const m = /^\s*(\S+)\s+(\S+)\s*$/.exec(line)
    if (!m || (m[2] !== pkg && !m[2].startsWith(`${pkg}:`))) continue
    const s = parseCpuTime(m[1])
    if (s === null) continue
    seconds += s
    processes++
  }
  return processes ? { seconds, processes } : null
}

export interface BatteryReading {
  at: number
  battery: BatteryState
  appMah: number | null
  appCpu: number | null
}

export interface PhaseDrain {
  minutes: number
  /** Whole phone, from the fuel gauge: mA. */
  phoneMa: number | null
  /** CalmOS's own energy from batterystats, per hour: mAh/h. */
  appMah: number | null
  /** CalmOS's CPU, seconds per minute. */
  appCpu: number | null
  levelPerHour: number | null
  /** Why a number is missing or can't be trusted. */
  notes: string[]
}

/** What one phase cost, from the readings at its start and end. */
export function drainBetween(a: BatteryReading, b: BatteryReading): PhaseDrain {
  const hours = (b.at - a.at) / 3_600_000
  const notes: string[] = []
  const out: PhaseDrain = { minutes: hours * 60, phoneMa: null, appMah: null, appCpu: null, levelPerHour: null, notes }
  if (hours <= 0) return out
  if (a.battery.plugged || b.battery.plugged) notes.push('the phone was on power, so drain is not real')
  if (a.battery.chargeUah !== null && b.battery.chargeUah !== null) {
    const used = a.battery.chargeUah - b.battery.chargeUah
    if (used >= 0) out.phoneMa = used / 1000 / hours
    else notes.push('the fuel gauge went up (charging?)')
    if (used === 0) notes.push('the fuel gauge did not move: run longer for a phone number')
  } else notes.push('the phone does not report its charge counter')
  if (a.battery.level !== null && b.battery.level !== null) out.levelPerHour = (a.battery.level - b.battery.level) / hours
  if (a.appMah !== null && b.appMah !== null) {
    if (b.appMah >= a.appMah) out.appMah = (b.appMah - a.appMah) / hours
    else notes.push('batterystats started again (the phone was charged?)')
  }
  if (a.appCpu !== null && b.appCpu !== null) {
    if (b.appCpu >= a.appCpu) out.appCpu = (b.appCpu - a.appCpu) / (hours * 60)
    else notes.push('CalmOS restarted during the phase, so its CPU is left out')
  }
  return out
}

// ---- runs and comparing ----------------------------------------------------------

export interface RunFile {
  label: string
  /** ISO time the run ended. */
  at?: string
  build?: string
  route?: string | null
  /** Where the numbers came from, for a baseline. */
  source?: string
  metrics: Metrics
  /** Free notes: what was on, what went wrong. */
  notes?: string[]
}

export interface CompareRow {
  key: string
  label: string
  unit: string
  before: number | null
  after: number | null
  /** after/before - 1, as a percentage; null where either is missing. */
  change: number | null
  verdict: 'better' | 'worse' | 'same' | ''
}

/** Changes smaller than this, in percent, are "same": a phone's numbers move that much from run to run. */
export const SAME_WITHIN = 10

export function compare(before: RunFile, after: RunFile): CompareRow[] {
  const keys = [...new Set([...Object.keys(before.metrics), ...Object.keys(after.metrics)])]
  const order = (key: string) => {
    const i = Object.keys(MEASURES).indexOf(key)
    return i >= 0 ? i : key.startsWith('phase.') ? 1000 : 2000
  }
  keys.sort((a, b) => order(a) - order(b) || a.localeCompare(b))
  const rows: CompareRow[] = []
  for (const key of keys) {
    const info = measureInfo(key)
    if (!info) continue
    const b = before.metrics[key] ?? null
    const a = after.metrics[key] ?? null
    let change: number | null = null
    let verdict: CompareRow['verdict'] = ''
    if (a !== null && b !== null) {
      change = b === 0 ? (a === 0 ? 0 : null) : (a / b - 1) * 100
      if (change !== null) verdict = Math.abs(change) < SAME_WITHIN ? 'same' : (change < 0) === (info.better === 'lower') ? 'better' : 'worse'
      else verdict = (a > b) === (info.better === 'lower') ? 'worse' : 'better'
    }
    rows.push({ key, label: info.label, unit: info.unit, before: b, after: a, change, verdict })
  }
  return rows
}

const show = (v: number | null, unit: string) => {
  if (v === null) return '—'
  const digits = Math.abs(v) >= 100 ? 0 : Math.abs(v) >= 10 ? 1 : 2
  return `${v.toFixed(digits)} ${unit}`
}

/** The comparison as a Markdown table, with the routes when they differ. */
export function compareTable(before: RunFile, after: RunFile): string {
  const rows = compare(before, after)
  const lines = [`| Measure | ${before.label} | ${after.label} | Change |`, '|---|---|---|---|']
  for (const r of rows) {
    const change = r.change === null ? '' : `${r.change > 0 ? '+' : ''}${Math.round(r.change)}%`
    lines.push(`| ${r.label} | ${show(r.before, r.unit)} | ${show(r.after, r.unit)} | ${[change, r.verdict].filter(Boolean).join(', ')} |`)
  }
  if (before.route && after.route && before.route !== after.route) {
    lines.push('', `Routes differ: ${before.label} ran over "${before.route}", ${after.label} over "${after.route}". Round trips and click times follow the route, so compare those with care.`)
  }
  return lines.join('\n')
}

/** Median and p95 of each tool's call times, and of all calls, as run metrics. */
export function mcpMetrics(calls: readonly { tool: string; ms: number; first?: boolean; ok?: boolean }[], rounds: readonly number[]): Metrics {
  const out: Metrics = {}
  // A failed call is often a fast error, so it would make a broken run look quick: only calls that worked count.
  const worked = calls.filter((c) => c.ok !== false)
  const first = worked.find((c) => c.first)
  if (first) out['mcp.sessionStartMs'] = first.ms
  const rest = worked.filter((c) => !c.first)
  const all = rest.map((c) => c.ms)
  const put = (key: string, v: number | null) => {
    if (v !== null) out[key] = v
  }
  put('mcp.callMedianMs', percentile(all, 50))
  put('mcp.callP95Ms', percentile(all, 95))
  put('mcp.roundMs', percentile(rounds, 50))
  const tools = [...new Set(rest.map((c) => c.tool))]
  for (const tool of tools) {
    const times = rest.filter((c) => c.tool === tool).map((c) => c.ms)
    put(`mcp.tool.${tool}.medianMs`, percentile(times, 50))
    put(`mcp.tool.${tool}.p95Ms`, percentile(times, 95))
  }
  return out
}

/** A phase's drain, and for an agent phase its call and round medians, as run metrics. */
export function phaseMetrics(phase: string, drain: PhaseDrain | null, speed: { calls?: readonly number[]; rounds?: readonly number[] } = {}): Metrics {
  const out: Metrics = {}
  const put = (part: PhasePart, v: number | null | undefined) => {
    if (typeof v === 'number' && Number.isFinite(v)) out[phaseMeasure(phase, part)] = v
  }
  if (drain) {
    put('phoneMa', drain.phoneMa)
    put('appMah', drain.appMah)
    put('appCpu', drain.appCpu)
    put('levelPerHour', drain.levelPerHour)
  }
  if (speed.calls) put('callMs', percentile(speed.calls, 50))
  if (speed.rounds) put('roundMs', percentile(speed.rounds, 50))
  return out
}
