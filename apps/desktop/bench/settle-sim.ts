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

const CAP_TRACE = 3500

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
  {
    name: 'Two views of one kind tick at different beats (typing dots 60 ms, a timer 100 ms)',
    events: [{ t: 10, src: 'app', kind: 'content', node: 'msg' }],
    forever: [
      { every: 60, src: 'anim', node: 'text', kind: 'content' },
      { every: 100, src: 'anim', node: 'text', kind: 'content' },
    ],
  },
  {
    name: 'Typing dots and a 1 s clock, as Android sends them (one event per window per 100 ms; both at once: from their parent)',
    events: [{ t: 10, src: 'app', kind: 'content', node: 'msg' }, ...every(100, CAP_TRACE, 100, 'anim', 'content', 'text').map((e) => (e.t % 1000 ? e : { ...e, node: 'parent' }))],
  },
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
 * (the phone's rule until E).
 */
function ticking(e: Ev, seen: Ev[]): boolean {
  if (e.kind !== 'content') return false
  const recent = seen.filter((x) => x.node === e.node && e.t - x.t <= 600)
  if (recent.length < 4 || e.t - recent[0].t < 500) return false
  const gaps = recent.slice(1).map((x, k) => x.t - recent[k].t)
  return Math.max(...gaps) - Math.min(...gaps) <= Math.max(8, Math.min(...gaps) / 3)
}

/**
 * Rule E's ticking, as on the phone (AgentSettle.kt): the newest change belongs to a steady beat, and at most 3 interleaved
 * beats explain every change of that view in the last 800 ms. A beat: 4+ changes over 500+ ms whose gaps differ by at most
 * 16 ms or a fifth of the shortest, one missed step allowed. Changes no beat explains (a list loading) are real.
 */
const BEAT_WINDOW = 800
const BEATS = 3
const JITTER = 8

function beatTicking(e: Ev, seen: Ev[]): boolean {
  if (e.kind !== 'content') return false
  const times = seen.filter((x) => x.node === e.node && x.kind === 'content' && e.t - x.t <= BEAT_WINDOW).map((x) => x.t)
  const n = times.length
  if (n < 4) return false
  const used = new Array<boolean>(n).fill(false)
  const near = (from: number, want: number, tol: number) => {
    let found = -1
    for (let i = from; i >= 0 && times[i] >= want - tol; i--) {
      if (!used[i] && Math.abs(times[i] - want) <= tol && (found < 0 || Math.abs(times[i] - want) < Math.abs(times[found] - want))) found = i
    }
    return found
  }
  const beat = (top: number): boolean => {
    for (let j = top - 1; j >= 0; j--) {
      if (used[j]) continue
      const p = times[top] - times[j]
      if (p < 2 * JITTER) continue
      if (3 * p > BEAT_WINDOW) break
      const tol = Math.max(JITTER, Math.trunc(p / 4))
      const chain = [top]
      let missed = false
      let low = Infinity
      let high = -Infinity
      for (let at = top; ; ) {
        let next = near(at - 1, times[at] - p, tol)
        let steps = 1
        if (next < 0 && !missed) {
          next = near(at - 1, times[at] - 2 * p, tol)
          steps = 2
          missed = next >= 0
        }
        if (next < 0) break
        const gap = Math.trunc((times[at] - times[next]) / steps)
        low = Math.min(low, gap)
        high = Math.max(high, gap)
        chain.push(next)
        at = next
      }
      if (chain.length >= 4 && times[top] - times[chain[chain.length - 1]] >= 500 && high - low <= Math.max(2 * JITTER, Math.trunc(low / 5))) {
        for (const k of chain) used[k] = true
        return true
      }
    }
    return false
  }
  for (let b = 0; b < BEATS; b++) {
    let top = n - 1
    while (top >= 0 && used[top]) top--
    if (top < 0) return true
    if (!beat(top)) return false
  }
  return used.every(Boolean)
}

const RULES: Record<string, Rule> = {
  'Today: any event, 350 ms quiet, 3 s cap': today,
  'A: own windows only, 350 ms': (ev) => quietRule(ev, ownWindows, () => 350, 0),
  'B: A + ignore ticking views': (ev) => quietRule(ev, (e, s) => ownWindows(e) && !ticking(e, s), () => 350, 0),
  'C: B + quiet 150 ms (300 after a new window)': (ev) => quietRule(ev, (e, s) => ownWindows(e) && !ticking(e, s), (e) => (e?.kind === 'state' ? 300 : 150), 250),
  'D: C + wait while a spinner shows': (ev, tr) => quietRule(ev, (e, s) => ownWindows(e) && !ticking(e, s), (e) => (e?.kind === 'state' ? 300 : 150), 250, tr.loadingUntil ?? 0),
  'E: D + up to 3 beats per view': (ev, tr) => quietRule(ev, (e, s) => ownWindows(e) && !beatTicking(e, s), (e) => (e?.kind === 'state' ? 300 : 150), 250, tr.loadingUntil ?? 0),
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
