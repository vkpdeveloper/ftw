// How fast the bar is, as it measures itself on each use: shortcut to the
// bar on screen, keystroke to the rows painted, Enter to a row's action done
// (most go to the phone and back), and Enter to Ponshi's first words. Kept in
// memory only, and added to the phone screen's Copy stats as a "Bar" block,
// so the targets are checked on the person's own computer.
//
// Ponshi's answer comes from a cloud model through the phone, so it takes
// seconds where a row takes a round trip; it has its own line, and rows that
// wait on the person or a transfer (a photo to take, a file to fetch) are
// not timed at all, so "Enter to reply" stays the bar's own speed. The
// slowest of each is named, so a slow one can be told apart.

import { percentile } from './diagnostics'

export const BAR_TIMES = ['open', 'key', 'reply', 'ponshi'] as const
export type BarTimeKind = (typeof BAR_TIMES)[number]

export interface BarTime {
  kind: BarTimeKind
  ms: number
  /** What was timed, for the slowest: a row's action ("app", "ring"). */
  what?: string
}

/** Samples kept per kind, newest last. */
const KEEP = 200

const LABELS: Record<BarTimeKind, string> = {
  open: 'Shortcut to bar on screen',
  key: 'Keystroke to rows painted',
  reply: 'Enter to reply',
  ponshi: "Enter to Ponshi's first words",
}

/**
 * Row actions that wait on the person or on a transfer, not on the bar or
 * a round trip: a photo the person takes on the phone, a photo or file
 * fetched from it, files or the clipboard sent to it. Not timed.
 */
export const UNTIMED_ACTIONS: ReadonlySet<string> = new Set(['camera', 'lastPhoto', 'phoneFile', 'sendFinder', 'sendClipboard'])

/** Whether a row's action [what] counts toward Enter to reply. */
export const timedAction = (what: string): boolean => !UNTIMED_ACTIONS.has(what)

type Stat = { median: number | null; p95: number | null; count: number; slowest: { ms: number; what?: string } | null }

export class BarTimes {
  private readonly samples: Record<BarTimeKind, number[]> = { open: [], key: [], reply: [], ponshi: [] }
  private readonly slowest: Record<BarTimeKind, { ms: number; what?: string } | null> = { open: null, key: null, reply: null, ponshi: null }

  /** Adds samples from the bar; anything that isn't one is dropped. */
  add(list: unknown) {
    if (!Array.isArray(list)) return
    for (const item of list.slice(0, 500)) {
      const { kind, ms, what } = (item ?? {}) as Partial<BarTime>
      if (!kind || !(BAR_TIMES as readonly string[]).includes(kind) || typeof ms !== 'number' || !Number.isFinite(ms) || ms < 0 || ms > 600_000) continue
      const kept = this.samples[kind]
      kept.push(ms)
      if (kept.length > KEEP) kept.splice(0, kept.length - KEEP)
      const name = typeof what === 'string' && /^[A-Za-z]{1,30}$/.test(what) ? what : undefined
      if (!this.slowest[kind] || ms > this.slowest[kind]!.ms) this.slowest[kind] = { ms, ...(name ? { what: name } : {}) }
    }
  }

  stats(): Record<BarTimeKind, Stat> {
    const one = (kind: BarTimeKind): Stat => {
      const values = this.samples[kind]
      return { median: percentile(values, 50), p95: percentile(values, 95), count: values.length, slowest: this.slowest[kind] }
    }
    return { open: one('open'), key: one('key'), reply: one('reply'), ponshi: one('ponshi') }
  }

  /** The "Bar" block for Copy stats; empty while the bar has not been used this run. */
  text(): string {
    const stats = this.stats()
    if (BAR_TIMES.every((kind) => !stats[kind].count)) return ''
    const ms = (v: number | null) => (v === null ? '—' : `${v < 10 ? v.toFixed(1) : Math.round(v)} ms`)
    const lines = BAR_TIMES.map((kind) => {
      const s = stats[kind]
      if (!s.count) return `${LABELS[kind]}: —`
      const line = `${LABELS[kind]}: ${ms(s.median)} median, ${ms(s.p95)} p95 (${s.count})`
      // A slow one stands out from the median: say which it was.
      const slow = s.slowest
      return slow?.what && kind === 'reply' && s.count > 1 ? `${line}, slowest ${ms(slow.ms)} (${slow.what})` : line
    })
    return ['Bar', ...lines].join('\n')
  }
}
