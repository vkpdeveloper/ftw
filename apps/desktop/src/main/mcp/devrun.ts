// Dev Mode's test runs: every tool call an agent makes between dev_start and dev_finish, with its screenshots,
// the crashes the phone saw and the logs, written as report.json and report.md in a folder per run.

import { mkdirSync, writeFileSync } from 'node:fs'
import { homedir } from 'node:os'
import { join } from 'node:path'
import { type FilmMaker, type FilmResult, type RecordMode, writeFilm } from './devfilm'
import type { ToolResult } from './tools'

/** Where runs go: ~/CalmOS/Dev runs/<package>/<when>/. */
export const defaultRunsDir = () => join(homedir(), 'CalmOS', 'Dev runs')

/** Most steps kept in one run; past this the run notes how many were left out. */
export const MAX_STEPS_KEPT = 2_000
/** A run with no call for this long was dropped: it no longer holds its app or the phone's screen (the phone closes its test display then too). */
export const RUN_IDLE_MS = 15 * 60_000
/** How much of a tool's answer each step keeps. */
const ANSWER_CHARS = 1_500

export interface DevStep {
  at: number
  tool: string
  args: Record<string, unknown>
  ok: boolean
  /** The start of the tool's answer. */
  text: string
  /** Screenshot files the answer carried, relative to the run folder. */
  shots: string[]
}

/** phone: a screen the app under test opened on the phone's own display instead of its test display. */
export type DevEventKind = 'crash' | 'anr' | 'left' | 'phone' | 'install' | 'check' | 'note' | 'switch'

/** How a phone event reads in a report. */
export const PHONE_EVENT = "On the phone's own screen"

export interface DevEvent {
  at: number
  kind: DevEventKind
  pkg?: string
  text: string
  /** For a check: whether it held. */
  passed?: boolean
}

export type Verdict = 'pass' | 'fail' | 'blocked'
export const VERDICTS: Verdict[] = ['pass', 'fail', 'blocked']
/** The phone feature for Dev Mode (Settings > Labs > Dev Mode, full build). */
export const DEV = 'dev'
/** The phone's feature for test switches (dev.switch). */
export const DEV_SWITCHES = 'devSwitches'
/** The phone's feature for the accessibility check (dev.inspect, check_accessibility). */
export const DEV_INSPECT = 'devInspect'
/** The phone's feature for hand recording: the person records a test app from its sheet (Record while testing). */
export const DEV_RECORD = 'devRecord'
/** Test switches dev_switch can set; each changes the whole phone until put back. */
export const SWITCH_SETTINGS = ['dark', 'font_scale', 'density', 'app_locale', 'animations', 'show_taps', 'pointer_location', 'dont_keep_activities', 'layout_bounds'] as const

/** One problem the phone's accessibility check found: the element's read_screen number (when it has one), its rule and what is wrong. */
export interface A11yIssue {
  i?: number
  rule: string
  text: string
}

/** One check_accessibility call in a run: the screen it looked at and what it found there. */
export interface A11yCheck {
  at: number
  /** The app and its screen, such as "Todo (com.example.todo), MainActivity". */
  screen: string
  issues: A11yIssue[]
}

/** The rules' names as a person reads them. */
export const A11Y_RULES: Record<string, string> = {
  no_label: 'No label',
  small_target: 'Small tap target',
  image_no_description: 'Image without description',
  field_no_label: 'Field without label',
  duplicate_label: 'Duplicate labels',
  offscreen_focus: 'Off-screen focus',
}

export const ruleTitle = (rule: string) => A11Y_RULES[rule] ?? rule

export interface DevReport {
  run: string
  package: string
  goal: string
  agent: string
  phone: string
  route: string
  startedAt: string
  endedAt: string
  seconds: number
  verdict: Verdict
  summary: string
  checks: { passed: number; failed: number }
  crashes: DevEvent[]
  events: DevEvent[]
  steps: DevStep[]
  stepsLeftOut: number
  logs: { crash?: string; app?: string; note?: string }
  /** What check_accessibility found, when it was called in the run: each screen's unique issues. */
  accessibility?: { checks: number; screens: { screen: string; issues: { rule: string; text: string }[] }[] }
  /** What dev_start's record asked for; left out when it was off. */
  record?: RecordMode
  /** The step film, relative to the run folder (film.mov, or film.html where a movie couldn't be made), when there is one. */
  film?: string
}

/** Each screen's issues, without repeats: the same problem on the same screen, checked again, counts once. */
export function uniqueA11y(checks: A11yCheck[]): NonNullable<DevReport['accessibility']> {
  const screens = new Map<string, Map<string, { rule: string; text: string }>>()
  for (const check of checks) {
    const seen = screens.get(check.screen) ?? new Map<string, { rule: string; text: string }>()
    screens.set(check.screen, seen)
    for (const issue of check.issues) seen.set(`${issue.rule}\u0000${issue.text}`, { rule: issue.rule, text: issue.text })
  }
  return { checks: checks.length, screens: [...screens].map(([screen, issues]) => ({ screen, issues: [...issues.values()] })) }
}

/** A file name for [ms] in local time: 2026-12-16_21-29-05. */
export function stamp(ms: number): string {
  const d = new Date(ms)
  const p = (v: number) => String(v).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}_${p(d.getHours())}-${p(d.getMinutes())}-${p(d.getSeconds())}`
}

/** Arguments as kept in the report: long text cut, so a typed essay doesn't fill it. */
function keepArgs(args: Record<string, unknown>): Record<string, unknown> {
  const out: Record<string, unknown> = {}
  for (const [key, value] of Object.entries(args)) out[key] = typeof value === 'string' && value.length > 300 ? `${value.slice(0, 300)}…` : value
  return out
}

export class DevRun {
  readonly steps: DevStep[] = []
  readonly events: DevEvent[] = []
  private left = 0
  private shots = 0
  ended = false
  /** What the phone's crash watch sent back when it was turned off, kept so a finish that failed can be tried again. */
  watched?: { events: DevEvent[]; note: string }
  /** The phone's test display this run opened, closed at dev_finish. */
  display?: number
  /** The logs read for the report, kept with the events for the same reason. */
  logs?: DevReport['logs']
  /** When the run's agent last made a call in it; a run quiet for [RUN_IDLE_MS] no longer holds its app or screen. */
  lastAt: number
  /** The phone the run is on, by its id, so runs on two phones never hold each other up. */
  phoneId?: string
  /** The test switches this run set on the phone (dev_switch), by the phone's key, put back at dev_finish. */
  readonly switches = new Set<string>()
  /** Each check_accessibility call in the run, for the report's Accessibility section. */
  readonly a11y: A11yCheck[] = []
  /** What dev_start's record asked for: the step film at dev_finish, or nothing. */
  record: RecordMode = 'off'

  constructor(
    readonly id: string,
    readonly pkg: string,
    readonly goal: string,
    readonly agent: string,
    readonly phone: string,
    readonly route: string,
    readonly startedAt: number,
    readonly dir: string,
    private readonly write: (path: string, data: string | Buffer) => void,
  ) {
    this.lastAt = startedAt
  }

  /** One tool call, with the screenshots its answer carried saved beside the report. */
  step(tool: string, args: Record<string, unknown>, result: ToolResult, at: number) {
    if (this.ended) return
    this.lastAt = Math.max(this.lastAt, at)
    if (this.steps.length >= MAX_STEPS_KEPT) {
      this.left++
      return
    }
    const shots: string[] = []
    for (const part of result.content) {
      if (part.type !== 'image') continue
      const ext = part.mimeType.includes('png') ? 'png' : 'jpg'
      const name = `shots/${String(++this.shots).padStart(4, '0')}-${tool}.${ext}`
      try {
        this.write(join(this.dir, name), Buffer.from(part.data, 'base64'))
        shots.push(name)
      } catch {}
    }
    const text = result.content.flatMap((p) => (p.type === 'text' ? [p.text] : [])).join('\n')
    this.steps.push({ at, tool, args: keepArgs(args), ok: !result.isError, text: text.length > ANSWER_CHARS ? `${text.slice(0, ANSWER_CHARS)}…` : text, shots })
  }

  /** One check_accessibility call's findings. */
  accessibility(check: A11yCheck) {
    if (this.ended) return
    this.lastAt = Math.max(this.lastAt, check.at)
    this.a11y.push(check)
  }

  event(event: DevEvent) {
    if (this.ended) return
    this.lastAt = Math.max(this.lastAt, event.at)
    this.events.push(event)
  }

  report(verdict: Verdict, summary: string, endedAt: number, phoneEvents: DevEvent[], logs: DevReport['logs']): DevReport {
    const events = [...this.events, ...phoneEvents].sort((a, b) => a.at - b.at)
    const checks = events.filter((e) => e.kind === 'check')
    return {
      run: this.id,
      package: this.pkg,
      goal: this.goal,
      agent: this.agent,
      phone: this.phone,
      route: this.route,
      startedAt: new Date(this.startedAt).toISOString(),
      endedAt: new Date(endedAt).toISOString(),
      seconds: Math.round((endedAt - this.startedAt) / 1000),
      verdict,
      summary,
      checks: { passed: checks.filter((c) => c.passed).length, failed: checks.filter((c) => c.passed === false).length },
      crashes: events.filter((e) => e.kind === 'crash' || e.kind === 'anr'),
      events,
      steps: this.steps,
      stepsLeftOut: this.left,
      logs,
      ...(this.a11y.length ? { accessibility: uniqueA11y(this.a11y) } : {}),
      ...(this.record !== 'off' ? { record: this.record } : {}),
    }
  }

  /** The step film, when the run gets one (record, or a failed run with screenshots); the report then names it. */
  async film(report: DevReport, maker?: FilmMaker): Promise<FilmResult> {
    const film = await writeFilm(report, this.dir, this.record, this.write, maker)
    if (film.file) report.film = film.file
    return film
  }

  /** Writes report.json and report.md; their paths. */
  save(report: DevReport): { json: string; md: string } {
    const json = join(this.dir, 'report.json')
    const md = join(this.dir, 'report.md')
    this.write(json, JSON.stringify(report, null, 2))
    this.write(md, renderReport(report))
    if (report.logs.crash) this.write(join(this.dir, 'crash.log'), report.logs.crash)
    if (report.logs.app) this.write(join(this.dir, 'app.log'), report.logs.app)
    return { json, md }
  }
}

const time = (iso: string, at: number) => {
  const s = Math.max(0, Math.floor((at - Date.parse(iso)) / 1000))
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`
}

/** report.md: what a person reads first. */
export function renderReport(r: DevReport): string {
  const lines = [
    `# ${r.package}: ${r.verdict.toUpperCase()}`,
    '',
    r.summary,
    '',
    `- Goal: ${r.goal || '(none given)'}`,
    `- Agent: ${r.agent}, on ${r.phone} over ${r.route}`,
    `- When: ${r.startedAt} for ${r.seconds} s`,
    `- Checks: ${r.checks.passed} passed, ${r.checks.failed} failed`,
    `- Crashes and freezes: ${r.crashes.length}`,
    ...(r.film ? [`- Film: [${r.film}](${r.film}), one picture per step screenshot`] : []),
  ]
  if (r.crashes.length) {
    lines.push('', '## Crashes and freezes', '')
    for (const c of r.crashes) lines.push(`- ${time(r.startedAt, c.at)} ${c.kind === 'anr' ? 'Not responding' : 'Crash'}: ${c.text}`)
  }
  const other = r.events.filter((e) => e.kind !== 'crash' && e.kind !== 'anr')
  if (other.length) {
    lines.push('', '## Events', '')
    for (const e of other) lines.push(`- ${time(r.startedAt, e.at)} ${e.kind === 'check' ? (e.passed ? 'PASS' : 'FAIL') : e.kind === 'phone' ? PHONE_EVENT : e.kind}: ${e.text}`)
  }
  if (r.accessibility) {
    const { checks, screens } = r.accessibility
    const count = screens.reduce((sum, sc) => sum + sc.issues.length, 0)
    lines.push('', '## Accessibility', '', `check_accessibility looked ${checks === 1 ? 'once' : `${checks} times`} at ${screens.length === 1 ? '1 screen' : `${screens.length} screens`}: ${count === 0 ? 'no issues found.' : count === 1 ? '1 issue.' : `${count} issues.`}`)
    for (const sc of screens) {
      lines.push('', `### ${sc.screen}`, '')
      if (!sc.issues.length) lines.push('No issues found on this screen.')
      for (const issue of sc.issues) lines.push(`- ${ruleTitle(issue.rule)}: ${issue.text}`)
    }
  }
  lines.push('', '## Steps', '')
  r.steps.forEach((s, i) => {
    const args = Object.keys(s.args).length ? ` ${JSON.stringify(s.args)}` : ''
    const first = s.text.split('\n')[0]?.slice(0, 160) ?? ''
    lines.push(`${i + 1}. ${time(r.startedAt, s.at)} ${s.tool}${args}${s.ok ? '' : ' (failed)'}: ${first}${s.shots.map((p) => ` ![](${p})`).join('')}`)
  })
  if (r.stepsLeftOut) lines.push('', `${r.stepsLeftOut} more steps were left out.`)
  if (r.logs.crash) lines.push('', '## Crash log', '', '```', r.logs.crash.trim().slice(0, 20_000), '```')
  if (r.logs.note) lines.push('', `Logs: ${r.logs.note}`)
  return `${lines.join('\n')}\n`
}

/** Each agent's run under way, and the folder runs go in. */
export class DevRuns {
  private readonly runs = new Map<string, DevRun>()
  private readonly queues = new Map<string, Promise<unknown>>()
  /** Why an agent's run was ended by another's start, told on that agent's next call. */
  private readonly dropped = new Map<string, string>()
  private count = 0

  constructor(
    readonly root: () => string = defaultRunsDir,
    private readonly write: (path: string, data: string | Buffer) => void = writeFile,
    /** Draws the step film as a movie; without it (tests) the film is film.html. */
    readonly film?: FilmMaker,
  ) {}

  /** A run for the agent [key] (its id), named [agent] in the report. */
  start(key: string, pkg: string, goal: string, phone: string, route: string, at: number, agent = key): DevRun {
    const id = `${stamp(at)}-${++this.count}`
    const dir = join(this.root(), pkg, id)
    const run = new DevRun(id, pkg, goal, agent, phone, route, at, dir, this.write)
    this.runs.set(key, run)
    this.dropped.delete(key)
    return run
  }

  current(agent: string): DevRun | undefined {
    return this.runs.get(agent)
  }

  /** Every agent's run under way at [now], by its agent's key, leaving out runs quiet for [RUN_IDLE_MS]. */
  active(now: number): { key: string; run: DevRun }[] {
    return [...this.runs].filter(([, run]) => now - run.lastAt < RUN_IDLE_MS).map(([key, run]) => ({ key, run }))
  }

  /** Every agent's run quiet for [RUN_IDLE_MS] at [now], by its agent's key. */
  idle(now: number): { key: string; run: DevRun }[] {
    return [...this.runs].filter(([, run]) => now - run.lastAt >= RUN_IDLE_MS).map(([key, run]) => ({ key, run }))
  }

  /** Ends the agent [key]'s quiet run because another run took what it held; its next call is told [why]. */
  drop(key: string, run: DevRun, why: string): boolean {
    if (!this.end(key, run)) return false
    this.dropped.set(key, why)
    return true
  }

  /** Why the agent [key]'s run was dropped, once; later calls go on as calls outside a run. */
  takeDropped(key: string): string | undefined {
    const why = this.dropped.get(key)
    this.dropped.delete(key)
    return why
  }

  /** Ends the agent's run; with [only], only while that run is still the agent's. */
  end(agent: string, only?: DevRun): DevRun | undefined {
    const run = this.runs.get(agent)
    if (!run || (only && run !== only)) return undefined
    this.runs.delete(agent)
    run.ended = true
    return run
  }

  /** Runs [work] after the agent [key]'s earlier starts and finishes, so two never overlap. */
  serial<T>(key: string, work: () => Promise<T>): Promise<T> {
    const before = this.queues.get(key) ?? Promise.resolve()
    const next = before.then(work, work)
    const tail = next.catch(() => {})
    this.queues.set(key, tail)
    tail.then(() => {
      if (this.queues.get(key) === tail) this.queues.delete(key)
    })
    return next
  }
}

function writeFile(path: string, data: string | Buffer) {
  mkdirSync(join(path, '..'), { recursive: true })
  writeFileSync(path, data)
}
