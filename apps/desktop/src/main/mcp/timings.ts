// How long the agents' phone calls take, per tool: the round trip seen here, and the
// phone's own parts of it (action, settle, screen read) from the `ms` each agent.*
// answer carries. Kept in memory only and added to Copy stats as a "Phone agents"
// block; agents never see it. Pure.
import { percentile } from '../../shared/diagnostics'

/** The phone's parts of a call, as its `ms` object names them. */
export const PHONE_PARTS = ['act', 'settle', 'read'] as const
type Part = (typeof PHONE_PARTS)[number]

/** Samples kept per tool, newest last. */
const KEEP = 200

interface Samples {
  trip: number[]
  /** The round trip less the phone's parts: the link, and this computer. */
  link: number[]
  act: number[]
  settle: number[]
  read: number[]
  nodes: number[]
  steps: number[]
}

const keep = (list: number[], value: number) => {
  list.push(value)
  if (list.length > KEEP) list.splice(0, list.length - KEEP)
}

const fine = (value: unknown, max = 600_000): value is number => typeof value === 'number' && Number.isFinite(value) && value >= 0 && value <= max

export class AgentTimes {
  private readonly byTool = new Map<string, Samples>()

  /** One phone answer to [tool]: [tripMs] measured here, [ms] the phone's own timing object, if it sent one. */
  add(tool: string, tripMs: number, ms: unknown) {
    if (!/^[a-z_.]{1,40}$/.test(tool) || !fine(tripMs)) return
    let s = this.byTool.get(tool)
    if (!s) {
      s = { trip: [], link: [], act: [], settle: [], read: [], nodes: [], steps: [] }
      this.byTool.set(tool, s)
    }
    keep(s.trip, tripMs)
    if (typeof ms !== 'object' || ms === null) return
    const phone = ms as Record<string, unknown>
    let spent = 0
    let any = false
    for (const part of PHONE_PARTS) {
      const value = phone[part]
      if (!fine(value)) continue
      keep(s[part], value)
      spent += value
      any = true
    }
    if (any) keep(s.link, Math.max(0, tripMs - spent))
    if (fine(phone.nodes, 100_000)) keep(s.nodes, phone.nodes)
    if (fine(phone.steps, 100)) keep(s.steps, phone.steps)
  }

  /** The "Phone agents" block for Copy stats; empty before any agent used the phone this run. */
  text(): string {
    if (!this.byTool.size) return ''
    const ms = (v: number | null) => (v === null ? '—' : v < 10 ? v.toFixed(1) : String(Math.round(v)))
    const pair = (values: number[]) => `${ms(percentile(values, 50))}/${ms(percentile(values, 95))}`
    const rows = [...this.byTool.entries()].sort((a, b) => b[1].trip.length - a[1].trip.length)
    const lines = rows.map(([tool, s]) => {
      const parts = [`round trip ${pair(s.trip)}`]
      for (const part of PHONE_PARTS) if (s[part].length) parts.push(`${part} ${pair(s[part])}`)
      if (s.link.length) parts.push(`link ${pair(s.link)}`)
      const extra: string[] = []
      if (s.nodes.length) extra.push(`${Math.round(percentile(s.nodes, 50) ?? 0)} elements`)
      if (s.steps.length) extra.push(`${Math.round(percentile(s.steps, 50) ?? 0)} steps`)
      return `${tool} (${s.trip.length}): ${parts.join(', ')}${extra.length ? `; ${extra.join(', ')}` : ''}`
    })
    return ['Phone agents, median/p95 ms', ...lines].join('\n')
  }
}
