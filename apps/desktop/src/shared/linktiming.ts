// How long the link to the phone takes to come up, as this computer sees it:
// a dial (every route raced at once) to a secure session, the time the phone
// was gone before a dial brought it back, and the route moves and failovers
// that dial beside a running session. Kept in memory only and added to the
// phone screen's Copy stats as a "Link" block, so bench/phone-bench.ts can
// read connect times on the person's own computer and phone. Pure.

import type { PathKind } from './bridge'
import { percentile } from './diagnostics'

/** A dial after none ran, a move to a nearer route, or a failover from a quiet session. */
export type ConnectKind = 'dial' | 'move' | 'failover'

export interface ConnectSample {
  kind: ConnectKind
  path: PathKind
  /** Dial start to a secure session, ms. */
  ms: number
  /** For a dial after a drop: how long the phone was gone, ms. */
  awayMs?: number
}

/** Samples kept per kind, newest last. */
const KEEP = 100

const PATH_NAMES: Record<PathKind, string> = { lan: 'same Wi-Fi', tailscale: 'Tailscale', usb: 'USB', relay: 'relay' }

const fine = (value: unknown): value is number => typeof value === 'number' && Number.isFinite(value) && value >= 0 && value <= 3_600_000

const ms = (v: number | null) => (v === null ? '—' : `${Math.round(v)} ms`)

export class ConnectTimes {
  private readonly samples: Record<ConnectKind, ConnectSample[]> = { dial: [], move: [], failover: [] }
  private readonly away: number[] = []

  add(sample: ConnectSample) {
    if (!fine(sample.ms) || !(sample.kind in this.samples)) return
    const kept = this.samples[sample.kind]
    kept.push(sample)
    if (kept.length > KEEP) kept.splice(0, kept.length - KEEP)
    if (sample.kind === 'dial' && fine(sample.awayMs)) {
      this.away.push(sample.awayMs)
      if (this.away.length > KEEP) this.away.splice(0, this.away.length - KEEP)
    }
  }

  get count(): number {
    return this.samples.dial.length + this.samples.move.length + this.samples.failover.length
  }

  /** The "Link" lines for Copy stats; empty before the link came up this run. [name]: the phone's, when there are several. */
  text(name?: string): string {
    if (!this.count) return ''
    const line = (label: string, list: ConnectSample[]) => {
      if (!list.length) return `${label}: —`
      const values = list.map((s) => s.ms)
      const last = list[list.length - 1]
      return `${label}: ${ms(percentile(values, 50))} median, ${ms(percentile(values, 95))} p95 (${list.length}); last ${ms(last.ms)} over ${PATH_NAMES[last.path]}`
    }
    const lines = [name ? `Link, ${name}` : 'Link', line('Connect (dial to secure session)', this.samples.dial)]
    if (this.away.length) lines.push(`Back after a drop: ${ms(percentile(this.away, 50))} median, last ${ms(this.away[this.away.length - 1])} (${this.away.length})`)
    if (this.samples.move.length) lines.push(line('Move to a nearer route', this.samples.move))
    if (this.samples.failover.length) lines.push(line('Failover from a quiet session', this.samples.failover))
    return lines.join('\n')
  }
}
