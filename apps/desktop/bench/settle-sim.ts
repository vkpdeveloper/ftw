// How long the phone waits for the screen to settle after an action, today and
// with candidate rules, over event traces shaped like real screens. No phone
// here, so the traces are a model; the rules are what would run on the phone.
//
//   bun bench/settle-sim.ts
//
// An event: ms after the action finished, who sent it, and whether it is a
// meaningful change (one the agent needs to see) or noise.
type Src = 'app' | 'anim' | 'systemui' | 'ime'
interface Ev {
  t: number
  src: Src
  kind: 'state' | 'content' | 'scroll'
  /** The view that changed, so a view that keeps ticking can be told apart. */
  node: string
}
interface Trace {
  name: string
  events: Ev[]
  /** Not in the events: the cap stops it anyway. */
  forever?: { every: number; src: Src; node: string; kind: Ev['kind'] }[]
  /** A progress spinner or "Loading" placeholder is on screen until then (ms). */
  loadingUntil?: number
}

const every = (from: number, to: number, step: number, src: Src, kind: Ev['kind'], node: string): Ev[] => {
  const out: Ev[] = []
  for (let t = from; t <= to; t += step) out.push({ t, src, kind, node })
  return out
}

const TRACES: Trace[] = [
  { name: 'Toggle a switch', events: [{ t: 5, src: 'app', kind: 'content', node: 'switch' }] },
  {
    name: 'Tap opens a new screen, data loads',
    events: [{ t: 15, src: 'app', kind: 'state', node: 'window' }, ...every(31, 330, 16, 'app', 'content', 'transition'), { t: 480, src: 'app', kind: 'content', node: 'list' }, { t: 520, src: 'app', kind: 'content', node: 'list' }, { t: 560, src: 'app', kind: 'content', node: 'row' }],
    loadingUntil: 480,
  },
  { name: 'Type into a field (keyboard suggestions update)', events: [{ t: 3, src: 'app', kind: 'content', node: 'field' }, { t: 25, src: 'app', kind: 'content', node: 'send' }, ...every(40, 160, 40, 'ime', 'content', 'suggest')] },
  { name: 'Scroll a list (smooth scroll)', events: [...every(0, 280, 16, 'app', 'scroll', 'list'), { t: 290, src: 'app', kind: 'content', node: 'list' }] },
  { name: 'Send in a chat with a live "typing…" dot', events: [{ t: 10, src: 'app', kind: 'content', node: 'msg' }, { t: 300, src: 'app', kind: 'content', node: 'tick' }], forever: [{ every: 60, src: 'anim', node: 'typing', kind: 'content' }] },
  { name: 'Tap that changes nothing (status bar ticks)', events: [{ t: 120, src: 'systemui', kind: 'content', node: 'clock' }, { t: 700, src: 'systemui', kind: 'content', node: 'notif' }] },
  { name: 'Pause a playing video (seek bar ticks)', events: [{ t: 10, src: 'app', kind: 'content', node: 'playpause' }], forever: [{ every: 33, src: 'anim', node: 'seekbar', kind: 'content' }] },
  { name: 'Tap, server answers late (spinner shows)', events: [{ t: 20, src: 'app', kind: 'content', node: 'spinner' }, ...every(650, 720, 16, 'app', 'content', 'list')], loadingUntil: 650 },
  { name: 'Tap, server answers late (no sign on screen)', events: [...every(650, 720, 16, 'app', 'content', 'list')] },
  { name: 'Shimmer placeholders, then content', events: [{ t: 10, src: 'app', kind: 'state', node: 'window' }, ...every(20, 900, 50, 'anim', 'content', 'shimmer'), { t: 900, src: 'app', kind: 'content', node: 'list' }, { t: 940, src: 'app', kind: 'content', node: 'row' }], loadingUntil: 900 },
]

const CAP = 3000

function eventsOf(trace: Trace): Ev[] {
  const out = [...trace.events]
  for (const f of trace.forever ?? []) out.push(...every(f.every, CAP + 500, f.every, f.src, f.kind, f.node))
  return out.sort((a, b) => a.t - b.t)
}

/** When the last meaningful change landed: returning before this hands the agent a stale screen. */
const finalChange = (trace: Trace) => Math.max(0, ...trace.events.filter((e) => e.src === 'app').map((e) => e.t))

type Rule = (events: Ev[], trace: Trace) => number

/** Today (AgentScreen.settle): every event counts; quiet 350 ms since the last one, at most 3 s. */
const today: Rule = (events) => quietRule(events, () => true, () => 350, 0)

/**
 * A rule: [counts] says which events count; [quietFor] how long to stay quiet
 * after one; with nothing counted at all, [nothingAfter] ms of nothing ends it
 * (0: the quiet time from the action itself).
 */
function quietRule(events: Ev[], counts: (e: Ev, seen: Ev[]) => boolean, quietFor: (e: Ev | null) => number, nothingAfter: number, loadingUntil = 0): number {
  let last: Ev | null = null
  const seen: Ev[] = []
  for (let now = 0; now <= CAP; now += 1) {
    for (const e of events) {
      if (e.t !== now) continue
      seen.push(e)
      if (counts(e, seen)) last = e
    }
    const since = last ? now - last.t : now
    const need = last ? quietFor(last) : nothingAfter || quietFor(null)
    // At a would-be settle, a look at the tree: a spinner or Loading placeholder keeps it waiting.
    if (since >= need && now >= loadingUntil) return now
  }
  return CAP
}

/** Events from the app's own windows only: the status bar, the keyboard and other apps don't count. */
const ownWindows = (e: Ev) => e.src === 'app' || e.src === 'anim'

/**
 * A view that has changed at a steady beat for over 500 ms is an animation (a transition or a scroll ends sooner): it stops counting.
 * Steady: the gaps differ by at most 8 ms, or a third of the shortest gap, since Android sends content changes on frame boundaries
 * (as on the phone, AgentSettle.kt).
 */
function ticking(e: Ev, seen: Ev[]): boolean {
  if (e.kind !== 'content') return false
  const recent = seen.filter((x) => x.node === e.node && e.t - x.t <= 600)
  if (recent.length < 4 || e.t - recent[0].t < 500) return false
  const gaps = recent.slice(1).map((x, k) => x.t - recent[k].t)
  return Math.max(...gaps) - Math.min(...gaps) <= Math.max(8, Math.min(...gaps) / 3)
}

const RULES: Record<string, Rule> = {
  'Today: any event, 350 ms quiet, 3 s cap': today,
  'A: own windows only, 350 ms': (ev) => quietRule(ev, ownWindows, () => 350, 0),
  'B: A + ignore ticking views': (ev) => quietRule(ev, (e, s) => ownWindows(e) && !ticking(e, s), () => 350, 0),
  'C: B + quiet 150 ms (300 after a new window)': (ev) => quietRule(ev, (e, s) => ownWindows(e) && !ticking(e, s), (e) => (e?.kind === 'state' ? 300 : 150), 250),
  'D: C + wait while a spinner shows': (ev, tr) => quietRule(ev, (e, s) => ownWindows(e) && !ticking(e, s), (e) => (e?.kind === 'state' ? 300 : 150), 250, tr.loadingUntil ?? 0),
}

const rows: string[][] = []
const totals: Record<string, { ms: number; stale: number }> = {}
for (const trace of TRACES) {
  const events = eventsOf(trace)
  const final = finalChange(trace)
  const cells = [trace.name, String(final)]
  for (const [name, rule] of Object.entries(RULES)) {
    const at = rule(events, trace)
    const stale = at < final
    totals[name] ??= { ms: 0, stale: 0 }
    totals[name].ms += at
    if (stale) totals[name].stale++
    cells.push(`${at}${stale ? ' (early)' : ''}`)
  }
  rows.push(cells)
}
console.log(`| Trace | Last real change ms | ${Object.keys(RULES).join(' | ')} |`)
console.log(`|---|---|${Object.keys(RULES).map(() => '---').join('|')}|`)
for (const r of rows) console.log(`| ${r.join(' | ')} |`)
console.log(`| Mean | | ${Object.values(totals).map((t) => `${Math.round(t.ms / TRACES.length)} ms, ${t.stale} early`).join(' | ')} |`)
