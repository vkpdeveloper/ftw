// Dev Mode's tools (Settings > Labs > Dev Mode on the phone): install an app an agent builds without asking the person,
// test it with the usual tools while a run records each step, and read its crashes and logs. Three ways to reach the
// phone's shell, best first: the USB cable (this computer's adb), the phone's own debugging lane (the phone's adb
// client, over Wi-Fi), or none, where installs and crash watching still work over any route the link uses.

import { existsSync, statSync } from 'node:fs'
import { homedir } from 'node:os'
import { basename, isAbsolute, join } from 'node:path'
import { type CableRun, INSTALL_MS, installOn, lastLine, RESULT_WAIT_MS, runAdb } from './devinstall'
import { checkCommand, isPackage } from './devpolicy'
import type { RecordMode } from './devfilm'
import { DEV_INSPECT, DEV_RECORD, DEV_SWITCHES, PHONE_EVENT, RUN_IDLE_MS, ruleTitle, SWITCH_SETTINGS, type A11yIssue, type DevEvent, type DevEventKind, type DevRun, type DevRuns, type Verdict } from './devrun'
import { phoneId, type PhonePort } from './phone'
import { DRAW2, MAX_APK, ToolFail, type ToolDeps, type Turn } from './tools'

export { CALMOS, type CableRun, INSTALL_MS, RESULT_WAIT_MS, runAdb } from './devinstall'
const SHELL_MS = 60_000
/** How much of a command's output dev_shell shows. */
const SHOWN_CHARS = 60_000
const LOG_LINES = 400
/** How many crash-buffer lines are looked through for one app's crashes. */
const CRASH_SCAN = 2_000

export interface DevDeps {
  runs?: DevRuns
  adb?: CableRun
}

const s = (v: unknown) => (typeof v === 'string' ? v : typeof v === 'number' ? String(v) : '')
const n = (v: unknown) => (typeof v === 'number' && Number.isFinite(v) ? v : 0)

/** A test switch the phone changed: what it was, and what it is now. */
export interface SwitchChange {
  before: string
  now: string
}

/** The phone's {key: {before, now}} map, as dev.switch and dev.status send it. */
export function parseChanged(raw: unknown): Record<string, SwitchChange> {
  const out: Record<string, SwitchChange> = {}
  if (!raw || typeof raw !== 'object') return out
  for (const [key, v] of Object.entries(raw as Record<string, unknown>)) {
    if (!v || typeof v !== 'object') continue
    const o = v as Record<string, unknown>
    out[key] = { before: s(o.before), now: s(o.now) }
  }
  return out
}

/** One switch as an agent reads it: "dark yes (was no)"; an app's language names its app, and "" is the phone's own. */
export function switchText(key: string, change: SwitchChange): string {
  const word = (v: string) => (v === '' ? 'system' : v)
  const [setting, pkg] = key.split(':')
  return `${setting}${pkg ? ` for ${pkg}` : ''} ${word(change.now)} (was ${word(change.before)})`
}

/** dev_status's line when the phone has hand recording. */
export const HAND_RECORDING =
  "Screen recording: the person can record a test app's screen on the phone (Record while testing, on its sheet). Those videos stay on the phone; dev_start's record makes a step film of a run here."

/** What dev_start says about [record], if anything. */
export function recordLine(record: RecordMode): string | undefined {
  if (record === 'steps') return 'dev_finish makes a step film of this run (film.mov in the run folder): one picture per step screenshot, captioned with its step. Take screenshots where the film should show something.'
  if (record === 'video')
    return "A video of the phone's screen during a run isn't available yet, so dev_finish makes the step film instead (film.mov in the run folder): one picture per step screenshot, captioned with its step. Take screenshots where the film should show something."
  return undefined
}

/** dev_finish's lines on the run's film. */
export function filmLines(film: { path?: string; frames: number; note?: string }, record: RecordMode): string[] {
  const lines: string[] = []
  if (film.path) lines.push(`Film: ${film.path} (${film.frames === 1 ? '1 picture' : `${film.frames} pictures`}, one per step screenshot).`)
  if (record === 'video' && film.path) lines.push("record \"video\" isn't available yet, so this is the step film.")
  if (film.note) lines.push(film.note)
  return lines
}

/** dev_status's line on test switches. */
export function switchesLine(changed: Record<string, SwitchChange>): string {
  const keys = Object.keys(changed)
  if (!keys.length) return `Test switches: none changed. dev_switch sets ${SWITCH_SETTINGS.join(', ')} through the phone's debugging lane.`
  return `Test switches changed on the phone (the whole phone, until put back): ${keys.map((k) => switchText(k, changed[k] as SwitchChange)).join('; ')}. dev_switch with restore true puts them back.`
}

/** The phone's own word for how its shell is reached. */
export interface DevStatus {
  on: boolean
  apps: string[]
  shell: string
  shellWhy: string
  silent: boolean
  sdk: number
  /** Dev Mode's test display: off, unsupported, ready (the phone's lane opens apps on it) or needs_shell (the cable can). */
  display: string
  displayWhy: string
  /** The test display a run has open now, if any; mine when this computer's. */
  displayOpen: { id: number; pkg: string; mine: boolean } | null
  /** How many test displays may be open at once: 5 with the phone's Multi test display on, else 1. */
  displayMax: number
  /** Every run's test display now, of every computer. An older phone lists none. */
  displayRuns: PhoneDisplayRun[]
  /** Whether the phone lists its runs at all: an empty list from a current phone means none are open. */
  displayListed: boolean
  /** Each installed test app's version, such as "1.4 (14)", by package. */
  versions: Record<string, string>
  /** Test switches the phone changed and hasn't put back, by key. An older phone lists none. */
  switches: Record<string, SwitchChange>
}

/** A run's test display, as the phone lists it. */
export interface PhoneDisplayRun {
  id: number
  pkg: string
  label: string
  version: string
  /** The agent's name. */
  agent: string
  /** This computer's. */
  mine: boolean
  /** When it opened (ms since 1970). */
  since: number
  /** No call for a while: the phone closes it soon, and it holds nothing. */
  idle: boolean
}

/** A test run under way, on a test display or the phone's own screen, as dev_start and dev_status list it. */
export interface UnderWay {
  pkg: string
  label: string
  version: string
  agent: string
  /** The test display's id, or null on the phone's own screen. */
  display: number | null
  mine: boolean
  since: number
}

/** A version as runs show it: "1.4 (14)", the code alone, or nothing. */
export function versionText(name: unknown, code: unknown): string {
  const v = s(name).trim()
  const c = typeof code === 'number' && Number.isFinite(code) ? String(code) : ''
  if (!c) return v
  return v ? `${v} (${c})` : `(${c})`
}

/** "Todo (com.example.todo) 1.4 (14)": a run's app with its package and version. */
export function appText(run: Pick<UnderWay, 'pkg' | 'label' | 'version'>): string {
  const app = !run.label || run.label === run.pkg ? run.pkg : `${run.label} (${run.pkg})`
  return run.version ? `${app} ${run.version}` : app
}

function whereText(run: UnderWay): string {
  return run.display === null ? "the phone's own screen" : `test display ${run.display}`
}

function whoText(run: UnderWay): string {
  return `${run.agent || 'an agent'}${run.mine ? '' : ' on another computer'}`
}

/** The runs under way, a line each: app, package, version, agent, where and since when. */
export function underWayLines(runs: UnderWay[], now: number): string[] {
  return runs.map((r) => {
    const min = Math.floor(Math.max(0, now - r.since) / 60_000)
    return `- ${appText(r)}: ${whoText(r)}, ${whereText(r)}, ${min < 1 ? 'started under a minute ago' : `started ${min} min ago`}`
  })
}

/** Why dev_start for [pkg] has to wait on [same], with every run under way. */
export function sameAppText(same: UnderWay, all: UnderWay[], now: number): string {
  return [
    `${appText(same)} is already being tested by ${whoText(same)} on ${whereText(same)}. One package is tested in one run at a time (a build with another package name can run beside it): wait until that run finishes, then call dev_start again.`,
    'Under way now:',
    ...underWayLines(all, now),
  ].join('\n')
}

/** Where a run's app shows: the test display, the phone's own screen, or whichever the phone can do. */
export type DevDisplayChoice = 'auto' | 'test' | 'phone'

export function parseStatus(data: Record<string, unknown>): DevStatus {
  const shell = (data.shell && typeof data.shell === 'object' ? data.shell : {}) as Record<string, unknown>
  return {
    on: data.on !== false,
    apps: Array.isArray(data.apps) ? data.apps.filter((a): a is string => typeof a === 'string') : [],
    shell: s(shell.state) || 'off',
    shellWhy: s(shell.why),
    silent: data.silent === true,
    sdk: n(data.sdk),
    ...parseDisplay(data.display),
    versions: parseVersions(data.versions),
    switches: parseChanged(data.switches),
  }
}

function parseVersions(raw: unknown): Record<string, string> {
  const out: Record<string, string> = {}
  if (!raw || typeof raw !== 'object') return out
  for (const [pkg, v] of Object.entries(raw as Record<string, unknown>)) {
    if (!v || typeof v !== 'object') continue
    const o = v as Record<string, unknown>
    const text = versionText(o.versionName, o.versionCode)
    if (text) out[pkg] = text
  }
  return out
}

function parseDisplay(raw: unknown): Pick<DevStatus, 'display' | 'displayWhy' | 'displayOpen' | 'displayMax' | 'displayRuns' | 'displayListed'> {
  // An older phone has no test display at all, and one from before several lists no runs.
  const d = (raw && typeof raw === 'object' ? raw : {}) as Record<string, unknown>
  const open = d.open && typeof d.open === 'object' ? (d.open as Record<string, unknown>) : null
  const runs = Array.isArray(d.runs) ? d.runs : []
  return {
    display: s(d.state) || 'off',
    displayWhy: s(d.why),
    displayOpen: open ? { id: n(open.id), pkg: s(open.pkg), mine: open.mine === true } : null,
    displayMax: n(d.max) || 1,
    displayListed: Array.isArray(d.runs),
    displayRuns: runs.flatMap((r) => {
      if (!r || typeof r !== 'object') return []
      const o = r as Record<string, unknown>
      return [{ id: n(o.id), pkg: s(o.pkg), label: s(o.label), version: versionText(o.versionName, o.versionCode), agent: s(o.agent), mine: o.mine === true, since: n(o.since), idle: o.idle === true }]
    }),
  }
}

/** Whether a run can use the test display now: the phone opens apps on it through its lane, or this computer's cable can. */
export function testDisplayUsable(st: DevStatus, cable: boolean): boolean {
  return st.display === 'ready' || (st.display === 'needs_shell' && cable)
}

/** dev_status's lines on other agents' runs under way. */
function othersLines(runs: UnderWay[], now: number): string[] {
  if (!runs.length) return ['No other agent is testing now.']
  return [`Other runs under way (each package is tested in one run at a time; dev_start for one of these waits):`, ...underWayLines(runs, now)]
}

/** dev_status's line on the test display. */
export function displayLine(st: DevStatus, cable: boolean): string {
  switch (st.display) {
    case 'ready':
    case 'needs_shell':
      if (testDisplayUsable(st, cable)) {
        const how = st.display === 'ready' ? "the phone's debugging lane" : 'the USB cable'
        const many = st.displayMax > 1 ? ` Up to ${st.displayMax} runs at once each get their own, one package per run.` : ' One run at a time uses it.'
        return `Test display: yes, through ${how}. dev_start opens the app on a hidden screen of its own, so the person can keep using the phone (display "phone" runs on their screen instead).${many}`
      }
      return "Test display: on, but opening apps on it needs the USB cable or the phone's debugging lane, so runs use the phone's screen."
    case 'unsupported':
      return 'Test display: no, it needs Android 11 or later.'
    default:
      return 'Test display: off. Runs use the phone\'s screen; the person can turn it on under Settings > Labs > Dev Mode > Test display.'
  }
}


export function parseEvents(raw: unknown): DevEvent[] {
  if (!Array.isArray(raw)) return []
  const kinds: DevEventKind[] = ['crash', 'anr', 'left', 'phone', 'install', 'note']
  return raw.flatMap((e) => {
    if (!e || typeof e !== 'object') return []
    const o = e as Record<string, unknown>
    const kind = s(o.kind) as DevEventKind
    if (!kinds.includes(kind)) return []
    return [{ at: n(o.at), kind, pkg: s(o.pkg) || undefined, text: s(o.text).slice(0, 2000) }]
  })
}

/** What an install came to, worded for the agent. */
export function installLine(reply: Record<string, unknown>, phoneName: string): { done: boolean; ok: boolean; line: string } {
  const state = s(reply.state)
  const pkg = s(reply.pkg)
  const version = [s(reply.versionName), reply.versionCode !== undefined ? `(${s(reply.versionCode)})` : ''].filter(Boolean).join(' ')
  const app = `${pkg || 'the app'}${version ? ` ${version}` : ''}`
  const how: Record<string, string> = {
    shell: 'through the debugging lane, with no screen to tap',
    silent: 'as an update CalmOS may make without asking',
    confirmed: "with CalmOS pressing Android's Install button",
    cable: 'over the USB cable',
    person: 'by the person',
  }
  if (state === 'installed') return { done: true, ok: true, line: `Installed ${app} on ${phoneName} ${how[s(reply.how)] ?? ''}`.trimEnd() + '.' }
  if (state === 'failed') return { done: true, ok: false, line: `${phoneName} couldn't install ${app}: ${s(reply.message) || 'Android gave no reason'}.` }
  if (state === 'person') return { done: true, ok: false, line: `${phoneName} needs the person for this install: ${s(reply.message) || 'Android asked them something CalmOS leaves to them'}. Ask them, then call dev_install again or wait_for until "person".` }
  return { done: false, ok: false, line: '' }
}

export class DevTools {
  constructor(
    private readonly turn: Turn,
    private readonly phone: PhonePort,
    private readonly agent: string,
    private readonly deps: ToolDeps & DevDeps,
    /** Whose runs these are: the agent's id, which no other agent shares. */
    private readonly key: string = agent,
  ) {}

  private now = () => (this.deps.now ?? Date.now)()
  private get runs(): DevRuns {
    if (!this.deps.runs) throw new ToolFail('Test runs need this computer to save them; this build of CalmOS has no place for them.')
    return this.deps.runs
  }
  private adb(): CableRun {
    return this.deps.adb ?? runAdb
  }
  /** This computer's adb and the phone's serial, when the phone is on the cable. */
  private cable() {
    return this.phone.cable?.() ?? null
  }

  async status(): Promise<DevStatus> {
    return parseStatus(await this.turn.request('dev.status', {}))
  }

  /**
   * Every other agent's run under way now: the phone's test displays (every computer's) and this computer's runs
   * on the phone's own screen. Runs quiet for a while hold nothing and are left out.
   */
  underWay(st: DevStatus): UnderWay[] {
    const now = this.now()
    const mine = this.deps.runs?.current(this.key)
    const out: UnderWay[] = st.displayRuns
      .filter((r) => !r.idle && r.pkg && !(mine && r.mine && r.id === mine.display))
      .map((r) => ({ pkg: r.pkg, label: r.label, version: r.version || st.versions[r.pkg] || '', agent: r.agent, display: r.id, mine: r.mine, since: r.since }))
    const here = phoneId(this.phone)
    for (const { key, run } of this.deps.runs?.active(now) ?? []) {
      // Runs on another phone hold nothing here.
      if (key === this.key || (run.phoneId ?? here) !== here) continue
      // A test display the phone listed already counts; one from a phone too old to list them is added here.
      if (run.display !== undefined && out.some((r) => r.mine && r.display === run.display)) continue
      // A phone that lists its runs said which displays are open: one it doesn't list has closed.
      if (run.display !== undefined && st.displayListed) continue
      out.push({ pkg: run.pkg, label: '', version: st.versions[run.pkg] ?? '', agent: run.agent, display: run.display ?? null, mine: true, since: run.startedAt })
    }
    return out.sort((a, b) => a.since - b.since)
  }

  /** dev_status. Installs never wait on the cable or the lane, so the answer leads with them and says what's missing as a note. */
  async describe(): Promise<string> {
    const st = await this.status()
    const cable = this.cable()
    const run = this.deps.runs?.current(this.key)
    const how = cable
      ? 'over the USB cable'
      : st.shell === 'connected'
        ? 'through the debugging lane, with no screen to tap'
        : st.silent
          ? "updates to apps CalmOS installed go in silently; a first install has CalmOS press Android's Install button"
          : "CalmOS presses Android's Install button"
    return [
      `Dev Mode on ${this.phone.name}, connected over ${routeWord(this.phone.path)}.`,
      `Installs: ready over this connection (${how}). Install or update with dev_install, then test with dev_start; if Android still wants the person to allow installs from CalmOS, dev_install says so.`,
      logsLine(cable?.serial, st.shell, st.shellWhy),
      displayLine(st, !!cable),
      `Test apps: ${st.apps.length ? st.apps.map((pkg) => (st.versions[pkg] ? `${pkg} ${st.versions[pkg]}` : pkg)).join(', ') : 'none yet; dev_install adds each app it installs'}.`,
      ...(this.phone.features.includes(DEV_SWITCHES) ? [switchesLine(st.switches)] : []),
      ...(this.phone.features.includes(DEV_RECORD) ? [HAND_RECORDING] : []),
      run ? `Your run under way: ${run.pkg}, since ${Math.round((this.now() - run.startedAt) / 1000)} s ago. Every tool call is recorded until dev_finish.` : 'No run of yours under way. dev_start begins one.',
      ...othersLines(this.underWay(st), this.now()),
    ].join('\n')
  }

  /** dev_install: over the cable when there is one, else the APK goes to the phone, which installs it itself. */
  async install(raw: string, grant: boolean): Promise<string> {
    const path = raw.startsWith('~/') ? join(homedir(), raw.slice(2)) : raw
    if (!isAbsolute(path)) throw new ToolFail('Give the absolute path to the .apk on this computer.')
    if (!path.toLowerCase().endsWith('.apk')) throw new ToolFail('Only .apk files can be installed. Build one first, for example with ./gradlew assembleDebug.')
    if (!existsSync(path) || !statSync(path).isFile()) throw new ToolFail(`There is no file at ${path}.`)
    const size = statSync(path).size
    if (size === 0 || size > MAX_APK) throw new ToolFail(`That APK is ${size} bytes, which the phone won't take.`)
    const outcome = await installOn(this.phone, path, size, {
      agent: this.agent,
      grant,
      adb: this.adb(),
      now: this.now,
      result: (token) => this.turn.request('dev.result', { token, waitMs: RESULT_WAIT_MS }, RESULT_WAIT_MS + 10_000),
      // The phone names what went in, and adds it to its test apps.
      adopt: (since) => this.turn.agent('dev.adopt', { since }),
    })
    switch (outcome.kind) {
      case 'cableFailed':
        throw new ToolFail(`adb couldn't install ${basename(path)}: ${lastLine(outcome.text) || 'no reason given'}.`)
      case 'cable': {
        const { adopted } = outcome
        const line = installLine({ state: 'installed', how: 'cable', pkg: adopted.pkg, versionName: adopted.versionName, versionCode: adopted.versionCode }, this.phone.name).line
        this.note('install', s(adopted.pkg), line)
        return `${line} Next: dev_start with its package to test it.`
      }
      case 'cantSend':
        throw new ToolFail("This version of CalmOS on the computer can't send apps. Ask the person to update it.")
      case 'unsent':
        throw new ToolFail(`${this.phone.name} didn't take ${basename(path)}. Check that Dev Mode is on in Settings > Labs on the phone and that it stayed connected, then try again.`)
      case 'phone': {
        const { reply } = outcome
        const result = installLine(reply, this.phone.name)
        this.note('install', s(reply.pkg), result.line)
        if (!result.ok) throw new ToolFail(result.line)
        // Some phones (OnePlus, Oppo, Xiaomi) open their own "Installed" screen after Android's installer, under the app.
        const sheet = s(reply.how) === 'confirmed' ? ' If the phone\'s own "Installed" screen shows up later (some phones open one), close it and carry on.' : ''
        return `${result.line} Next: dev_start with package "${s(reply.pkg)}" to test it.${sheet}`
      }
      case 'timeout':
        throw new ToolFail(`${this.phone.name} took ${basename(path)} but hasn't said it's installed after ${INSTALL_MS / 60_000} minutes. Call dev_status, or look at the phone with screenshot.`)
      case 'stopped':
        // Only an APK dropped on the window can be stopped; dev_install passes no stop and always waits.
        throw new ToolFail('The install was stopped.')
    }
  }

  /** dev_start: watches [pkg] for crashes, starts recording, and opens it. [record]: the step film at dev_finish. */
  start(pkg: string, goal: string, clear: boolean, launch: boolean, display: DevDisplayChoice = 'auto', record: RecordMode = 'off'): Promise<string> {
    if (!isPackage(pkg)) throw new ToolFail('Give the package name, such as "com.example.app".')
    // One start at a time on each phone, whichever agent: a run takes its app and screen before the next start checks them.
    const phone = `\u0000start:${phoneId(this.phone)}`
    return this.runs.serial(this.key, () => this.runs.serial(phone, () => this.startNow(pkg, goal, clear, launch, display, record)))
  }

  /**
   * Takes the phone's own screen for a run: refused while another run here tests on it; a run on it that went quiet
   * for [RUN_IDLE_MS] is ended, so its agent's next call is told, rather than act on a screen another run now has.
   */
  private async takePhoneScreen(others: UnderWay[], display: DevDisplayChoice, st: DevStatus): Promise<void> {
    const screen = others.find((r) => r.display === null && r.mine)
    if (screen) {
      throw new ToolFail(
        [
          `${appText(screen)} is being tested by ${screen.agent || 'another agent'} on the phone's own screen, and two runs can't share it: wait until that run finishes, then call dev_start again.${display === 'phone' && testDisplayUsable(st, !!this.cable()) ? ' Or leave display out to test on a test display.' : ''}`,
          'Under way now:',
          ...underWayLines(others, this.now()),
        ].join('\n'),
      )
    }
    const here = phoneId(this.phone)
    for (const { key, run } of this.runs.idle(this.now())) {
      if (key === this.key || run.display !== undefined || (run.phoneId ?? here) !== here) continue
      if (!this.runs.drop(key, run, `Your Dev Mode run for ${run.pkg} was ended after ${RUN_IDLE_MS / 60_000} minutes with no calls, and another agent's run now uses the phone's screen. Call dev_start to test again; its steps so far weren't saved as a report.`)) continue
      await this.turn.request('dev.watch', { pkg: run.pkg, on: false, run: run.id }).catch(() => {})
    }
  }

  private async startNow(pkg: string, goal: string, clear: boolean, launch: boolean, display: DevDisplayChoice, record: RecordMode = 'off'): Promise<string> {
    const old = this.runs.current(this.key)
    const lines: string[] = []
    if (old) {
      await this.finishNow('blocked', 'A new run started before this one was finished.')
      lines.push(`The run for ${old.pkg} was still open, so it was closed as blocked.`)
    }
    // Decided before the run starts, so a run that must wait, or an explicit "test" that can't be had, fails with nothing begun.
    const st = await this.status()
    const others = this.underWay(st)
    const same = others.find((r) => r.pkg === pkg)
    if (same) throw new ToolFail(sameAppText(same, others, this.now()))
    const onTest = display === 'phone' ? false : this.wantsTestDisplay(st, display === 'test')
    if (!onTest) await this.takePhoneScreen(others, display, st)
    if (clear) lines.push(await this.reset(pkg, 'data'))
    const run = this.runs.start(this.key, pkg, goal, this.phone.name, routeWord(this.phone.path), this.now(), this.agent)
    run.phoneId = phoneId(this.phone)
    run.record = record
    try {
      // The phone keeps each run's watch apart, by the run's id.
      await this.turn.agent('dev.watch', { pkg, on: true, run: run.id })
    } catch (error) {
      this.runs.end(this.key, run)
      throw error
    }
    lines.unshift(`Run ${run.id} started for ${pkg}. Every tool call is recorded, with screenshots, until dev_finish; CalmOS watches for crashes and freezes meanwhile. Record what you verify with dev_check.`)
    const film = recordLine(record)
    if (film) lines.splice(1, 0, film)
    if (onTest) {
      const shown = await this.openTestDisplay(pkg, launch).catch((error: unknown) => ({
        ok: false as const,
        why: error instanceof Error ? error.message : String(error),
        busy: error instanceof ToolFail && error.failure?.code === 'busy',
      }))
      if (shown.ok) {
        run.display = shown.id
        if (launch) run.step('open_app', { app: pkg, fresh: true, display: 'test' }, { content: [{ type: 'text', text: shown.line }] }, this.now())
        lines.push('', shown.line)
        return lines.join('\n')
      }
      // The phone may have made the display before the app failed to open on it.
      await this.closeTestDisplay()
      // Every test display in use, or the app in another run: the run waits rather than take the person's screen.
      // The phone's own screen too, while another run tests on it.
      const fallback = display === 'test' || shown.busy ? null : await this.takePhoneScreen(others, display, st).then(() => null, (error: unknown) => error)
      if (display === 'test' || shown.busy || fallback) {
        // Nothing of this run stays: its crash watch and the run itself go too.
        await this.turn.request('dev.watch', { pkg, on: false, run: run.id }).catch(() => {})
        this.runs.end(this.key, run)
        if (fallback instanceof ToolFail) throw new ToolFail(`The test display couldn't be used (${shown.why.replace(/\.$/, '')}). ${fallback.message}`)
        if (fallback) throw fallback
        throw new ToolFail(shown.busy ? shown.why : `The test display couldn't be used: ${shown.why}`)
      }
      lines.push('', `The test display couldn't be used (${shown.why}), so this run uses the phone's screen.`)
    }
    if (launch) {
      const opened = await this.turn.openPackage(pkg)
      run.step('open_app', { app: pkg, fresh: true }, { content: [{ type: 'text', text: opened }] }, this.now())
      lines.push('', opened)
    }
    return lines.join('\n')
  }

  /** Whether this run goes on the test display: when it can, or must ([must], display "test"). */
  private wantsTestDisplay(st: DevStatus, must: boolean): boolean {
    if (testDisplayUsable(st, !!this.cable())) return true
    if (must) throw new ToolFail(st.display === 'needs_shell' ? `${st.displayWhy || "The test display needs the USB cable or the phone's debugging lane."} Use display "phone" to test on the phone's screen.` : displayLine(st, false))
    return false
  }

  /**
   * Opens the test display for [pkg] and, with [launch], the app on it: the phone does it through its lane, else
   * this computer's cable with am start --display. From then on this run's own calls name that display (targets).
   */
  private async openTestDisplay(pkg: string, launch: boolean): Promise<{ ok: true; id: number; line: string } | { ok: false; why: string; busy?: boolean }> {
    const cable = this.cable()
    let reply = await this.turn.agent('dev.display', { op: 'open', pkg, fresh: true, launch, targets: true, agent_key: this.key })
    const id = n(reply.id)
    if (launch && reply.launched !== true) {
      const component = s(reply.component)
      if (!cable || !component) return { ok: false, why: s(reply.why) || "the phone couldn't open the app there" }
      const out = await this.adb()(cable.bin, ['-s', cable.serial, 'shell', 'am', 'start', '--display', String(id), '-W', '-S', '-n', component], SHELL_MS)
      const text = `${out.stdout}\n${out.stderr}`
      if (!out.ok || /^(Error|Exception)/m.test(text)) return { ok: false, why: `adb couldn't open it there: ${lastLine(text) || 'no reason given'}` }
      reply = { ...reply, ...(await this.turn.agent('dev.display', { op: 'check', pkg, agent_key: this.key })) }
    }
    const size = n(reply.w) && n(reply.h) ? ` (${n(reply.w)}×${n(reply.h)})` : ''
    const parts = [
      launch ? `Opened ${pkg} on the test display${size}, a hidden screen of its own, so the person can keep using the phone.` : `The test display${size} is open for ${pkg}; open_app opens it there.`,
      reply.tree === false
        ? "The phone doesn't list that display's windows, so screen has no element list there: use screenshot, and tap or swipe with x and y."
        : `screen, screenshot, taps and typing act on it as usual; Back needs the phone's debugging lane (over the cable: adb shell input -d ${id} keyevent 4).`,
      "Android's keyboard doesn't show there (type sets the text itself), and Home, recents and the notification shade belong to the phone's screen.",
    ]
    if (launch && reply.shown === false && reply.tree !== false) parts.push(`${pkg} didn't show on it yet; take a screenshot to see.`)
    return { ok: true, id, line: parts.join(' ') }
  }

  /** Closes this computer's test display; its app goes with it. Nothing to close is fine. */
  private async closeTestDisplay(): Promise<void> {
    await this.turn.request('dev.display', { op: 'close', agent: this.agent, agent_key: this.key }).catch(() => {})
  }

  /**
   * dev_check: one thing the agent verified, for the report. On the phone's
   * own screen, the pointer (when Show pointer is on and the phone takes
   * stamps) stamps a tick or a cross for it; the check stands whether or not
   * that shows.
   */
  async check(what: string, passed: boolean, details: string): Promise<string> {
    const run = this.runs.current(this.key)
    if (!run) throw new ToolFail('No run under way. Call dev_start first.')
    run.event({ at: this.now(), kind: 'check', pkg: run.pkg, text: details ? `${what}: ${details}` : what, passed })
    if (run.display === undefined && this.turn.acts(DRAW2)) {
      await this.turn.agent('agent.draw', { marks: [{ kind: passed ? 'tick' : 'cross', id: 'dev-check' }] }).catch(() => {})
    }
    const events = run.events.filter((e) => e.kind === 'check')
    return `Recorded ${passed ? 'PASS' : 'FAIL'}: ${what}. ${events.filter((e) => e.passed).length} passed, ${events.filter((e) => e.passed === false).length} failed so far.`
  }

  /** dev_finish: the phone's events and the logs go into report.json and report.md. */
  finish(verdict: Verdict, summary: string, keepSwitches = false): Promise<string> {
    return this.runs.serial(this.key, () => this.finishNow(verdict, summary, keepSwitches))
  }

  /** The run stays open until its report is saved, so a finish that fails can be tried again. */
  private async finishNow(verdict: Verdict, summary: string, keepSwitches = false): Promise<string> {
    const run = this.runs.current(this.key)
    if (!run) throw new ToolFail('No run under way. Call dev_start first.')
    const switched = await this.putBackSwitches(run, keepSwitches)
    if (!run.watched) {
      // Turning the watch off hands its events over once, so they're kept on the run.
      try {
        run.watched = { events: parseEvents((await this.turn.request('dev.watch', { pkg: run.pkg, on: false, run: run.id })).events), note: '' }
      } catch (error) {
        run.watched = { events: [], note: `The phone's crash watch couldn't be read: ${error instanceof Error ? error.message : String(error)}` }
      }
    }
    const phoneEvents = run.watched.events
    const watchNote = run.watched.note
    if (!run.logs) {
      const logs: { crash?: string; app?: string; note?: string } = {}
      const lane = await this.lane()
      if (lane) {
        logs.crash = await this.logs(run.pkg, true, LOG_LINES).catch(() => undefined)
        logs.app = await this.logs(run.pkg, false, LOG_LINES).catch(() => undefined)
      } else logs.note = NO_LOGCAT
      if (watchNote) logs.note = [logs.note, watchNote].filter(Boolean).join(' ')
      run.logs = logs
    }
    const logs = run.logs
    if (run.display !== undefined) {
      await this.closeTestDisplay()
      run.display = undefined
    }
    const report = run.report(verdict, summary, this.now(), phoneEvents, logs)
    const film = await run.film(report, this.runs.film)
    const saved = run.save(report)
    this.runs.end(this.key, run)
    const crashes = report.crashes.map((c) => `- ${c.kind === 'anr' ? 'Not responding' : 'Crash'}: ${c.text}`)
    const left = report.events.filter((e) => e.kind === 'left').length
    // Screens Android put on the phone's own display, where the person saw them and the test display couldn't reach them.
    const onPhone = report.events.filter((e) => e.kind === 'phone').map((e) => `- ${PHONE_EVENT}: ${e.text}`)
    return [
      `Run ${run.id}: ${verdict.toUpperCase()}. ${report.steps.length} steps in ${report.seconds} s; checks ${report.checks.passed} passed, ${report.checks.failed} failed; ${report.crashes.length} crashes or freezes${left ? `; the app left the screen ${left} times without a crash dialog` : ''}.`,
      ...crashes,
      ...onPhone,
      ...(switched ? [switched] : []),
      `Report: ${saved.md}`,
      `Data: ${saved.json}`,
      ...filmLines(film, run.record),
      logs.crash?.trim() ? `Crash log (start):\n${logs.crash.trim().split('\n').slice(0, 40).join('\n')}` : logs.note ?? 'No crash in the crash log.',
    ].join('\n')
  }

  /**
   * dev_switch: sets one test switch through the phone's debugging lane, or puts switches back. The phone keeps what
   * each was before, so after a computer goes away the change stays but its notification offers Restore.
   */
  async switchSetting(setting: string, value: string, pkg: string, restore: boolean): Promise<string> {
    // In line with dev_start and dev_finish, so a run can't finish between a switch going on and the run noting it.
    return this.runs.serial(this.key, () => this.switchNow(setting, value, pkg, restore))
  }

  private async switchNow(setting: string, value: string, pkg: string, restore: boolean): Promise<string> {
    if (!this.phone.features.includes(DEV_SWITCHES)) throw new ToolFail(`CalmOS on ${this.phone.name} is too old for test switches. Ask the person to update it.`)
    const run = this.runs.current(this.key)
    if (setting && !(SWITCH_SETTINGS as readonly string[]).includes(setting)) throw new ToolFail(`There is no test switch called ${setting}. These are: ${SWITCH_SETTINGS.join(', ')}.`)
    if (pkg && !isPackage(pkg)) throw new ToolFail('Give the package name, such as "com.example.app".')
    if (restore) {
      // Putting back needs no agent session on the phone: it only undoes.
      const reply = await this.turn.request('dev.switch', { restore: true, ...(setting ? { setting } : {}), ...(pkg ? { pkg } : {}) })
      const back = Object.keys(parseChanged(reply.changed))
      if (run) {
        // What the phone dealt with leaves the run's list; with the lane gone, only what went back does, so dev_finish tries the rest again.
        const asked = (key: string) => !setting || key === setting || (setting === 'app_locale' && (pkg ? key === `app_locale:${pkg}` : key.startsWith('app_locale:')))
        const handled = reply.laneGone !== true
        for (const key of [...run.switches]) if (back.includes(key) || (handled && asked(key))) run.switches.delete(key)
        run.event({ at: this.now(), kind: 'switch', pkg: run.pkg, text: `restore: ${s(reply.text)}` })
      }
      return restoreText(reply, this.phone.name)
    }
    if (!setting) throw new ToolFail(`Name the setting: ${SWITCH_SETTINGS.join(', ')}; or pass restore true.`)
    if (!value) throw new ToolFail('Give the value to set, such as "dark", "1.3", "largest", "hi", "off" or "on".')
    // An app's language is for a test app: the run's own when none is named.
    const app = setting === 'app_locale' ? pkg || run?.pkg || '' : ''
    if (setting === 'app_locale' && !app) throw new ToolFail('app_locale needs package, the test app whose language changes.')
    let reply: Record<string, unknown>
    try {
      reply = await this.turn.agent('dev.switch', { setting, value, ...(app ? { pkg: app } : {}) })
    } catch (error) {
      // A change that failed partway (one of the animation scales) is still kept on the phone: dev_finish asks for it
      // back too. A switch the phone never changed is simply not there to put back.
      run?.switches.add(app ? `app_locale:${app}` : setting)
      throw error
    }
    const changed = parseChanged(reply.changed)
    const lines = Object.entries(changed).map(([key, change]) => switchText(key, change))
    if (run) {
      for (const key of Object.keys(changed)) run.switches.add(key)
      run.event({ at: this.now(), kind: 'switch', pkg: run.pkg, text: lines.join('; ') })
    }
    const after = run
      ? 'dev_finish puts it back unless keep_switches is true.'
      : 'Put it back with dev_switch restore true when you are done; the phone also offers Restore in its notification.'
    return [`Set on ${this.phone.name}: ${lines.join('; ') || setting}. This changes the whole phone, not just the test app. ${after}`, s(reply.note)].filter(Boolean).join(' ')
  }

  /**
   * check_accessibility: the phone's accessibility check on the screen this agent acts on (its run's test display, or
   * the phone's), each issue with the element number read_screen gives it. Inside a run, dev_finish's report lists them.
   */
  async checkAccessibility(): Promise<string> {
    if (!this.phone.features.includes(DEV_INSPECT)) throw new ToolFail(`CalmOS on ${this.phone.name} is too old for the accessibility check. Ask the person to update it.`)
    const reply = await this.turn.agent('dev.inspect', {})
    const issues = parseA11yIssues(reply.issues)
    const screen = screenName(reply)
    const run = this.runs.current(this.key)
    run?.accessibility({ at: this.now(), screen, issues })
    return a11yText(screen, issues, reply.cut === true, reply.web === true, !!run)
  }

  /** dev_finish: puts back what [run] switched, unless the agent keeps them; the line for the answer, if any. */
  private async putBackSwitches(run: DevRun, keep: boolean): Promise<string | undefined> {
    if (!run.switches.size) return undefined
    const keys = [...run.switches]
    if (keep) return `Test switches left as set: ${keys.join(', ')}. The phone's notification offers Restore, or call dev_switch restore true.`
    try {
      const reply = await this.turn.request('dev.switch', { restore: true, keys })
      if (reply.laneGone === true) for (const key of Object.keys(parseChanged(reply.changed))) run.switches.delete(key)
      else run.switches.clear()
      run.event({ at: this.now(), kind: 'switch', pkg: run.pkg, text: `restore: ${s(reply.text)}` })
      return `Test switches: ${restoreText(reply, this.phone.name)}`
    } catch (error) {
      const why = error instanceof Error ? error.message : String(error)
      run.event({ at: this.now(), kind: 'switch', pkg: run.pkg, text: `restore failed: ${why}` })
      return `Test switches couldn't be put back (${why.replace(/\.$/, '')}). The phone's notification still offers Restore; tell the person.`
    }
  }

  /** Which lane runs shell commands now: the cable, the phone's own, or none. */
  private async lane(): Promise<'cable' | 'phone' | null> {
    if (this.cable()) return 'cable'
    try {
      // A paired lane connects when a command needs it, so it counts too.
      const shell = (await this.status()).shell
      return shell === 'connected' || shell === 'paired' ? 'phone' : null
    } catch {
      return null
    }
  }

  /** One allowed command, over the cable or the phone's debugging lane; its output. */
  async shell(argv: string[], apps?: string[]): Promise<{ out: string; code: number | null; cut: boolean }> {
    const cable = this.cable()
    if (cable) {
      const tests = new Set(apps ?? (await this.status()).apps)
      const verdict = checkCommand(argv, tests)
      if (!verdict.ok) throw new ToolFail(verdict.why)
      const out = await this.adb()(cable.bin, ['-s', cable.serial, 'shell', ...argv.map(quote)], SHELL_MS)
      const text = `${out.stdout}${out.stderr ? `\n${out.stderr}` : ''}`.trimEnd()
      const removed = uninstalled(argv)
      // The phone's lane forgets an app it uninstalls itself; over the cable it's told, so a later app with the
      // same name isn't a test app by inheritance. Older phones don't know dev.forget, which changes nothing.
      if (removed && out.ok && /\bSuccess\b/.test(text)) await this.turn.agent('dev.forget', { pkg: removed }).catch(() => {})
      return { out: text, code: out.ok ? 0 : 1, cut: false }
    }
    const reply = await this.turn.agent('dev.shell', { argv })
    return { out: s(reply.out), code: typeof reply.code === 'number' ? reply.code : null, cut: reply.cut === true }
  }

  /** logcat's crash buffer, kept to [pkg]'s crashes when it is given, or [pkg]'s own lines. */
  async logs(pkg: string, crashOnly: boolean, lines: number): Promise<string> {
    if (crashOnly) {
      // The buffer keeps crashes from days back and from every process (init, system apps): only [pkg]'s are shown.
      const crash = (n: number) => this.shell(['logcat', '-d', '-b', 'crash', '-v', 'threadtime', '-t', String(n)])
      if (!pkg) return (await crash(lines)).out
      // The lane keeps only the start of long output, which is the oldest lines: a cut scan is read again shorter,
      // keeping what the first scan found when the shorter one finds nothing.
      const first = await crash(Math.max(lines, CRASH_SCAN))
      const failed = (r: { code: number | null }) => r.code !== null && r.code !== 0
      const why = (r: { code: number | null; out: string }) => `Couldn't read the crash log (exit ${r.code})${r.out.trim() ? `: ${r.out.trim()}` : '.'}`
      if (failed(first)) return why(first)
      let mine = crashesOf(first.out, pkg)
      const cut = first.cut
      if (first.cut && lines < CRASH_SCAN) {
        const again = await crash(lines)
        if (failed(again)) {
          const older = mine.trim() ? `${mine.split('\n').slice(-lines).join('\n')}\n\n` : ''
          return `${older}${why(again)} Its newest lines may be missing${older ? ', so a later crash may not be shown above' : ''}.`
        }
        // Kept cut even when the retry came back whole: a crash between the two reads wasn't searched.
        const newer = crashesOf(again.out, pkg)
        if (newer.trim()) mine = newer
      }
      if (mine.trim()) return mine.split('\n').slice(-lines).join('\n')
      if (cut) return `No crash of ${pkg} in the parts of the crash log that came back; the log was too long to read whole, so part of it wasn't searched.`
      return first.out.trim() && !/^-+ beginning of crash\s*$/.test(first.out.trim()) ? `No crash of ${pkg} in the crash log. Crashes of other processes there were left out.` : ''
    }
    if (!pkg) return (await this.shell(['logcat', '-d', '-v', 'threadtime', '-t', String(lines)])).out
    const pid = (await this.shell(['pidof', pkg])).out.trim().split(/\s+/)[0]
    if (!pid || !/^\d+$/.test(pid)) return `${pkg} isn't running, so it has no log lines of its own now. Its crashes are in the crash log (crash_only true).`
    return (await this.shell(['logcat', '-d', '-v', 'threadtime', '--pid', pid, '-t', String(lines)])).out
  }

  /** dev_logs. A crash log with no package is kept to the run's app, while a run is under way. */
  async readLogs(pkg: string, crashOnly: boolean, lines: number): Promise<string> {
    if (pkg && !isPackage(pkg)) throw new ToolFail('Give the package name, such as "com.example.app".')
    if (!(await this.lane())) throw new ToolFail(noLane(this.phone.name))
    const app = pkg || (crashOnly ? (this.deps.runs?.current(this.key)?.pkg ?? '') : '')
    const text = await this.logs(app, crashOnly, lines)
    return text.trim() ? text : crashOnly ? (app ? `No crash of ${app} in the crash log.` : 'The crash log is empty.') : 'No log lines.'
  }

  /** dev_shell. */
  async runShell(argv: string[]): Promise<string> {
    if (isSwitchCommand(argv)) throw new ToolFail(USE_SWITCH)
    if (!(await this.lane())) throw new ToolFail(noLane(this.phone.name))
    const { out, code, cut } = await this.shell(argv)
    const run = this.runs.current(this.key)
    run?.event({ at: this.now(), kind: 'note', pkg: run.pkg, text: `shell: ${argv.join(' ').slice(0, 300)}` })
    const shown = out.length > SHOWN_CHARS
    const end = cut || shown ? `\n(Output was cut${shown ? ` at ${SHOWN_CHARS} characters` : ' on the phone'}; narrow the command, such as logcat -t, to see the rest.)` : ''
    return `${code === 0 || code === null ? '' : `Exit code ${code}.\n`}${out.trim() ? out.slice(0, SHOWN_CHARS) : '(no output)'}${end}`
  }

  /** dev_reset: clears a test app's data, stops it, or uninstalls it. */
  async reset(pkg: string, what: string): Promise<string> {
    if (!(await this.lane())) throw new ToolFail(noLane(this.phone.name))
    const argv = what === 'uninstall' ? ['pm', 'uninstall', pkg] : what === 'stop' ? ['am', 'force-stop', pkg] : ['pm', 'clear', pkg]
    const { out, code } = await this.shell(argv)
    // am force-stop prints nothing when it works, so its exit code says.
    const done = what === 'stop' ? code === 0 || code === null : /\bSuccess\b/i.test(out)
    if (!done) throw new ToolFail(`${argv.join(' ')} didn't work: ${lastLine(out) || 'no answer'}.`)
    return what === 'uninstall' ? `Uninstalled ${pkg}.` : what === 'stop' ? `Stopped ${pkg}.` : `Cleared ${pkg}'s data: it starts as if just installed.`
  }

  private note(kind: DevEventKind, pkg: string, text: string) {
    const run = this.runs.current(this.key)
    run?.event({ at: this.now(), kind, pkg: pkg || undefined, text })
  }
}

/** dev.inspect's issues: `{i?, rule, text}` each. */
export function parseA11yIssues(raw: unknown): A11yIssue[] {
  if (!Array.isArray(raw)) return []
  return raw.flatMap((e) => {
    if (!e || typeof e !== 'object') return []
    const o = e as Record<string, unknown>
    const rule = s(o.rule)
    const text = s(o.text).slice(0, 500)
    if (!rule || !text) return []
    return [{ ...(typeof o.i === 'number' && Number.isInteger(o.i) ? { i: o.i } : {}), rule, text }]
  })
}

/** "Todo (com.example.todo), MainActivity": the app and screen dev.inspect looked at. */
export function screenName(reply: Record<string, unknown>): string {
  const pkg = s(reply.pkg)
  const app = s(reply.app)
  const name = !app || app === pkg ? pkg || 'the app' : `${app} (${pkg})`
  const activity = s(reply.activity)
  return activity ? `${name}, ${activity}` : name
}

/** check_accessibility's answer: a line per issue, led by its element number. */
export function a11yText(screen: string, issues: A11yIssue[], cut: boolean, web: boolean, inRun: boolean): string {
  const count = issues.length === 0 ? 'no issues found' : issues.length === 1 ? '1 issue' : `${issues.length} issues`
  const lines = [`${screen}: ${count}.`]
  for (const issue of issues) lines.push(`- ${issue.i === undefined ? '' : `[${issue.i}] `}${ruleTitle(issue.rule)}: ${issue.text}`)
  if (issues.some((i) => i.i !== undefined)) lines.push('Numbers are the elements read_screen lists for this screen; call read_screen before acting on one. An issue with none is on a view read_screen leaves out.')
  if (cut) lines.push('Only the first 6000 views were checked.')
  if (web) lines.push('Web content may be incomplete: accessibility shows only part of it.')
  lines.push(inRun ? "Check each screen you reach; dev_finish's report lists every issue found." : 'Contrast is not checked.')
  return lines.join('\n')
}

/** The app an uninstall command removes, or undefined when [argv] isn't one. */
export function uninstalled(argv: string[]): string | undefined {
  const pm = argv[0] === 'pm' ? argv.slice(1) : argv[0] === 'cmd' && argv[1] === 'package' ? argv.slice(2) : undefined
  if (!pm || pm[0] !== 'uninstall') return undefined
  return pm.slice(1).filter((a) => !a.startsWith('-') && isPackage(a)).at(-1)
}

/** A word for adb's own shell, which joins the words with spaces: each goes in single quotes. */
export const quote = (arg: string) => `'${arg.replaceAll("'", `'\\''`)}'`

export function routeWord(path: PhonePort['path']): string {
  return path === 'lan' ? 'Wi-Fi' : path === 'tailscale' ? 'Tailscale' : path === 'usb' ? 'USB' : path === 'relay' ? 'the relay' : 'an unknown route'
}

/** What a run without the cable or lane leaves out: a note for the report, never a question for the person. */
export const NO_LOGCAT = 'No USB cable or debugging lane in this run, so the report has no logcat; the phone still watched for crashes and freezes.'

/** dev_status's line on logs and the shell: how they go, or what is left out without them. */
export function logsLine(serial: string | undefined, shell: string, why: string): string {
  if (serial) return `Logs and shell: over the USB cable (adb ${serial}), so dev_logs, dev_shell, dev_reset, clear_data and grant_permissions work.`
  if (shell === 'connected') return 'Logs and shell: through the debugging lane, so dev_logs, dev_shell, dev_reset, clear_data and grant_permissions work.'
  if (shell === 'paired') return `Logs and shell: the debugging lane is paired and connects when one of them is called${why ? ` (${why.replace(/[.\s]+$/, '')})` : ''}.`
  const lane = shell === 'unpaired' ? 'not paired' : shell === 'unsupported' ? 'needs Android 12 or newer' : 'off'
  return `Logs and shell: none in this session (no USB cable; debugging lane ${lane}). That leaves out dev_logs, dev_shell, dev_reset, clear_data and grant_permissions, and the report has no logcat; crash and freeze watching still works. Test without them and say what wasn't covered in dev_finish's summary.`
}

/**
 * The entries of [pkg]'s crashes in a crash buffer printed with -v threadtime. An entry is one crash's lines from one
 * process (the app itself, or crash_dump for a native crash), kept when one of its lines names the package. Lines from
 * other processes in between don't end it; a crash's first line does, so a later process reusing the pid is its own.
 */
export function crashesOf(text: string, pkg: string): string {
  const entries: { pid: string; lines: string[] }[] = []
  const open = new Map<string, { pid: string; lines: string[] }>()
  for (const line of text.split('\n')) {
    const pid = line.match(/^\d\d-\d\d\s+\d\d:\d\d:\d\d\.\d+\s+(\d+)\s+\d+\s+[VDIWEFA]\s/)?.[1]
    if (!pid) continue
    const entry = open.get(pid)
    if (entry && !CRASH_START.test(line)) entry.lines.push(line)
    else {
      const started = { pid, lines: [line] }
      entries.push(started)
      open.set(pid, started)
    }
  }
  const named = (line: string) => {
    for (let at = line.indexOf(pkg); at >= 0; at = line.indexOf(pkg, at + 1)) {
      const before = line[at - 1]
      const after = line[at + pkg.length]
      if ((!before || !WORD.test(before)) && (!after || !WORD.test(after))) return true
    }
    return false
  }
  return entries.filter((e) => e.lines.some(named)).flatMap((e) => e.lines).join('\n')
}

/**
 * The first line of a crash, by its tag and the start of its message: a Java crash, a native one, and crash_dump's
 * report of it. It starts a new entry even in the same pid; the same words later in a message don't.
 */
const CRASH_START = /^\S+\s+\S+\s+\d+\s+\d+\s+[EF]\s+(?:AndroidRuntime\s*: FATAL EXCEPTION\b|libc\s*: Fatal signal \d+|DEBUG\s*: \*\*\* \*\*\*)/

/** A character that can be part of a package name, so a match next to one is another name. */
const WORD = /[A-Za-z0-9_.]/

export const noLane = (phone: string) =>
  `This needs the USB cable or Dev Mode's debugging lane on ${phone}, and neither is in this session. Carry on without it: dev_install, test runs and crash watching all work, and dev_finish's summary can say what wasn't covered. To restart the app, go home, open recents and swipe it away, then open it again.`

/** What putting switches back came to, from the phone's dev.switch answer. */
export function restoreText(reply: Record<string, unknown>, phone: string): string {
  const text = s(reply.text) || 'Done.'
  return reply.laneGone === true ? `${text} ${phone}'s debugging lane couldn't be reached, so the rest stay changed and its notification offers Restore.` : text
}

/**
 * Whether a dev_shell command is one of the switches that came with test switches (display size, show taps, pointer
 * location, don't keep activities, an app's language, layout bounds): those go through dev_switch, so the phone keeps
 * what each was and puts it back. The same as DevSwitchRules.isSwitchCommand on the phone.
 */
export function isSwitchCommand(argv: readonly string[]): boolean {
  switch (argv[0]) {
    case 'wm':
      return argv[1] === 'density' && argv.length > 2
    case 'settings':
      return argv[1] === 'put' && ['show_touches', 'pointer_location', 'always_finish_activities'].includes(argv[3] ?? '')
    case 'cmd':
      return argv[1] === 'locale'
    case 'setprop':
      return true
    default:
      return false
  }
}

export const USE_SWITCH = "That's a test switch: use dev_switch, so the phone keeps what it was and puts it back."
