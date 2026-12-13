// How fast the bar is, as it measures itself on each use: shortcut to the
// bar on screen, keystroke to the rows painted, Enter to the phone's reply.
// Kept in memory only, and added to the phone screen's Copy stats as a "Bar"
// block, so the targets are checked on the person's own computer.

import { percentile } from './diagnostics'

export const BAR_TIMES = ['open', 'key', 'reply'] as const
export type BarTimeKind = (typeof BAR_TIMES)[number]

export interface BarTime {
  kind: BarTimeKind
  ms: number
}

/** Samples kept per kind, newest last. */
const KEEP = 200

const LABELS: Record<BarTimeKind, string> = {
  open: 'Shortcut to bar on screen',
  key: 'Keystroke to rows painted',
  reply: 'Enter to reply',
}

export class BarTimes {
  private readonly samples: Record<BarTimeKind, number[]> = { open: [], key: [], reply: [] }

  /** Adds samples from the bar; anything that isn't one is dropped. */
  add(list: unknown) {
    if (!Array.isArray(list)) return
    for (const item of list.slice(0, 500)) {
      const { kind, ms } = (item ?? {}) as Partial<BarTime>
      if (!kind || !(BAR_TIMES as readonly string[]).includes(kind) || typeof ms !== 'number' || !Number.isFinite(ms) || ms < 0 || ms > 600_000) continue
      const kept = this.samples[kind]
      kept.push(ms)
      if (kept.length > KEEP) kept.splice(0, kept.length - KEEP)
    }
  }

  stats(): Record<BarTimeKind, { median: number | null; p95: number | null; count: number }> {
    const one = (values: number[]) => ({ median: percentile(values, 50), p95: percentile(values, 95), count: values.length })
    return { open: one(this.samples.open), key: one(this.samples.key), reply: one(this.samples.reply) }
  }

  /** The "Bar" block for Copy stats; empty while the bar has not been used this run. */
  text(): string {
    const stats = this.stats()
    if (BAR_TIMES.every((kind) => !stats[kind].count)) return ''
    const ms = (v: number | null) => (v === null ? '—' : `${v < 10 ? v.toFixed(1) : Math.round(v)} ms`)
    const lines = BAR_TIMES.map((kind) => {
      const s = stats[kind]
      return `${LABELS[kind]}: ${s.count ? `${ms(s.median)} median, ${ms(s.p95)} p95 (${s.count})` : '—'}`
    })
    return ['Bar', ...lines].join('\n')
  }
}
