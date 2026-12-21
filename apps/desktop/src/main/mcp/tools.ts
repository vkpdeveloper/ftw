// The MCP tools: their definitions for tools/list, and each call turned into phone requests. No Electron.
import { appOfKind, isKind, kindNamed, knownPackage, parseApps, PKG, resolveApp, type PhoneApp } from './apps'
import { existsSync, statSync } from 'node:fs'
import { homedir } from 'node:os'
import { basename, isAbsolute, join } from 'node:path'
import { BACKGROUND_ACT, BACKGROUND_GONE, BURST, BURST_MS, explainFailure, failureOf, hasCardNumber, NO_SESSION, NOT_CONNECTED, parseStart, PERSON_STEP, phoneId, phoneLine, pickPhone, timeoutFor, type PhoneFailure, type PhonePort, type StartInfo } from './phone'
import { checkArgs, type ObjectSchema, type PropSchema, type ScalarSchema } from './schema'
import { findNodes, fold, nodeLabel, nodeLine, parseScreen, renderChanges, renderScreen, rowWords, screenHas, screenLines, screenText, type AgentScreen, type ScreenNode } from './screen'
import type { AgentTimes } from './timings'
import { type DevDisplayChoice, DevTools, type DevDeps } from './devtools'
import { DEV, SWITCH_SETTINGS, VERDICTS, type DevRuns, type Verdict } from './devrun'
import { RECORD_MODES, type RecordMode } from './devfilm'
import type { AgentAppId } from '../../shared/agentapps'

export type ToolContent = { type: 'text'; text: string } | { type: 'image'; data: string; mimeType: string }
export interface ToolResult {
  content: ToolContent[]
  isError?: boolean
}

export interface ToolAnnotations {
  title: string
  readOnlyHint: boolean
  destructiveHint: boolean
  idempotentHint: boolean
  openWorldHint: boolean
}

/** A tool as tools/list gives it. */
export interface ToolInfo {
  name: string
  title: string
  description: string
  inputSchema: ObjectSchema
  annotations: ToolAnnotations
}

/** What a screen action asks of the phone (agent.act's fields, or a do_steps step), and what to tell the agent once done. */
export interface Plan {
  params: Record<string, unknown>
  said: string
  /** What was done, worded from the phone's reply (the app that took an intent); [said] when absent. */
  done?: (reply: Record<string, unknown>) => string
  /** Phone steps that go first, such as a tap on the field to type into on a phone that can't find it by its words. */
  pre?: Record<string, unknown>[]
  /** The text field typed into, as the last screen showed it, when known. */
  field?: ScreenNode
  /**
   * Work after the step that a do_steps batch can't carry: saving a note, clearing a calculator's old sum.
   * It gets the step's line and gives the line to show, with the screen it left; do_steps ends a batch at such a step.
   * [batch] is true in do_steps, where only the last screen goes back: the line then carries the step's answer itself.
   */
  follow?: (line: string, shown: AgentScreen | null, batch: boolean) => Promise<{ line: string; screen: AgentScreen }>
  /** A do_steps step the desktop does itself, with no phone step (read the screen's words, the clipboard, the status): its line. */
  local?: () => Promise<string>
  /** A local step that gave the screen's words: a do_steps call that ends on it sends no screen after. */
  reads?: boolean
}

/** What the tools remember for one agent between calls. */
export interface AgentState {
  /** The phone this agent uses (phoneId), once picked. */
  phoneId?: string
  /** The last agent.start, on which connection, and its answer. */
  started?: { session: object; at: number; info: StartInfo }
  /** The snapshot element numbers refer to, and its elements. */
  snap?: number
  nodes?: Map<number, ScreenNode>
  /** The elements of the screen read before that one, so a number from it is found again by its words. */
  prev?: Map<number, ScreenNode>
  /** That screen's snapshot number, sent with its words to a phone that finds the element again itself. */
  prevSnap?: number
  /** The screen's size as last read, in pixels. */
  size?: { w: number; h: number }
  /** Whether the keyboard was open on the screen last read. */
  keyboard?: boolean
  /** What the elements said, to notice a scroll that changed nothing. */
  look?: string
  /** The lines of the screen the agent last got whole or as changes, for telling it only what changed next. */
  seen?: { pkg: string; lines: Map<number, string> }
  /** The last screenshot: its size and how many screen pixels one of its pixels is. */
  shot?: { w: number; h: number; scale: number }
  apps?: { session: object; at: number; list: PhoneApp[] }
  /** When recent texts and replies went out, for a burst check. */
  sends?: number[]
  /** The wait_for under way: what it waits for and since when, so calling it again carries on. */
  waiting?: { key: string; since: number }
  /** This agent's background run: the phone's hidden display its calls act on (open_app with background true). */
  hidden?: { display: number }
}

export interface ToolDeps {
  /** Every paired phone. */
  phones?: () => PhonePort[]
  /** One phone, where there is only ever one (tests). */
  phone?: () => PhonePort | null
  /** This computer's name, as the phone lists it under Settings > Computers. */
  computerName: () => string
  now?: () => number
  sleep?: (ms: number) => Promise<void>
  /** Where the phone's timings go, for Copy stats. */
  timings?: AgentTimes
  /** Dev Mode's test runs; without it dev_start says runs can't be saved. */
  runs?: DevRuns
  /** adb over the cable, for Dev Mode (tests pass a fake). */
  adb?: DevDeps['adb']
}

/** A tool call that can't go on; its message goes to the agent as the tool's error. [failure] is the phone's own, when it said no. */
export class ToolFail extends Error {
  constructor(
    message: string,
    readonly failure?: PhoneFailure,
  ) {
    super(message)
  }
}

/** A screen with no elements is read again this many times, this long apart. */
const EMPTY_READS = 2
const EMPTY_WAIT_MS = 300
/** How long open_link without an intent, and a route, are watched for the page they open. */
export const LINK_WAIT_MS = 3_000
export const ROUTE_WAIT_MS = 5_000
const LOOK_STEP_MS = 400
/** How long dismiss_notification gives the phone to clear one before it checks. */
const DISMISS_WAIT_MS = 300
/** A route's distance, as Maps shows it. */
/** The words of a calculator's button that clears its sum. */
const CLEAR = /^(c|ac|clr|clear|all clear|clear all|clear everything)$/i
/** How long create_note waits for a notes app to load and keep the note. */
export const NOTE_WAIT_MS = 10_000
/** A notes app still loading or saving. */
const NOTE_BUSY = /^(loading|creating|saving)(…|\.\.\.)?$/i
/** A notes app's control that keeps the note. */
const NOTE_SAVE = /^(done|save|save note|create|create page|add|add note|✓)$/i
/** The note's own title and lines, lowercased, so its words are never taken for the app's "Loading". */
const noteLines = (title: string, text: string) =>
  new Set([title, ...text.split('\n')].map((line) => line.trim().toLowerCase()).filter(Boolean))
const DISTANCE = /\d[\d,.]*\s?(km|mi)\b/i
/** A trip time, as Maps writes it: "32 min", "1 hr 5 min", "2 h". */
const TRIP_TIME = /\d+\s?(min|mins|hr|hrs|h)\b/i
/** How long set_timer looks for its countdown running, pressing Start once if Clock only showed its picker. */
export const TIMER_WAIT_MS = 2_500
/** A countdown is the timer just set when its time left is at most this many seconds under the length asked (the check's own wait included), a quarter of a short one and never under TIMER_MATCH_MIN_S... */
const TIMER_MATCH_S = 30
const TIMER_MATCH_MIN_S = 10
/** ...or this many over (clocks rounding up). */
const TIMER_SLACK_S = 5
/** How long search_in_app looks for its query on screen, before and after searching in the app itself. */
export const SEARCH_WAIT_MS = 2_000
/** How long web_search waits for its results to load and hold still. */
export const RESULTS_WAIT_MS = 5_000
/** Fewest elements with words on a results page that count as loaded: a page still loading shows little past the address bar. */
const RESULTS_MIN = 8
/** Most characters of a step's answer that do_steps carries in its line. */
const ANSWER_MAX = 1_200
const START_BUTTON = /^(start|start timer|resume)$/i
const PAUSE_BUTTON = /^(pause|pause timer)$/i
const RESET_BUTTON = /^(reset|reset timer|delete|delete timer)$/i
const SEARCH_BUTTON = /^(search|search youtube|search \w+)$/i
/** Apps in front that say nothing about a note app's own screen: the shade, keyboards, the chooser, CalmOS's own overlays. */
const NOT_AN_APP = /^(com\.android\.systemui|android|com\.android\.intentresolver|com\.vkpdeveloper\.ftw)$|inputmethod|keyboard|\.ime$/i

/** agent.start is sent again after this long, or on a new connection. */
export const START_EVERY_MS = 60_000
const APPS_FRESH_MS = 120_000
/** How soon wait reads the screen again on a phone that can't wait itself; each gap is longer, up to [WAIT_STEP_MAX_MS]. */
export const WAIT_STEP_MS = 400
export const WAIT_STEP_MAX_MS = 1500
/** One wait_for call returns within this, under the time MCP clients give a tool; the agent calls again to keep waiting. */
export const WAIT_CALL_MS = 50_000
/** One agent.wait on the phone (AgentWait.MAX_MS). */
const WAIT_PHONE_MS = 25_000
/** The phone's answer when nothing was handed to the person (AgentWait.NOTHING_HANDED). */
const NOTHING_HANDED = 'Nothing was handed to the person'
const UNTIL = ['person', 'installed', 'removed', 'open', 'text', 'gone', 'unlocked'] as const

const quoted = (text: string) => JSON.stringify(text)
const short = (text: string, max: number) => {
  const chars = [...text.replace(/\s+/g, ' ').trim()]
  return chars.length > max ? `${chars.slice(0, max - 1).join('')}…` : chars.join('')
}
const curly = (text: string) => `“${text}”`

function ago(time: number, now: number): string {
  const minutes = Math.round((now - time) / 60_000)
  if (minutes < 1) return 'just now'
  if (minutes < 60) return `${minutes} min ago`
  const hours = Math.round(minutes / 60)
  if (hours < 24) return `${hours} h ago`
  const days = Math.round(hours / 24)
  return days === 1 ? 'yesterday' : `${days} days ago`
}

/** A time as this computer's clock shows it: 2026-12-13 14:05. */
function when(time: number): string {
  const d = new Date(time)
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

/** 42 s, 3 min 5 s. */
function seconds(ms: number): string {
  const total = Math.max(0, Math.round(ms / 1000))
  if (total < 60) return `${total} s`
  const rest = total % 60
  return `${Math.floor(total / 60)} min${rest ? ` ${rest} s` : ''}`
}

/** What a wait_for waits for, in a few words. */
function waitWhat(until: string, app: string, text: string | null): string {
  switch (until) {
    case 'person':
      return 'the person to do their step'
    case 'installed':
      return app ? `${app} to be installed` : 'an app to be installed'
    case 'removed':
      return app ? `${app} to be removed` : 'an app to be removed'
    case 'open':
      return `${app} to be open`
    case 'text':
      return `${quoted(text ?? '')} on screen`
    case 'gone':
      return `${quoted(text ?? '')} to leave the screen`
    default:
      return 'the phone to be unlocked'
  }
}

/** 5 min, 1 h 30 min, 1 min 30 s. */
function duration(total: number): string {
  const h = Math.floor(total / 3600)
  const m = Math.floor((total % 3600) / 60)
  const sec = total % 60
  return [h ? `${h} h` : '', m ? `${m} min` : '', sec ? `${sec} s` : ''].filter(Boolean).join(' ')
}

const UNIT_SECONDS: Record<string, number> = { h: 3600, hr: 3600, hrs: 3600, hour: 3600, hours: 3600, m: 60, min: 60, mins: 60, minute: 60, minutes: 60, s: 1, sec: 1, secs: 1, second: 1, seconds: 1 }

/**
 * A countdown's time left as a clock app words it on screen: "14 min 58 s",
 * "29 s", "1 hr 5 min", "00h 05m 00s", "00:14:58" or "14:58" (minutes and
 * seconds). Null for any other words, such as "Rings at 16:10".
 */
export function countdownSeconds(words: string): number | null {
  const w = words.trim().toLowerCase()
  if (!w || w.length > 40) return null
  const clock = /^(?:(\d{1,2}):)?(\d{1,2}):(\d{2})$/.exec(w)
  if (clock) return Number(clock[1] ?? 0) * 3600 + Number(clock[2]) * 60 + Number(clock[3])
  const unit = /(\d{1,5})\s*([a-z]+)/g
  let total = 0
  let any = false
  let rest = w
  for (const m of w.matchAll(unit)) {
    const each = UNIT_SECONDS[m[2]!]
    if (each === undefined) return null
    total += Number(m[1]) * each
    any = true
    rest = rest.replace(m[0], '')
  }
  return any && /^[\s,]*(and[\s,]*)*$/.test(rest) ? total : null
}

/** set_volume's answer: the level and range, and for a step that changed nothing, why (a phone from before "was" can't say). */
export function volumeLine(step: number, data: Record<string, unknown>): string {
  const line = `Volume ${n(data.level)} (from ${n(data.min)} to ${n(data.max)})`
  if (!step || typeof data.was !== 'number' || n(data.level) !== data.was) return `${line}.`
  if (step > 0 && n(data.level) >= n(data.max)) return `${line}: already at the top.`
  if (step < 0 && n(data.level) <= n(data.min)) return `${line}: already at the bottom.`
  throw new ToolFail(`${line}: the phone kept it where it was. Try a level instead.`)
}

/**
 * call's answer, from call.dial's reply: `placed` once the call started (or
 * not), `sim` the SIM it went from. A phone from before them replies with
 * neither, so it can only be said that it was asked.
 */
export function callResult(number: string, asked: string, reply: Record<string, unknown>): string {
  const sim = reply.sim && typeof reply.sim === 'object' ? (reply.sim as Record<string, unknown>) : null
  const from = sim ? ` from SIM ${n(sim.slot)}${s(sim.label) && s(sim.label) !== `SIM ${n(sim.slot)}` ? ` (${s(sim.label)})` : ''}` : ''
  if (reply.placed === true) return `Calling ${number}${from}: the call has started.`
  if (reply.placed === false) throw new ToolFail(`Asked the phone to call ${number}${from}, but no call started within 4 s. Read the screen: it may be asking something, such as which SIM to use.`)
  if (asked && !Array.isArray(reply.sims)) return `Asked the phone to call ${number}. CalmOS on the phone is too old to pick a SIM, so it may be asking which one on screen: read the screen.`
  return `Asked the phone to call ${number}${from}. It can't say whether the call started: read the screen to check.`
}

/** The countdown's time left on a clock's screen: the first element whose own words are a duration; null when none shows. */
function shownCountdown(screen: AgentScreen): number | null {
  for (const node of screen.nodes) {
    for (const words of [node.text, node.desc]) {
      const left = words ? countdownSeconds(words) : null
      if (left !== null) return left
    }
  }
  return null
}

/** A timer's number wheels, left to right. */
const timerWheels = (screen: AgentScreen) => screen.nodes.filter((n) => n.pick && !n.dis).sort((a, b) => a.b[0] - b.b[0])

/** Whether a countdown with [left] seconds left is a timer of [total] just started: a little under it, or a little over (clocks round up). */
export const timerFits = (left: number, total: number) =>
  left <= total + TIMER_SLACK_S && left >= total - Math.min(TIMER_MATCH_S, Math.max(TIMER_MATCH_MIN_S, Math.ceil(total / 4)))

function bytes(n: number): string {
  if (n < 1024) return `${n} B`
  const units = ['KB', 'MB', 'GB', 'TB']
  let value = n / 1024
  let unit = 0
  while (value >= 1024 && unit < units.length - 1) {
    value /= 1024
    unit++
  }
  return `${value >= 10 ? Math.round(value) : value.toFixed(1)} ${units[unit]}`
}

const list = (value: unknown): Record<string, unknown>[] => (Array.isArray(value) ? value.filter((v): v is Record<string, unknown> => typeof v === 'object' && v !== null) : [])
const s = (value: unknown): string => (typeof value === 'string' ? value : typeof value === 'number' ? String(value) : '')
const n = (value: unknown): number => (typeof value === 'number' && Number.isFinite(value) ? value : 0)

// ---- what each feature needs on the phone ---------------------------------

interface Need {
  what: string
  /** The switch under Settings > Computers > (this computer). */
  setting: string
  fullOnly?: boolean
  /** A switch elsewhere that it needs too. */
  also?: string
}

const NEEDS: Record<string, Need> = {
  notifications: { what: 'Notifications', setting: 'Notifications' },
  sms: { what: 'Text messages', setting: 'Text messages', fullOnly: true },
  calls: { what: 'Calls and contacts', setting: 'Calls and contacts' },
  calllog: { what: 'Call history', setting: 'Calls and contacts', fullOnly: true, also: 'Settings > Computers > Call history' },
  phonefiles: { what: 'Phone files', setting: 'Phone files', fullOnly: true },
  filesSearch: { what: 'Searching phone files', setting: 'Phone files', fullOnly: true },
  photos: { what: 'Photos and videos', setting: 'Photos and videos' },
  media: { what: 'Music control', setting: 'Music' },
  device: { what: 'Battery, ringer and Do not disturb', setting: 'Battery, ringer, volume and Find my phone' },
  launcher: { what: 'Volume control', setting: 'Open apps' },
  apps: { what: 'The app list', setting: 'Open apps' },
  clipboard: { what: 'The clipboard', setting: 'Clipboard' },
  links: { what: 'Opening links', setting: 'Send files and links' },
  agentInstall: { what: 'App installs from agents', setting: 'AI agents', fullOnly: true },
  agentWait: { what: 'Waiting on the phone', setting: 'AI agents', fullOnly: true },
  agentHandoff: { what: 'Handing steps to the person', setting: 'AI agents', fullOnly: true },
  dev: { what: 'Dev Mode', setting: 'AI agents', fullOnly: true, also: 'Settings > Labs > Dev Mode' },
  screenWake: { what: 'The Unlock button', setting: 'Phone screen' },
}

export function missingFeature(feature: string, computer: string): string {
  const need = NEEDS[feature]
  if (!need) return `The phone doesn't offer ${feature} to this computer.`
  const verb = need.what.endsWith('s') && !need.what.startsWith('The') && !need.what.startsWith('Searching') ? 'are' : 'is'
  const also = need.also ? ` and ${need.also}` : ''
  const full = need.fullOnly ? " If it isn't listed there, it needs the full build of CalmOS on the phone." : ''
  return `${need.what} ${verb} off for this computer. On the phone, turn on Settings > Computers > ${computer} > ${need.setting}${also}.${full}`
}

export function agentsOff(phoneName: string, computer: string): string {
  return `Agents can't use ${phoneName} yet. On the phone, turn on Settings > Computers > ${computer} > AI agents. If that switch isn't there, this phone's CalmOS build can't be controlled by agents: install the full build from the releases page.`
}

// ---- schemas ----------------------------------------------------------------

const P = {
  element: { type: 'integer', minimum: 0, description: 'Element number from the latest screen. Best target.' },
  text: { type: 'string', minLength: 1, maxLength: 300, description: 'Its words, desc or id, in place of a number.' },
  x: { type: 'number', minimum: 0, description: 'Screen pixels, from a box= or a screenshot.' },
  y: { type: 'number', minimum: 0, description: 'Screen pixels.' },
  coords: { type: 'string', enum: ['screen', 'screenshot'], default: 'screen', description: 'Use "screenshot" when x,y come from the last screenshot.' },
  settle: { type: 'boolean', default: true, description: 'Return the settled screen (default true).' },
} satisfies Record<string, PropSchema>

const schema = (properties: Record<string, PropSchema>, required: string[] = []): ObjectSchema => ({ type: 'object', properties, ...(required.length ? { required } : {}), additionalProperties: false })

const targetProps = { element: P.element, text: P.text, x: P.x, y: P.y, coords: P.coords, settle: P.settle }

const DIRECTIONS = ['down', 'up', 'left', 'right'] as const

/** The tools do_steps can run, each with its own arguments. */
export const STEP_TOOLS = [
  'tap',
  'type_text',
  'scroll',
  'swipe',
  'press_key',
  'navigate',
  'open_app',
  'wait',
  'set_value',
  'open_link',
  'set_timer',
  'set_alarm',
  'web_search',
  'search_in_app',
  'directions',
  'create_note',
  'open_settings',
  'read_screen',
  'set_clipboard',
  'phone_status',
  'run_app_action',
] as const
type StepTool = (typeof STEP_TOOLS)[number]
/** Most steps in one do_steps call; a phone without agentDo takes [OLD_MAX_STEPS] in one agent.batch, so the desktop sends them in several. */
export const MAX_STEPS = 20
export const OLD_MAX_STEPS = 10

/** The phone feature for intents, set_value and acts that don't misread the request number (protocol.md, sections 0 and 1). */
export const AGENT_DO = 'agentDo'

/** The act a phone lists when it takes agent.actions and the app_action action (AgentAppActions.kt). */
export const APP_ACTIONS = 'appActions'
/** Most apps app_actions asks about at once; the phone takes no more. */
export const MAX_ACTION_APPS = 5

/** A follow check's line when the result held ("Started a timer; checked: ..."): the pointer pops a check. */
const CHECKED = /; checked: /

/** The act a phone lists when it takes agent.pointer_test, and the motions it plays (AgentPointerTestRules.kt). */
export const POINTER_TEST = 'pointer_test'
export const POINTER_MOTIONS = ['travel', 'tap', 'long_press', 'swipe', 'scroll', 'zigzag', 'slider', 'type', 'pinch', 'wait', 'read', 'miss', 'done', 'shortcut', 'carry', 'nav', 'screenshot', 'your_turn', 'yield', 'park', 'colors']

/** The act a phone lists when its pointer takes agent.draw (AgentMarks.kt). */
export const DRAW = 'draw'
/** The act a phone lists when its pointer also draws the marks [MARK_PLACES] calls newer. */
export const DRAW2 = 'draw2'
/** The act a phone lists when its drawings clear by themselves after agent.draw's clear_ms (AgentPointerRules.DRAW_CLEARS). */
export const DRAW_CLEARS = 'drawClears'
/** How many seconds a drawing stays when draw_on_screen doesn't say (AgentPointerRules.CLEAR_AFTER_MS). */
export const DRAW_CLEAR_S = 15
/** Most marks in one draw_on_screen; the phone takes no more (AgentMarks.MAX). */
export const MAX_MARKS = 12
const MARK_KINDS = ['circle', 'box', 'highlight', 'underline', 'strike', 'spotlight', 'arrow', 'line', 'path', 'badge', 'tick', 'cross', 'text'] as const
type MarkKind = (typeof MARK_KINDS)[number]
const MARK_COLORS = ['red', 'orange', 'yellow', 'green', 'blue', 'purple', 'pink', 'white', 'black']
/** Most characters on a badge (AgentMarks.MAX_BADGE). */
const MAX_BADGE = 3
/**
 * What places each kind of mark: all of [fields], or an element where
 * [element] says so; words, a tick and a cross ([optional]) may have neither
 * and go in the middle. A [newer] kind needs a phone that lists [DRAW2].
 */
const MARK_PLACES: Record<MarkKind, { fields: string[]; element: boolean; optional?: boolean; newer?: boolean }> = {
  circle: { fields: ['x', 'y', 'r'], element: true },
  box: { fields: ['x', 'y', 'w', 'h'], element: true },
  highlight: { fields: ['x', 'y', 'w', 'h'], element: true },
  underline: { fields: ['x', 'y', 'w', 'h'], element: true, newer: true },
  strike: { fields: ['x', 'y', 'w', 'h'], element: true, newer: true },
  spotlight: { fields: ['x', 'y', 'w', 'h'], element: true, newer: true },
  arrow: { fields: ['x1', 'y1', 'x2', 'y2'], element: true },
  line: { fields: ['x1', 'y1', 'x2', 'y2'], element: false },
  path: { fields: ['points'], element: false },
  badge: { fields: ['x', 'y'], element: true, newer: true },
  tick: { fields: ['x', 'y'], element: true, optional: true, newer: true },
  cross: { fields: ['x', 'y'], element: true, optional: true, newer: true },
  text: { fields: ['x', 'y'], element: true, optional: true },
}
/** The kinds every phone that lists [DRAW] takes. */
const FIRST_MARKS = MARK_KINDS.filter((kind) => !MARK_PLACES[kind].newer)

const PX: ScalarSchema = { type: 'number', minimum: 0 }

/** One draw_on_screen mark. */
const MARK = schema(
  {
    kind: { type: 'string', enum: MARK_KINDS },
    element: { type: 'integer', minimum: 0 },
    x: PX, y: PX, w: PX, h: PX, r: PX, x1: PX, y1: PX, x2: PX, y2: PX,
    points: { type: 'array', minItems: 2, maxItems: 200, items: { type: 'array', minItems: 2, maxItems: 2, items: PX }, description: '[[x, y], ...]' },
    text: { type: 'string', minLength: 1, maxLength: 200 },
    size: { type: 'number', minimum: 12, maximum: 160, description: 'Text size, or badge or stamp width, in dp.' },
    color: { type: 'string', minLength: 1, maxLength: 20, description: `${MARK_COLORS.join(', ')} or #RRGGBB.` },
    width: { type: 'number', minimum: 1, maximum: 24, description: 'Line width in dp.' },
    id: { type: 'string', minLength: 1, maxLength: 40 },
  },
  ['kind'],
)

/** Settings pages open_settings opens, and their names on the phone. */
const SETTINGS_PAGES: Record<string, string> = {
  about: 'About phone',
  wifi: 'Wi-Fi',
  bluetooth: 'Bluetooth',
  display: 'Display',
  sound: 'Sound',
  battery: 'Battery',
  storage: 'Storage',
  date: 'Date and time',
  language: 'Languages',
  apps: 'Apps',
  main: 'Settings',
}

/** Other names agents give a Settings page. */
const PAGE_ALIASES: Record<string, string> = {
  about_phone: 'about',
  device: 'about',
  version: 'about',
  android_version: 'about',
  software: 'about',
  wi_fi: 'wifi',
  network: 'wifi',
  internet: 'wifi',
  date_time: 'date',
  time: 'date',
  languages: 'language',
  applications: 'apps',
  home: 'main',
  settings: 'main',
}

/** Argument names agents reach for, by tool ('*' for any), and the name the tool takes. */
const ALIASES: Record<string, Record<string, string>> = {
  '*': { index: 'element', element_id: 'element', element_index: 'element' },
  open_settings: { section: 'page', screen: 'page', name: 'page', setting: 'page' },
  navigate: { key: 'action', button: 'action', nav: 'action' },
  open_app: { name: 'app', package: 'app', pkg: 'app', package_name: 'app', app_name: 'app' },
  swipe: { duration: 'duration_ms', ms: 'duration_ms', dir: 'direction' },
  scroll: { dir: 'direction' },
  wait: { until: 'until_text', text: 'until_text', timeout_ms: 'ms', duration_ms: 'ms' },
  set_value: { to: 'value' },
  type_text: { value: 'text', field: 'into' },
  tap: { long_press: 'long' },
  open_link: { link: 'url' },
  app_actions: { app: 'apps', package: 'apps', packages: 'apps', pkg: 'apps', pkgs: 'apps', filter: 'query' },
  run_app_action: { action: 'id', action_id: 'id', args: 'params', arguments: 'params', values: 'params', package: 'app', pkg: 'app' },
}

/** Tools agents name in do_steps that are another tool, with the arguments that make them so. */
const STEP_ALIASES: Record<string, [StepTool, Record<string, unknown>]> = {
  long_press: ['tap', { long: true }],
  click: ['tap', {}],
  type: ['type_text', {}],
  key: ['press_key', {}],
  back: ['navigate', { action: 'back' }],
  home: ['navigate', { action: 'home' }],
}

/**
 * The arguments with the names agents often use in place of a tool's own
 * renamed (camelCase, section for page, index for element), before they are
 * checked. A name the tool takes is never changed, and an alias doesn't
 * replace an argument given under its own name.
 */
export function fixArgs(name: string, raw: unknown): unknown {
  const tool = BY_NAME.get(name)
  if (!tool || typeof raw !== 'object' || raw === null || Array.isArray(raw)) return raw
  const steps = (raw as Record<string, unknown>).steps
  if (name === 'do_steps' && Array.isArray(steps)) {
    // A step named as another tool (long_press, back) becomes that tool, with the arguments that make it so.
    const named = steps.map((step) => {
      const alias = typeof step === 'object' && step !== null && typeof step.tool === 'string' ? STEP_ALIASES[step.tool] : undefined
      return alias ? { ...alias[1], ...step, tool: alias[0] } : step
    })
    return { ...raw, steps: named }
  }
  const props = tool.inputSchema.properties
  const out: Record<string, unknown> = {}
  const renamed: [string, unknown][] = []
  for (const [key, value] of Object.entries(raw as Record<string, unknown>)) {
    if (Object.hasOwn(props, key)) {
      out[key] = value
      continue
    }
    const snake = key.replace(/([a-z0-9])([A-Z])/g, '$1_$2').toLowerCase()
    const to = Object.hasOwn(props, snake) ? snake : (ALIASES[name]?.[snake] ?? ALIASES['*'][snake])
    if (to && Object.hasOwn(props, to)) renamed.push([to, value])
    else out[key] = value
  }
  for (const [to, value] of renamed) if (out[to] === undefined) out[to] = value
  if (typeof out.direction === 'string') out.direction = out.direction.trim().toLowerCase()
  if (name === 'app_actions' && Array.isArray(out.apps)) out.apps = out.apps.map((a) => s(a)).join(', ')
  if (name === 'open_settings' && typeof out.page === 'string') {
    const page = out.page.trim().toLowerCase().replace(/[\s-]+/g, '_')
    out.page = Object.hasOwn(SETTINGS_PAGES, page) ? page : (PAGE_ALIASES[page] ?? out.page)
  }
  if (name === 'wait') {
    // Seconds come in as seconds or secs; a wait past the phone's limit waits as long as it can rather than failing.
    for (const key of SECONDS) {
      const value = out[key]
      if (typeof value !== 'number') continue
      delete out[key]
      if (out.ms === undefined) out.ms = Math.round(value * 1000)
    }
    if (typeof out.ms === 'number' && Number.isFinite(out.ms)) out.ms = Math.min(Math.max(Math.round(out.ms), 100), MAX_WAIT_MS)
  }
  return out
}

/** Names agents give wait's length in seconds. */
const SECONDS = ['seconds', 'secs', 'sec', 's', 'timeout_s', 'duration_s', 'timeout_seconds']
/** The longest one wait, on the phone too. */
const MAX_WAIT_MS = 10_000

/** What to do until the phone's CalmOS has [AGENT_DO], by tool. */
const UNTIL_UPDATE: Record<string, string> = {
  set_timer: 'open the Clock app and set it on screen',
  set_alarm: 'open the Clock app and set it on screen',
  web_search: 'open_link with https://www.google.com/search?q=… works',
  search_in_app: 'open the app and use its search box',
  directions: 'open_link with a https://www.google.com/maps/dir/?api=1&… link works',
  create_note: 'open_app the notes app and type the note',
  open_settings: 'open_app Settings',
  set_value: 'tap the control or type into it',
  app_actions: 'open_app the app and use its screens',
  run_app_action: 'open_app the app and use its screens',
  draw_on_screen: 'tell the person in your answer',
}

/** A tool that needs [AGENT_DO] on a phone without it. */
export function needsUpdate(tool: string): string {
  const until = UNTIL_UPDATE[tool]
  return `${tool} needs a newer CalmOS on the phone: ask the person to update it.${until ? ` Until then, ${until}.` : ''}`
}

// ---- the tools --------------------------------------------------------------

interface Tool extends ToolInfo {
  /** The phone feature it needs besides `agent`. */
  needs?: string
  /** Dev Mode's: listed only while a phone offers Dev Mode. */
  dev?: boolean
  /** Runs without a phone (list_phones). */
  local?: (args: Record<string, unknown>, agent: AgentState, phones: PhonePort[]) => string
  run(turn: Turn, args: Record<string, unknown>): Promise<string | ToolResult>
}

type Kind = 'read' | 'act' | 'send'

/** Every phone tool takes it; it only matters with more than one phone. */
const DEVICE: PropSchema = { type: 'string', maxLength: 100, description: 'Phone name, when several are connected.' }

function tool(name: string, title: string, kind: Kind, description: string, inputSchema: ObjectSchema, run: Tool['run'], needs?: string): Tool {
  return {
    name,
    title,
    description,
    inputSchema: { ...inputSchema, properties: { ...inputSchema.properties, device: DEVICE } },
    annotations: { title, readOnlyHint: kind === 'read', destructiveHint: kind === 'send', idempotentHint: kind === 'read', openWorldHint: kind === 'send' },
    run,
    needs,
  }
}

/** Larger than any app an agent is likely to build; the phone refuses more (AgentInstall.MAX_BYTES). */
export const MAX_APK = 1024 ** 3

const TOOLS: Tool[] = [
  {
    name: 'list_phones',
    title: 'List phones',
    description: "The person's Android phones paired with CalmOS on this computer, and which are connected. With several connected, ask the person which to use and pass its name as device.",
    inputSchema: schema({}),
    annotations: { title: 'List phones', readOnlyHint: true, destructiveHint: false, idempotentHint: true, openWorldHint: false },
    run: async () => '',
    local: (_args, state, phones) => {
      if (!phones.length) return 'No phone is paired with CalmOS on this computer. Ask the person to pair one in the CalmOS app.'
      const connected = phones.filter((p) => p.connected).length
      const head = `${phones.length} phone${phones.length === 1 ? '' : 's'}, ${connected} connected:`
      return [head, ...phones.map((p) => phoneLine(p, phoneId(p) === state.phoneId))].join('\n')
    },
  },
  // Screen loop.
  tool(
    'read_screen',
    'Read the phone screen',
    'read',
    'The phone screen now, one element per line: [number] Kind "text" desc= hint= and flags; a tappable row lists its words joined by " · "; value= and picker mean set_value. Actions return the new screen: never read again after one. text_only: just the words, far smaller, to check what a screen says.',
    schema({
      all: { type: 'boolean', default: false, description: 'Include empty layout containers.' },
      text_only: { type: 'boolean', description: 'Default false; true in do_steps.' },
    }),
    async (turn, args) => (args.text_only === true ? turn.readText() : renderScreen(await turn.readScreen(args.all === true), args.all === true)),
  ),
  tool(
    'tap',
    'Tap',
    'act',
    'Taps element (its number), text (its words; in do_steps, for what an earlier step brings up), or x and y; long: true presses and holds.',
    schema({ ...targetProps, long: { type: 'boolean', default: false, description: 'Press and hold.' } }),
    (turn, args) => turn.touch(args),
  ),
  tool(
    'type_text',
    'Type text',
    'act',
    "Types into element, or into (a field's words or hint), else the focused field. Replaces its text unless replace is false; empty text clears it. submit presses the keyboard's action key (a browser's address bar opens the page). Card numbers, PINs and passwords are the person's to type.",
    schema(
      {
        text: { type: 'string', maxLength: 4000 },
        element: P.element,
        into: { type: 'string', minLength: 1, maxLength: 300 },
        replace: { type: 'boolean', default: true },
        submit: { type: 'boolean', default: false },
        settle: P.settle,
      },
      ['text'],
    ),
    (turn, args) => turn.type(args),
  ),
  tool(
    'scroll',
    'Scroll',
    'act',
    'Scrolls the main list, or the one holding element or text. down shows what is further down. "Nothing changed" means the end.',
    schema(
      {
        direction: { type: 'string', enum: DIRECTIONS },
        element: P.element,
        text: P.text,
        amount: { type: 'string', enum: ['page', 'half'], default: 'page' },
        settle: P.settle,
      },
      ['direction'],
    ),
    (turn, args) => turn.scroll(args),
  ),
  tool(
    'swipe',
    'Swipe',
    'act',
    "Drags one finger: direction (the way the finger moves, across the middle of the screen or of element), or x1,y1 to x2,y2 in screen pixels; over duration_ms (default 300). For carousels, refresh, games; wheels, pickers and sliders: set_value. zoom pinches instead.",
    schema(
      {
        direction: { type: 'string', enum: DIRECTIONS },
        zoom: { type: 'string', enum: ['in', 'out'] },
        element: P.element,
        x1: { type: 'number', minimum: 0 },
        y1: { type: 'number', minimum: 0 },
        x2: { type: 'number', minimum: 0 },
        y2: { type: 'number', minimum: 0 },
        duration_ms: { type: 'integer', minimum: 50, maximum: 5000, default: 300 },
        coords: P.coords,
        settle: P.settle,
      },
    ),
    (turn, args) => turn.swipe(args),
  ),
  tool(
    'press_key',
    'Press a key',
    'act',
    'Presses a key in the focused field.',
    schema(
      { key: { type: 'string', enum: ['enter', 'backspace', 'delete', 'tab', 'left', 'right', 'up', 'down', 'home', 'end', 'select_all', 'copy', 'cut'] }, settle: P.settle },
      ['key'],
    ),
    (turn, args) => turn.pressKey(args),
  ),
  tool(
    'navigate',
    'Back, home and more',
    'act',
    'Presses back, home, recents, or opens notifications or quick_settings.',
    schema({ action: { type: 'string', enum: ['back', 'home', 'recents', 'notifications', 'quick_settings'] }, settle: P.settle }, ['action']),
    (turn, args) => turn.act(turn.planNav(args), args),
  ),
  tool(
    'open_app',
    'Open an app',
    'act',
    'Opens an app by name, package or kind ("notes", "browser", "calculator") and returns its screen. Apps reopen where they were left (an old sum, search or page): fresh: true starts at its first screen, and type_text types over old text. background: true only if the person asked for it in the background; your calls then act on a hidden display until background end.',
    schema({ app: { type: 'string', minLength: 1, maxLength: 200 }, fresh: { type: 'boolean', default: false }, background: { type: 'boolean', description: 'true: a hidden display; false: their screen.' }, settle: P.settle }, ['app']),
    (turn, args) => turn.openApp(s(args.app), args.settle !== false, args.fresh === true, typeof args.background === 'boolean' ? args.background : undefined),
  ),
  tool(
    'background',
    'Background run',
    'act',
    'Your background run: status, show (its app onto the person\'s screen, for their step) or end.',
    schema({ action: { type: 'string', enum: ['status', 'show', 'end'] } }, ['action']),
    (turn, args) => turn.background(s(args.action)),
  ),
  tool(
    'wait',
    'Wait',
    'read',
    'Waits up to ms, or until until_text shows, then returns the screen.',
    schema({
      ms: { type: 'integer', minimum: 100, maximum: MAX_WAIT_MS, default: 1000 },
      until_text: { type: 'string', minLength: 1, maxLength: 300 },
    }),
    (turn, args) => turn.wait(typeof args.ms === 'number' ? args.ms : 1000, typeof args.until_text === 'string' ? args.until_text : null),
  ),
  tool(
    'do_steps',
    'Do several steps',
    'act',
    `Runs up to ${MAX_STEPS} steps in one call, each settled before the next; returns a line per step, each with its answer (route, results, read_screen's words), then the final screen; stops at the first that fails. Put a whole flow in one call, finding later targets by their words: [{tool: "open_settings", page: "about"}, {tool: "read_screen"}].`,
    schema(
      {
        steps: {
          type: 'array',
          minItems: 1,
          maxItems: MAX_STEPS,
          description: "Each is {tool, ...that tool's own arguments}. Numbers are from the screen you last got.",
          items: { type: 'object', properties: { tool: { type: 'string', enum: STEP_TOOLS } }, required: ['tool'], additionalProperties: true },
        },
      },
      ['steps'],
    ),
    (turn, args) => turn.steps(args.steps as Record<string, unknown>[]),
  ),
  tool(
    'wait_for',
    'Wait for the person or the phone',
    'read',
    'Waits on the phone, without reading the screen, until: "person" = the step handed to the person ended (says if done, cancelled or the screen changed); "installed"/"removed" = an app (by app, or any); "open" = app is in front; "text"/"gone" = text shows or leaves; "unlocked". Returns one line. On "Still waiting", call again with the same arguments.',
    schema(
      {
        until: { type: 'string', enum: [...UNTIL] },
        app: { type: 'string', minLength: 1, maxLength: 200, description: 'App name or package, for installed, removed and open.' },
        text: { type: 'string', minLength: 1, maxLength: 300, description: 'For text and gone.' },
        timeout_s: { type: 'integer', minimum: 5, maximum: 1800, default: 300, description: 'Give up after this long in all.' },
      },
      ['until'],
    ),
    (turn, args) => turn.waitFor(s(args.until), typeof args.app === 'string' ? args.app : null, typeof args.text === 'string' ? args.text : null, typeof args.timeout_s === 'number' ? args.timeout_s : 300),
    'agentWait',
  ),
  tool(
    'hand_off',
    'Hand a step to the person',
    'act',
    'Hands the person a step only they can do, such as typing a code sent to them by text or email, signing in, or a CAPTCHA. The phone shows your reason with Done and Cancel. Then call wait_for with until "person".',
    schema(
      {
        reason: { type: 'string', minLength: 1, maxLength: 160, description: 'What they should do, as a short instruction: "Type the code we just texted you".' },
        done_when_gone: { type: 'string', minLength: 1, maxLength: 160, description: 'Words on screen that go away once it is done, if any.' },
      },
      ['reason'],
    ),
    (turn, args) => turn.handOff(s(args.reason), typeof args.done_when_gone === 'string' ? args.done_when_gone : null),
    'agentHandoff',
  ),
  tool(
    'find',
    'Find on screen',
    'read',
    'Only the elements on screen that hold these words, best first.',
    schema({ text: { type: 'string', minLength: 1, maxLength: 300 } }, ['text']),
    (turn, args) => turn.find(s(args.text)),
  ),
  tool(
    'screenshot',
    'Screenshot',
    'read',
    'JPEG of the screen. Slow: only for pictures, maps, games or canvases read_screen can’t show, never to read text, numbers or pickers. Tap it with coords "screenshot".',
    schema({ max_size: { type: 'integer', minimum: 320, maximum: 2400, default: 1024, description: 'Longest side; smaller is faster and cheaper.' } }),
    (turn, args) => turn.screenshot(typeof args.max_size === 'number' ? args.max_size : 1024),
  ),


  // Direct tools: one intent on the phone, faster than tapping through screens.
  tool(
    'set_timer',
    'Set a timer',
    'act',
    "Starts a countdown in the phone's Clock app in one call and checks it runs with the length asked. Use it instead of the Clock app's number wheels.",
    schema({
      hours: { type: 'integer', minimum: 0, maximum: 24 },
      minutes: { type: 'integer', minimum: 0, maximum: 1440 },
      seconds: { type: 'integer', minimum: 0, maximum: 86400 },
      label: { type: 'string', maxLength: 100 },
      show: { type: 'boolean', default: true },
    }),
    (turn, args) => turn.actFollow(turn.planTimer(args), args),
    AGENT_DO,
  ),
  tool(
    'set_alarm',
    'Set an alarm',
    'act',
    "Sets an alarm in the phone's Clock app in one call, at hour:minute (24-hour).",
    schema(
      {
        hour: { type: 'integer', minimum: 0, maximum: 23 },
        minute: { type: 'integer', minimum: 0, maximum: 59 },
        label: { type: 'string', maxLength: 100 },
        show: { type: 'boolean', default: true },
      },
      ['hour', 'minute'],
    ),
    (turn, args) => turn.act(turn.planAlarm(args), args),
    AGENT_DO,
  ),
  tool(
    'web_search',
    'Search the web',
    'act',
    'Fastest way to look something up: opens a Google search for query in the browser and returns once the results have loaded.',
    schema({ query: { type: 'string', minLength: 1, maxLength: 500 }, app: { type: 'string', minLength: 1, maxLength: 200, description: 'Browser, default the phone\'s own.' } }, ['query']),
    async (turn, args) => turn.actFollow(await turn.planSearch(args), args),
    AGENT_DO,
  ),
  tool(
    'search_in_app',
    'Search in an app',
    'act',
    'Searches inside an app in one call (YouTube, Play Store, Maps, or any app with search), checks the query shows and returns the results screen.',
    schema({ app: { type: 'string', minLength: 1, maxLength: 200 }, query: { type: 'string', minLength: 1, maxLength: 500 } }, ['app', 'query']),
    async (turn, args) => turn.actFollow(await turn.planAppSearch(args), args),
    AGENT_DO,
  ),
  tool(
    'directions',
    'Directions',
    'act',
    "Opens a route in Google Maps and returns once distance and time show; from defaults to where the phone is. Use it, not Maps' own screens.",
    schema(
      {
        to: { type: 'string', minLength: 1, maxLength: 300 },
        from: { type: 'string', minLength: 1, maxLength: 300 },
        mode: { type: 'string', enum: ['driving', 'walking', 'transit', 'bicycling'], default: 'driving' },
      },
      ['to'],
    ),
    async (turn, args) => turn.actFollow(await turn.planDirections(args), args),
    AGENT_DO,
  ),
  tool(
    'create_note',
    'Write a note',
    'act',
    'Writes a note in a notes app (app, else the first installed: Keep, OnePlus or Samsung Notes, Notion…) and saves it (taps its Done or Save).',
    schema(
      { text: { type: 'string', minLength: 1, maxLength: 10000 }, title: { type: 'string', maxLength: 100 }, app: { type: 'string', minLength: 1, maxLength: 200 } },
      ['text'],
    ),
    (turn, args) => turn.createNote(args),
    AGENT_DO,
  ),
  tool(
    'open_settings',
    'Open a Settings page',
    'act',
    'Opens a Settings page directly. "about" also says the Android version, patch and model.',
    schema({ page: { type: 'string', enum: Object.keys(SETTINGS_PAGES) } }),
    (turn, args) => turn.act(turn.planSettings(args), args),
    AGENT_DO,
  ),
  tool(
    'set_value',
    'Set a value',
    'act',
    'Sets a number wheel, picker, slider or field (element, or text to find it) to value in one call; never swipe a wheel.',
    schema({ element: P.element, text: P.text, value: { type: 'string', minLength: 1, maxLength: 200, description: 'Such as "5", "30", "PM".' } }, ['value']),
    (turn, args) => turn.setValue(args),
  ),

  tool(
    'app_actions',
    'List app actions',
    'read',
    "Jobs an app starts on in one step, skipping taps: Maps navigation, a WhatsApp chat, a new event or mail, the app's shortcuts. Ask for the apps the task needs, then run_app_action.",
    schema(
      {
        apps: { type: 'string', minLength: 1, maxLength: 500, description: `Up to ${MAX_ACTION_APPS}, comma-separated.` },
        query: { type: 'string', maxLength: 100 },
      },
      ['apps'],
    ),
    (turn, args) => turn.appActions(args),
    AGENT_DO,
  ),
  tool(
    'run_app_action',
    'Run an app action',
    'act',
    'Starts an app_actions action and returns its screen. A chat, text or mail opens typed in, not sent.',
    schema(
      {
        app: { type: 'string', minLength: 1, maxLength: 200 },
        id: { type: 'string', minLength: 1, maxLength: 300 },
        params: { type: 'object', additionalProperties: { type: 'string', maxLength: 5000 }, maxProperties: 10, description: 'Such as {"to": "Home"}.' },
      },
      ['app', 'id'],
    ),
    async (turn, args) => turn.act(await turn.planAppAction(args), args),
    AGENT_DO,
  ),

  // Showing the person something.
  tool(
    'draw_on_screen',
    'Draw on the screen',
    'act',
    "Shows the person something on the phone screen: circle, box, highlight, underline or strike an element, spotlight it (the rest dims), point an arrow at it, number steps with badges, stamp a tick or cross, draw a line or path, or write words such as a sum's answer. Marks clear after clear_after seconds, clear_drawing or your next action; a mark with the same id is redrawn (to make words bigger). Needs Show pointer on in CalmOS Settings > Labs on the phone.",
    schema(
      {
        marks: {
          type: 'array',
          minItems: 1,
          maxItems: MAX_MARKS,
          items: MARK,
          description: 'By kind: circle x, y, r (centre, radius); box, highlight, underline, strike, spotlight x, y, w, h (top left, size); arrow x1, y1 to tip x2, y2; these or element. line x1, y1, x2, y2; path points; badge text (its number) and x, y or element; tick, cross, text: x, y, element or neither (middle). Screen pixels.',
        },
        clear: { type: 'boolean', default: false, description: 'Wipe what is drawn first.' },
        clear_after: { type: 'integer', minimum: 0, maximum: 600, default: DRAW_CLEAR_S, description: '0 keeps them.' },
        coords: P.coords,
      },
      ['marks'],
    ),
    (turn, args) => turn.draw(args),
    AGENT_DO,
  ),
  tool('clear_drawing', 'Clear the drawing', 'act', 'Wipes what draw_on_screen drew.', schema({}), (turn) => turn.clearDrawing(), AGENT_DO),
  tool(
    'test_pointer',
    'Test the pointer',
    'read',
    "Only when the person asks to test or see the pointer's motions, never in other work: plays each on the phone as animation alone, nothing touched.",
    schema(
      {
        motions: {
          type: 'array',
          minItems: 1,
          maxItems: 30,
          items: { type: 'string', maxLength: 30 },
          description: `["all"] or some of: ${POINTER_MOTIONS.join(', ')}.`,
        },
      },
      ['motions'],
    ),
    (turn, args) => turn.testPointer(args),
    AGENT_DO,
  ),

  // The phone as a whole.
  tool('phone_status', 'Phone status', 'read', 'Android version, maker and model, battery, ringer, and which tools work. Use it for the Android version instead of opening Settings.', schema({}), (turn) => turn.status()),
  tool(
    'list_apps',
    'List apps',
    'read',
    'Apps on the phone: name (package).',
    schema({ query: { type: 'string', maxLength: 100, description: 'Filter.' } }),
    async (turn, args) => {
      const apps = await turn.apps(true)
      const want = s(args.query).toLowerCase()
      const shown = want ? apps.filter((a) => a.label.toLowerCase().includes(want) || a.pkg.toLowerCase().includes(want)) : apps
      if (!shown.length) return want ? `No app matches "${s(args.query)}".` : 'No apps.'
      return [`${shown.length} app${shown.length === 1 ? '' : 's'}:`, ...shown.map((a) => `${a.label} (${a.pkg})`)].join('\n')
    },
    'apps',
  ),

  // Notifications.
  tool(
    'list_notifications',
    'List notifications',
    'read',
    'Notifications now, newest first, with key, app, text, reply and buttons.',
    schema({}),
    async (turn) => turn.notificationsText(await turn.notifications()),
    'notifications',
  ),
  tool(
    'open_notification',
    'Open a notification',
    'act',
    'Opens a notification like a tap in the shade.',
    schema({ key: { type: 'string', minLength: 1, description: 'From list_notifications.' } }, ['key']),
    async (turn, args) => {
      await turn.request('notif.open', { key: s(args.key) })
      return 'Opened it on the phone. Call read_screen to see what opened.'
    },
    'notifications',
  ),
  tool(
    'dismiss_notification',
    'Dismiss a notification',
    'act',
    'Clears a notification from the phone.',
    schema({ key: { type: 'string', minLength: 1, description: 'From list_notifications.' } }, ['key']),
    (turn, args) => turn.dismissNotification(s(args.key)),
    'notifications',
  ),
  tool(
    'reply_notification',
    'Reply to a notification',
    'send',
    'Replies from a notification.',
    schema({ key: { type: 'string', minLength: 1, description: 'From list_notifications.' }, text: { type: 'string', minLength: 1, maxLength: 4000 } }, ['key', 'text']),
    async (turn, args) => {
      const notif = await turn.notification(s(args.key))
      if (notif.canReply !== true) throw new ToolFail("That notification doesn't take a reply. Open it with open_notification and reply in its app.")
      turn.checkSecret(s(args.text))
      await turn.countSend()
      await turn.request('notif.reply', { key: s(notif.key), text: s(args.text) })
      return 'Reply sent.'
    },
    'notifications',
  ),
  tool(
    'notification_action',
    'Press a notification button',
    'send',
    'Presses a notification button.',
    schema(
      { key: { type: 'string', minLength: 1, description: 'From list_notifications.' }, action_id: { type: 'string', minLength: 1, description: 'Button id.' } },
      ['key', 'action_id'],
    ),
    async (turn, args) => {
      const notif = await turn.notification(s(args.key))
      const action = list(notif.actions).find((a) => s(a.id) === s(args.action_id))
      if (!action) throw new ToolFail(`That notification has no button "${s(args.action_id)}". Call list_notifications to see its buttons.`)
      await turn.countSend()
      await turn.request('notif.action', { key: s(notif.key), actionId: s(action.id) })
      return `Pressed ${curly(s(action.title))}.`
    },
    'notifications',
  ),

  // Texts.
  tool(
    'list_text_threads',
    'List text conversations',
    'read',
    'SMS conversations, newest first.',
    schema({ limit: { type: 'integer', minimum: 1, maximum: 200, default: 30 } }),
    async (turn, args) => {
      const data = await turn.request('sms.threads', { limit: typeof args.limit === 'number' ? args.limit : 30 })
      const threads = list(data.threads)
      if (!threads.length) return 'No text conversations.'
      const now = turn.now()
      return threads
        .map((t) => {
          const who = s(t.name) ? `${s(t.name)} (${s(t.address)})` : s(t.address)
          return `thread_id=${s(t.threadId)} · ${who} · ${ago(n(t.time), now)}${t.unread === true ? ' · unread' : ''}\n  ${quoted(short(s(t.snippet), 200))}`
        })
        .join('\n')
    },
    'sms',
  ),
  tool(
    'read_text_thread',
    'Read a text conversation',
    'read',
    'Messages in one SMS conversation.',
    schema({ thread_id: { type: 'string', minLength: 1, }, limit: { type: 'integer', minimum: 1, maximum: 500, default: 30 } }, ['thread_id']),
    async (turn, args) => {
      const data = await turn.request('sms.messages', { threadId: s(args.thread_id), limit: typeof args.limit === 'number' ? args.limit : 30 })
      const messages = list(data.messages).sort((a, b) => n(a.time) - n(b.time))
      if (!messages.length) return 'No messages in that conversation.'
      return messages
        .map((m) => {
          const who = m.out === true ? 'Me' : s(m.name) || s(m.address)
          const parts = list(m.parts).length ? ` [${list(m.parts).length} attachment${list(m.parts).length === 1 ? '' : 's'}]` : ''
          return `${when(n(m.time))} ${who}: ${s(m.body)}${parts}`
        })
        .join('\n')
    },
    'sms',
  ),
  tool(
    'send_text',
    'Send a text',
    'send',
    'Sends an SMS from the phone.',
    schema({ to: { type: 'string', minLength: 1, maxLength: 60 }, body: { type: 'string', minLength: 1, maxLength: 2000 } }, ['to', 'body']),
    async (turn, args) => {
      turn.checkSecret(s(args.body))
      await turn.countSend()
      await turn.request('sms.send', { address: s(args.to), body: s(args.body) })
      return `Text sent to ${s(args.to)}.`
    },
    'sms',
  ),

  // Calls and contacts.
  tool(
    'call',
    'Call a number',
    'send',
    'Calls a number and says if the call started.',
    schema(
      {
        number: { type: 'string', minLength: 1, maxLength: 60 },
        sim: { type: 'string', minLength: 1, maxLength: 40, description: '1, 2 or carrier, on a dual-SIM phone.' },
      },
      ['number'],
    ),
    async (turn, args) => callResult(s(args.number), s(args.sim).trim(), await turn.request('call.dial', { number: s(args.number), ...(s(args.sim).trim() ? { sim: s(args.sim).trim() } : {}) })),
    'calls',
  ),
  tool('answer_call', 'Answer the call', 'act', 'Answers the phone’s ringing call.', schema({}), async (turn) => {
    await turn.request('call.answer', {})
    return 'Answered.'
  }, 'calls'),
  tool('decline_call', 'Decline the call', 'act', 'Declines the ringing call, or hangs up the one under way.', schema({}), async (turn) => {
    await turn.request('call.decline', {})
    return 'Declined.'
  }, 'calls'),
  tool(
    'call_log',
    'Call history',
    'read',
    'Recent calls, newest first.',
    schema({ limit: { type: 'integer', minimum: 1, maximum: 200, default: 30 } }),
    async (turn, args) => {
      const data = await turn.request('calllog.list', { limit: typeof args.limit === 'number' ? args.limit : 30 })
      const calls = list(data.calls)
      if (!calls.length) return 'No calls.'
      return calls
        .map((c) => {
          const who = c.hidden === true ? 'private number' : s(c.name) ? `${s(c.name)} (${s(c.number)})` : s(c.number)
          const secs = Math.round(n(c.duration) / 1000)
          const length = secs ? ` · ${secs >= 60 ? `${Math.floor(secs / 60)} min ${secs % 60} s` : `${secs} s`}` : ''
          return `${s(c.type) || 'call'} · ${who} · ${when(n(c.time))}${length}${c.video === true ? ' · video' : ''}`
        })
        .join('\n')
    },
    'calllog',
  ),
  tool(
    'search_contacts',
    'Search contacts',
    'read',
    'Contacts matching a name or number.',
    schema({ query: { type: 'string', minLength: 1, maxLength: 100 } }, ['query']),
    async (turn, args) => {
      const data = await turn.request('contacts.search', { q: s(args.query) })
      const contacts = list(data.contacts)
      if (!contacts.length) return `No contact matches "${s(args.query)}".`
      return contacts.map((c) => `${s(c.name)}: ${(Array.isArray(c.numbers) ? c.numbers.map(s) : []).join(', ')}`).join('\n')
    },
    'calls',
  ),

  // Files and photos.
  tool(
    'list_files',
    'List phone files',
    'read',
    'Lists a phone folder; no path lists storage roots.',
    schema({ path: { type: 'string', maxLength: 1000 } }),
    async (turn, args) => {
      if (!s(args.path)) {
        const roots = list((await turn.request('files.roots', {})).roots)
        return roots.length ? roots.map((r) => `${s(r.path)} · ${s(r.name)} · ${bytes(n(r.free))} free of ${bytes(n(r.total))}`).join('\n') : 'No storage found.'
      }
      const data = await turn.request('files.list', { path: s(args.path) }, 60_000)
      const entries = list(data.entries)
      return [`${s(data.path) || s(args.path)}: ${entries.length} item${entries.length === 1 ? '' : 's'}`, ...entries.map(entryLine)].join('\n')
    },
    'phonefiles',
  ),
  tool(
    'search_files',
    'Search phone files',
    'read',
    'Finds phone files by name.',
    schema({ query: { type: 'string', minLength: 1, maxLength: 200 }, limit: { type: 'integer', minimum: 1, maximum: 500, default: 50 } }, ['query']),
    async (turn, args) => {
      const data = await turn.request('files.search', { q: s(args.query), limit: typeof args.limit === 'number' ? args.limit : 50 }, 60_000)
      const entries = list(data.entries)
      if (!entries.length) return `No file matches "${s(args.query)}".`
      return [...entries.map(entryLine), ...(data.truncated === true ? ['(more match; search with more of the name)'] : [])].join('\n')
    },
    'filesSearch',
  ),
  tool(
    'recent_photos',
    'Recent photos',
    'read',
    'Newest photos and videos, with photo_id.',
    schema({ limit: { type: 'integer', minimum: 1, maximum: 100, default: 20 } }),
    async (turn, args) => {
      const photos = list((await turn.request('photos.recent', { limit: typeof args.limit === 'number' ? args.limit : 20 })).photos)
      if (!photos.length) return 'No photos.'
      return photos
        .map((p) => {
          const video = s(p.kind) === 'video' ? ` · video ${Math.round(n(p.duration) / 1000)} s` : ''
          return `photo_id=${s(p.id)} · ${s(p.name)} · ${when(n(p.time))} · ${n(p.width)}×${n(p.height)} · ${bytes(n(p.size))}${video}`
        })
        .join('\n')
    },
    'photos',
  ),
  tool(
    'get_photo',
    'Look at a photo',
    'read',
    '256 px JPEG preview of a photo.',
    schema({ photo_id: { type: 'string', minLength: 1 } }, ['photo_id']),
    async (turn, args) => {
      const data = await turn.request('photos.thumb', { photoId: s(args.photo_id) })
      if (!s(data.data)) throw new ToolFail('The phone sent no picture for that photo.')
      return { content: [{ type: 'image', data: s(data.data), mimeType: 'image/jpeg' }, { type: 'text', text: `Preview of photo ${s(args.photo_id)}.` }] }
    },
    'photos',
  ),

  // Small controls.
  tool(
    'media_control',
    'Music control',
    'act',
    'Controls what is playing.',
    schema({ action: { type: 'string', enum: ['play', 'pause', 'next', 'prev', 'volume_up', 'volume_down'] } }, ['action']),
    async (turn, args) => {
      await turn.request('media.control', { action: s(args.action) })
      return 'Done.'
    },
    'media',
  ),
  tool(
    'set_volume',
    'Set the volume',
    'act',
    'Sets media volume to level, or a notch up or down with step 1 / -1.',
    schema({ level: { type: 'integer', minimum: 0, maximum: 1000, description: "The phone's own scale: its answer gives the range." }, step: { type: 'integer', minimum: -1, maximum: 1 } }),
    async (turn, args) => {
      const step = typeof args.step === 'number' ? args.step : 0
      if (typeof args.level !== 'number' && step === 0) throw new ToolFail('Give level, or step 1 or -1.')
      return volumeLine(step, await turn.request('device.volume', typeof args.level === 'number' ? { level: args.level } : { step }))
    },
    'launcher',
  ),
  tool(
    'set_dnd',
    'Do not disturb',
    'act',
    'Turns Do not disturb on or off.',
    schema({ on: { type: 'boolean' } }, ['on']),
    async (turn, args) => {
      await turn.request('dnd.set', { on: args.on === true })
      return `Do not disturb is ${args.on === true ? 'on' : 'off'}.`
    },
    'device',
  ),
  tool(
    'unlock_phone',
    'Unlock the phone',
    'act',
    "Turns the phone's screen on and brings up its own unlock step, so face unlock can open it for someone in front of it. Never unlocks it by itself. Use when the screen is off or locked.",
    schema({}, []),
    async (turn) => {
      const woke = await turn.request('screen.wake', {})
      if (!woke.asked) return 'The screen is already on and unlocked.'
      if (!woke.locked) return 'The screen is on.'
      return "The screen is on and the phone's unlock step is up. Face unlock may open it; if not, ask the person to unlock it. Never type a PIN or password. Then read the screen."
    },
    'screenWake',
  ),
  tool(
    'ring_phone',
    'Ring the phone',
    'act',
    'Rings the phone loudly to find it, or stops.',
    schema({ on: { type: 'boolean' } }, ['on']),
    async (turn, args) => {
      await turn.request('find.ring', { on: args.on === true })
      return args.on === true ? 'Ringing.' : 'Stopped ringing.'
    },
    'device',
  ),
  tool(
    'set_clipboard',
    'Set the phone clipboard',
    'act',
    'Puts text on the phone clipboard. To copy text you can read on screen (a result, a code), pass it here; no need to long-press Copy.',
    schema({ text: { type: 'string', minLength: 1, maxLength: 100000, description: 'The text.' } }, ['text']),
    async (turn, args) => {
      turn.send('clip.set', { text: s(args.text) })
      turn.cue('carry', { text: s(args.text) })
      return 'On the phone’s clipboard.'
    },
    'clipboard',
  ),
  tool(
    'open_link',
    'Open a link',
    'act',
    'Opens a link (http, https or geo) in its app or the browser, or in app; new_tab opens a new browser tab each call. Returns the loaded screen.',
    schema(
      {
        url: { type: 'string', minLength: 1, maxLength: 4000 },
        app: { type: 'string', minLength: 1, maxLength: 200, description: 'App name or package, such as "Chrome".' },
        new_tab: { type: 'boolean', default: false },
      },
      ['url'],
    ),
    (turn, args) => turn.openLink(args),
  ),
  tool(
    'install_app',
    'Install an app',
    'act',
    "Sends an APK from this computer to the phone and opens Android's Install screen there, so you can test an app you build. The person taps Install; then open_app it.",
    schema({ path: { type: 'string', minLength: 1, maxLength: 1000, description: 'Absolute path to the .apk on this computer.' } }, ['path']),
    (turn, args) => turn.install(s(args.path)),
    'agentInstall',
  ),
]

const devTool = (name: string, title: string, kind: Kind, description: string, inputSchema: ObjectSchema, run: (dev: DevTools, args: Record<string, unknown>) => Promise<string> | string): Tool => ({
  ...tool(name, title, kind, description, inputSchema, async (turn, args) => run(turn.dev(), args), DEV),
  dev: true,
})

const PKG_ARG: PropSchema = { type: 'string', minLength: 3, maxLength: 200, description: 'Package name, such as "com.example.app".' }

/** Dev Mode (Settings > Labs on the phone): testing apps an agent builds. */
const DEV_TOOLS: Tool[] = [
  devTool('dev_status', 'Dev Mode status', 'read', 'How Dev Mode reaches the phone: installs, logs and shell, test apps, the run under way.', schema({}), (dev) => dev.describe()),
  devTool(
    'dev_install',
    'Install a test build',
    'act',
    'Installs or updates an APK you built over any connection, needing no cable or lane, so just call it. It becomes a test app; then dev_start it.',
    schema({ path: { type: 'string', minLength: 1, maxLength: 1000, description: 'Absolute path to the .apk on this computer.' }, grant_permissions: { type: 'boolean', default: false, description: 'Grant every runtime permission it asks for (cable or debugging lane only).' } }, ['path']),
    (dev, args) => dev.install(s(args.path), args.grant_permissions === true),
  ),
  devTool(
    'dev_start',
    'Start a test run',
    'act',
    'Starts a test run: the phone watches the app for crashes and freezes, and every tool call (with screenshots) is recorded until dev_finish. Opens the app fresh unless launch is false. Test with the usual tools; record what you verify with dev_check.',
    schema({ package: PKG_ARG, goal: { type: 'string', maxLength: 1000, description: 'What this run tests.' }, clear_data: { type: 'boolean', default: false, description: 'Clear its data first (cable or debugging lane).' }, launch: { type: 'boolean', default: true }, display: { type: 'string', enum: ['auto', 'test', 'phone'], description: 'test: its own hidden screen, so the person keeps the phone; auto (default) when it can.' }, record: { type: 'string', enum: RECORD_MODES, default: 'off', description: 'steps: a film of the step screenshots at dev_finish (video: the same for now).' } }, ['package']),
    (dev, args) => dev.start(s(args.package), s(args.goal), args.clear_data === true, args.launch !== false, (['test', 'phone'].includes(s(args.display)) ? s(args.display) : 'auto') as DevDisplayChoice, (RECORD_MODES as string[]).includes(s(args.record)) ? (s(args.record) as RecordMode) : 'off'),
  ),
  devTool(
    'dev_check',
    'Record a check',
    'act',
    'Records one thing you verified in the run, passed or failed, for the report.',
    schema({ what: { type: 'string', minLength: 1, maxLength: 300 }, passed: { type: 'boolean' }, details: { type: 'string', maxLength: 2000 } }, ['what', 'passed']),
    (dev, args) => dev.check(s(args.what), args.passed === true, s(args.details)),
  ),
  devTool(
    'dev_finish',
    'Finish the test run',
    'act',
    "Ends the run and saves its report (report.md, report.json, screenshots, crashes, logs) on this computer; returns the verdict, crashes and the report's path.",
    schema({ verdict: { type: 'string', enum: VERDICTS }, summary: { type: 'string', minLength: 1, maxLength: 4000, description: 'What you found, for the person.' }, keep_switches: { type: 'boolean', default: false, description: 'Leave dev_switch changes on.' } }, ['verdict', 'summary']),
    (dev, args) => dev.finish(s(args.verdict) as Verdict, s(args.summary), args.keep_switches === true),
  ),
  devTool(
    'dev_logs',
    'Read logs',
    'read',
    "Reads logcat: a test app's own lines, or its crashes (crash_only, the run's app by default). Needs the USB cable or debugging lane; without them, test on and say so in dev_finish.",
    schema({ package: { ...PKG_ARG, description: 'Its lines only (it must be running).' }, crash_only: { type: 'boolean', default: false }, lines: { type: 'integer', minimum: 10, maximum: 5000, default: 300 } }),
    (dev, args) => dev.readLogs(s(args.package), args.crash_only === true, typeof args.lines === 'number' ? args.lines : 300),
  ),
  devTool(
    'dev_shell',
    'Run a shell command',
    'act',
    'Runs one adb shell command, as a list of words: pm, am, cmd package/activity/appops/uimode, dumpsys, settings get (put: animation scales, font_scale), wm, logcat -d, getprop, pidof, run-as, monkey. Acting on an app needs a test app. Needs the cable or debugging lane.',
    schema({ command: { type: 'array', items: { type: 'string', maxLength: 2000 }, minItems: 1, maxItems: 60 } }, ['command']),
    (dev, args) => dev.runShell((args.command as unknown[]).map((a) => s(a))),
  ),
  devTool(
    'dev_switch',
    'Flip a test switch',
    'act',
    "Sets a phone-wide test setting through the debugging lane; dev_finish puts back the run's, restore true puts back now. Values: dark dark|light|system; font_scale 0.85-2; density smaller|default|larger|largest|dpi; app_locale a tag such as hi, or system (package: test app); animations off|0.5|1|2|5; others on|off.",
    schema({ setting: { type: 'string', enum: [...SWITCH_SETTINGS] }, value: { type: 'string', maxLength: 100 }, package: PKG_ARG, restore: { type: 'boolean', default: false } }),
    (dev, args) => dev.switchSetting(s(args.setting), s(args.value).trim(), s(args.package).trim(), args.restore === true),
  ),
  devTool(
    'check_accessibility',
    'Check accessibility',
    'read',
    "Lists the screen's accessibility problems (unlabelled buttons, tap targets under 48 dp, images or fields without labels, duplicate labels, focus off screen), numbered as read_screen. Runs' reports list them.",
    schema({}),
    (dev) => dev.checkAccessibility(),
  ),
  devTool(
    'dev_reset',
    'Reset a test app',
    'act',
    "Clears a test app's data, force-stops it, or uninstalls it. Needs the USB cable or the debugging lane.",
    schema({ package: PKG_ARG, what: { type: 'string', enum: ['data', 'stop', 'uninstall'], default: 'data' } }, ['package']),
    (dev, args) => dev.reset(s(args.package), s(args.what) || 'data'),
  ),
]

/** "Android 16 (API 36), security patch 2026-11-01, OnePlus CPH2xxx, build X" from agent.start, as far as the phone said. */
export function androidLine(info: StartInfo): string {
  const version = info.release ? `Android ${info.release}${info.sdk ? ` (API ${info.sdk})` : ''}` : info.sdk ? `Android API ${info.sdk}` : ''
  const maker = info.maker.charAt(0).toUpperCase() + info.maker.slice(1)
  const model = maker && !info.model.toLowerCase().startsWith(maker.toLowerCase()) ? `${maker} ${info.model}`.trim() : info.model
  return [version, info.patch ? `security patch ${info.patch}` : '', model, info.build ? `build ${info.build}` : ''].filter(Boolean).join(', ')
}

/** The app that took an intent, from the reply's "to", as "Chrome (com.android.chrome)". */
function handler(reply: Record<string, unknown>): string | undefined {
  const to = reply.to
  if (typeof to !== 'object' || to === null) return undefined
  const pkg = s((to as Record<string, unknown>).pkg)
  const app = s((to as Record<string, unknown>).app)
  if (pkg === 'android') return 'the app chooser now on screen'
  if (!pkg) return app || undefined
  return app && app !== pkg ? `${app} (${pkg})` : pkg
}

/** An app action as app_actions shows it: id(params): label, with ? on optional params and their words in brackets. */
function actionLine(action: Record<string, unknown>): string {
  const params = list(action.params).map((p) => {
    const about = s(p.about)
    return `${s(p.name)}${p.required === true ? '' : '?'}${about ? ` [${short(about, 120)}]` : ''}`
  })
  const kind = s(action.kind)
  const marks = [kind === 'shortcut' ? 'shortcut' : '', action.unverified === true ? 'unverified' : ''].filter(Boolean)
  return `${s(action.id)}${params.length ? `(${params.join(', ')})` : ''}: ${short(s(action.label), 120)}${marks.length ? ` (${marks.join(', ')})` : ''}`
}

/** open_app's note when the app has app actions (the phone's "actions" count). */
function actionsHint(app: PhoneApp, reply: Record<string, unknown>): string {
  const count = n(reply.actions)
  if (count < 1) return ''
  return `. ${app.label} has ${count} app action${count === 1 ? '' : 's'}: app_actions lists them`
}

/** A link the phone may open: http or https, and geo when [geo]. */
function checkLink(raw: string, geo: boolean): string {
  let url: URL
  try {
    url = new URL(raw.trim())
  } catch {
    throw new ToolFail('That is not a link. Give a full http or https address.')
  }
  const ok = url.protocol === 'http:' || url.protocol === 'https:' || (geo && url.protocol === 'geo:')
  if (!ok) throw new ToolFail(geo ? 'Only http, https and geo links can be opened.' : 'Only http and https links can be opened.')
  return url.toString()
}

/** A browser's address bar: Chrome's url_bar, or a field whose hint asks for an address. */
function addressBar(node: ScreenNode): boolean {
  return /(^|[/_:.])(url_bar|url_field|omnibox|location_bar|address_bar|search_box_text)$/i.test(node.id ?? '') || /type (a )?(url|web address)|enter (a )?(url|address)/i.test(node.hint ?? '')
}

/**
 * What was typed in an address bar as an address to open: a whole http or https
 * link as it is, or a bare host (a dotted name, or localhost) with https or http
 * put first; null when it is words to search for.
 */
function typedAddress(typed: string): string | null {
  if (/\s/.test(typed)) return null
  if (/^https?:\/\//i.test(typed)) {
    try {
      return new URL(typed).hostname ? typed : null
    } catch {
      return null
    }
  }
  if (/^localhost(:\d+)?([/?#]\S*)?$/i.test(typed)) return `http://${typed}`
  return /^[\w-]+(\.[\w-]+)+(:\d+)?([/?#]\S*)?$/i.test(typed) ? `https://${typed}` : null
}

/** What a text field held before typing: its text, unless that is only its hint. */
const before = (field: ScreenNode | undefined) => (field?.text && field.text !== field.hint ? field.text : '')

/** The phone's answer that Enter didn't go. */
const enterFailed = (error: unknown) => error instanceof ToolFail && /didn.t take Enter/i.test(error.message)

/** Drags dragWheel makes at most, how long one row's drag takes, and how long the wheel is given to stop. */
const WHEEL_DRAGS = 12
const WHEEL_ROW_MS = 250
const WHEEL_SETTLE_MS = 400

/** [node] if it is a number wheel, else the wheel holding it. */
function pickerOf(nodes: readonly ScreenNode[], node: ScreenNode): ScreenNode | undefined {
  const byIndex = new Map(nodes.map((n) => [n.i, n]))
  for (let at: ScreenNode | undefined = node; at; at = at.parent === undefined ? undefined : byIndex.get(at.parent)) if (at.pick) return at
  return undefined
}

/** The number a wheel with box [box] shows at its middle, and how many rows of it show; from a wheel at that place on the screen now. */
function wheelValue(nodes: readonly ScreenNode[], box: readonly number[]): { value: number; rows: number; step: number } | null {
  const inside = (b: readonly number[]) => b[0] >= box[0] - 2 && b[2] <= box[2] + 2 && b[1] >= box[1] - 2 && b[3] <= box[3] + 2
  const rows = nodes.filter((n) => !n.pick && inside(n.b) && /^-?\d+$/.test((n.text ?? '').trim()))
  const own = nodes.find((n) => n.pick && inside(n.b) && /^-?\d+$/.test((n.text ?? '').trim()))
  const middle = (box[1] + box[3]) / 2
  const best = own ?? [...rows].sort((a, b) => Math.abs((a.b[1] + a.b[3]) / 2 - middle) - Math.abs((b.b[1] + b.b[3]) / 2 - middle))[0]
  // The smallest gap between rows next to each other, top to bottom: what one row moves it (0 when too few show).
  const shown = [...rows].sort((a, b) => a.b[1] - b.b[1]).map((n) => Number(n.text!.trim()))
  const gaps = shown.slice(1).map((v, k) => Math.abs(v - shown[k]!)).filter((gap) => gap > 0)
  return best ? { value: Number(best.text!.trim()), rows: rows.length, step: gaps.length ? Math.min(...gaps) : 0 } : null
}

/** The most a drag of [rows] rows could plausibly move a wheel read as [read]: anything further went round its ends. */
function wheelReach(read: { step: number }, rows: number, rng?: readonly number[]): number {
  if (read.step) return read.step * (2 * rows + 1)
  return rng ? Math.abs(rng[1]! - rng[0]!) / 2 : Infinity
}

function entryLine(e: Record<string, unknown>): string {
  if (e.dir === true) return `${s(e.path)}/`
  return `${s(e.path)} · ${bytes(n(e.size))} · ${when(n(e.modified))}`
}

const BY_NAME = new Map([...TOOLS, ...DEV_TOOLS].map((t) => [t.name, t]))

/** Every tool, as tools/list gives them. */
/** Every phone feature a tool needs, so a test can check the link keeps each one from the phone's hello. */
export const toolNeeds = (): string[] => [...new Set([...TOOLS, ...DEV_TOOLS].flatMap((t) => (t.needs ? [t.needs] : [])))]

/** The tools for tools/list; Dev Mode's only when [dev] (a phone offers it), so other agents don't carry them. */
export const toolList = (dev = false): ToolInfo[] => (dev ? [...TOOLS, ...DEV_TOOLS] : TOOLS).map(({ name, title, description, inputSchema, annotations }) => ({ name, title, description, inputSchema, annotations }))
export const devToolNames = () => DEV_TOOLS.map((t) => t.name)
export const hasTool = (name: string) => BY_NAME.has(name)

// ---- one call ---------------------------------------------------------------

/** One tool call for one agent: its phone, its memory and the helpers the tools use. */
export class Turn {
  constructor(
    private readonly phone: PhonePort,
    private readonly state: AgentState,
    private readonly agentName: string,
    private readonly deps: ToolDeps,
    /** The tool this turn runs, for the timings. */
    private readonly tool = '',
    /** The coding agent its key was made for, so the phone's status bar shows that agent's mark. */
    private readonly agentApp?: AgentAppId,
    /** The agent's own id, so two agents with the same name keep their own test runs. */
    private readonly agentId?: string,
  ) {}

  now = () => (this.deps.now ?? Date.now)()
  /** Dev Mode's tools for this call. */
  dev(): DevTools {
    return new DevTools(this, this.phone, this.agentName, this.deps, this.agentId ?? this.agentName)
  }
  private sleep = (ms: number) => (this.deps.sleep ?? ((t: number) => new Promise<void>((done) => setTimeout(done, t))))(ms)

  /** A plain request; a failure becomes the tool's error. */
  async request(t: string, params: Record<string, unknown>, timeoutMs = timeoutFor(t)): Promise<Record<string, unknown>> {
    try {
      return await this.phone.request(t, params, timeoutMs)
    } catch (error) {
      const failure = failureOf(error)
      throw new ToolFail(explainFailure(failure), failure)
    }
  }

  send(t: string, fields: Record<string, unknown>) {
    this.phone.send(t, fields)
  }

  /** agent.start, unless one went on this connection in the last minute. */
  async start(force = false): Promise<StartInfo> {
    const started = this.state.started
    if (!force && started && started.session === this.phone.session && this.now() - started.at < START_EVERY_MS) return started.info
    const data = await this.request('agent.start', this.agentApp && this.agentApp !== 'other' ? { agent: this.agentName, app: this.agentApp } : { agent: this.agentName })
    const info = parseStart(data)
    this.state.started = { session: this.phone.session, at: this.now(), info }
    return info
  }

  /**
   * The test display, named only on calls inside this agent's own Dev Mode run that has one open. The phone acts on
   * the test display for those calls alone; everything else, by this agent outside a run or by any other agent, acts on
   * the phone's screen.
   */
  private testDisplay(): { agent_key?: string; test_display?: number; hidden?: true } {
    // The agent's own key goes with it: two agents can share a name, and the phone keeps their test runs apart by it.
    const key = this.agentKey()
    const display = this.deps.runs?.current(key)?.display
    if (display !== undefined) return { agent_key: key, test_display: display }
    // A background run's hidden display, named on every call this agent makes until it ends.
    const hidden = this.state.hidden?.display
    return hidden === undefined ? {} : { agent_key: key, test_display: hidden, hidden: true }
  }

  private agentKey(): string {
    return this.agentId ?? this.agentName
  }

  /** An agent.* request; when the phone has no session for it, one agent.start and one try more. */
  async agent(t: string, params: Record<string, unknown>): Promise<Record<string, unknown>> {
    const go = async () => {
      const began = performance.now()
      const reply = await this.phone.request(t, { ...params, ...this.testDisplay(), agent: this.agentName }, timeoutFor(t))
      this.deps.timings?.add(this.tool || t, performance.now() - began, reply.ms)
      return reply
    }
    try {
      return await go()
    } catch (error) {
      const failure = failureOf(error)
      // The phone ended this agent's background run (Stop, the setting, a long pause): later calls go to the phone's screen.
      if (failure.message.startsWith(BACKGROUND_GONE)) this.state.hidden = undefined
      if (failure.message !== NO_SESSION) throw new ToolFail(explainFailure(failure), failure)
      this.state.started = undefined
      await this.start(true)
      try {
        return await go()
      } catch (again) {
        const last = failureOf(again)
        throw new ToolFail(explainFailure(last), last)
      }
    }
  }

  /**
   * A cue for the phone's pointer (agent.cue), on a phone that takes them: `done` pops a check when a result was
   * checked, `carry` has clipboard text ride the pointer. Never waited on, and never fails the tool.
   */
  cue(cue: 'done' | 'carry', fields: Record<string, unknown> = {}) {
    if (!this.acts('cue')) return
    this.phone.request('agent.cue', { ...fields, cue, ...this.testDisplay(), agent: this.agentName }, timeoutFor('agent.cue')).catch(() => {})
  }

  /** Card numbers are the person's to give; a message that holds one doesn't go. */
  checkSecret(text: string) {
    if (hasCardNumber(text)) {
      throw new ToolFail(`${PERSON_STEP}. Card numbers, PINs, CVVs and passwords stay with them, so this wasn't sent. Ask the person to send it themselves. Don't look for another way to do it.`)
    }
  }

  /** install_app: the APK goes to the phone, whose installer asks the person. */
  async install(raw: string): Promise<string> {
    const path = raw.startsWith('~/') ? join(homedir(), raw.slice(2)) : raw
    if (!isAbsolute(path)) throw new ToolFail('Give the absolute path to the .apk on this computer.')
    if (!path.toLowerCase().endsWith('.apk')) throw new ToolFail('Only .apk files can be installed. Build the app first, for example with ./gradlew assembleDebug, and pass the APK it writes.')
    if (!existsSync(path) || !statSync(path).isFile()) throw new ToolFail(`There is no file at ${path}.`)
    const size = statSync(path).size
    if (size === 0 || size > MAX_APK) throw new ToolFail(`That APK is ${bytes(size)}, which the phone won't take.`)
    if (!this.phone.sendFile) throw new ToolFail("This version of CalmOS on the computer can't send apps. Ask the person to update it.")
    const name = basename(path)
    const sent = await this.phone.sendFile('agent.install', { name, size, agent: this.agentName }, path)
    if (!sent) throw new ToolFail(`${this.phone.name} didn't take ${name}. Check that AI agents are still on for this computer on the phone and that the phone stayed connected, then try again.`)
    return `Sent ${name} (${bytes(size)}) to ${this.phone.name}. Android's Install screen is up there, and installing is the person's step: ask them to tap Install (the first time, Android may ask them to allow installs from CalmOS). Then call wait_for with until "person", which returns once it's installed, and open_app it to test.`
  }

  /** Counts a send; past BURST in a minute, the person says whether it goes on. */
  async countSend() {
    const now = this.now()
    const sends = (this.state.sends ?? []).filter((at) => now - at < BURST_MS)
    sends.push(now)
    this.state.sends = sends
    if (sends.length <= BURST) return
    await this.ask(`keep sending after ${BURST} messages in a minute`)
    this.state.sends = []
  }

  /** The person's OK on the phone for something that isn't a screen action; refused unless they allow it. */
  async ask(action: string, detail?: string) {
    const data = await this.agent('agent.ask', { action: short(action, 120), ...(detail ? { detail: short(detail, 300) } : {}) })
    if (data.allowed !== true) throw new ToolFail(explainFailure({ code: 'denied', message: 'Not allowed on the phone' }))
  }

  // ---- the screen ----

  private remember(screen: AgentScreen, all = false) {
    if (this.state.nodes && this.state.snap !== screen.snap) {
      this.state.prev = this.state.nodes
      this.state.prevSnap = this.state.snap
    }
    this.state.snap = screen.snap
    this.state.nodes = new Map(screen.nodes.map((node) => [node.i, node]))
    if (screen.w && screen.h) this.state.size = { w: screen.w, h: screen.h }
    this.state.keyboard = screen.keyboard
    this.state.seen = { pkg: screen.pkg, lines: screenLines(screen, all) }
    this.state.look = screen.pkg + '\n' + screen.nodes.map((node) => `${node.text ?? ''}|${node.desc ?? ''}|${node.b.join(',')}`).join('\n')
  }

  private forget() {
    this.state.snap = undefined
    this.state.nodes = undefined
    this.state.prev = undefined
    this.state.prevSnap = undefined
    this.state.look = undefined
    this.state.seen = undefined
    this.state.keyboard = undefined
  }

  async readScreen(all = false): Promise<AgentScreen> {
    const screen = parseScreen(await this.agent('agent.screen', all ? { all: true } : {}))
    if (!screen) throw new ToolFail('The phone sent a screen this version of CalmOS cannot read. Update CalmOS on the phone and on this computer.')
    this.remember(screen, all)
    return screen
  }

  /** Coordinates in screen pixels, from the agent's x and y. */
  private point(x: number, y: number, coords: unknown): [number, number] {
    let px = x
    let py = y
    if (coords === 'screenshot') {
      const shot = this.state.shot
      if (!shot) throw new ToolFail('coords "screenshot" needs a screenshot first. Call screenshot, or give x and y in screen pixels.')
      px = x * shot.scale
      py = y * shot.scale
    }
    px = Math.round(px)
    py = Math.round(py)
    const size = this.state.size
    if (size && (px >= size.w || py >= size.h)) throw new ToolFail(`${px},${py} is off the screen, which is ${size.w}×${size.h} pixels.${coords === 'screenshot' ? '' : ' If you measured on a screenshot, pass coords "screenshot".'}`)
    return [px, py]
  }

  /** What to act on, as act's target fields and words for the answer; null when nothing was given and [optional]. */
  target(args: Record<string, unknown>, coordinates = true): { params: Record<string, unknown>; label: string } | null {
    const hasElement = typeof args.element === 'number'
    const hasText = typeof args.text === 'string' && coordinates
    const hasX = typeof args.x === 'number'
    const hasY = typeof args.y === 'number'
    if (hasX !== hasY) throw new ToolFail('Give both x and y, or use element instead.')
    if ([hasElement, hasText, hasX].filter(Boolean).length > 1) throw new ToolFail('Give one target: element, text, or x and y.')
    if (hasElement) {
      const i = args.element as number
      if (this.state.snap === undefined) throw new ToolFail('Element numbers come from read_screen. Call read_screen first, then use a number from it.')
      const node = this.state.nodes?.get(i)
      if (this.state.nodes && !node) {
        // A number from the screen before the last one: found again by its words, where exactly one element shows them
        // (as the phone's own check does), on the last screen or, for a later step of do_steps, on the phone.
        const old = this.state.prev?.get(i)
        const words = (old?.text || old?.desc || old?.hint)?.trim().toLowerCase()
        if (old && words && !this.later) {
          const same = [...this.state.nodes.values()].filter((node) => [node.text, node.desc, node.hint].some((w) => w?.trim().toLowerCase() === words))
          if (same.length === 1) return this.elementTarget(same[0]!)
        } else if (old && words && this.acts('was')) return { params: { i, snap: this.state.prevSnap, was: short((old.text || old.desc || old.hint)!, 300) }, label: nodeLabel(old) }
        throw new ToolFail(`There is no element [${i}] on the last screen read. Use a number from the latest screen, or its text.`)
      }
      return node ? this.elementTarget(node) : { params: { i, snap: this.state.snap }, label: `[${i}]` }
    }
    if (hasText) {
      const text = args.text as string
      // A view id given as text ("login_phone_field"): the phone finds it by id, where no element shows those words.
      // Not for a later do_steps step, whose screen may not be the last one read: the phone falls back to ids itself.
      if (!this.later && this.idOnly(text)) return { params: { view_id: text.trim() }, label: `the element with id ${quoted(text.trim())}` }
      return { params: { text }, label: `the element matching ${quoted(text)}` }
    }
    if (hasX) {
      const [x, y] = this.point(args.x as number, args.y as number, args.coords)
      return { params: { x, y }, label: `${x},${y}` }
    }
    return null
  }

  /** Whether [text] is the id of an element on the last screen and in the words of none. */
  private idOnly(text: string): boolean {
    const want = text.trim().toLowerCase()
    const nodes = [...(this.state.nodes?.values() ?? [])]
    if (!want || !nodes.length) return false
    if (nodes.some((n) => [n.text, n.desc, n.hint].some((w) => w?.toLowerCase().includes(want)))) return false
    return nodes.some((n) => {
      const id = n.id?.toLowerCase()
      return id === want || !!id?.endsWith(`/${want}`)
    })
  }

  /** Element [node] of the last screen, with its words (or a field's hint) for a phone that finds it again by them once the screen moved. */
  private elementTarget(node: ScreenNode): { params: Record<string, unknown>; label: string } {
    const row = !node.text && !node.desc && !node.hint ? rowWords([...this.state.nodes!.values()], node.i) : undefined
    const was = node.text || node.desc || node.hint
    return { params: { i: node.i, snap: this.state.snap, ...(was && this.acts('was') ? { was: short(was, 300) } : {}) }, label: nodeLabel(node, row) }
  }

  /** While do_steps plans a step after the first, whose screen may not be the last one read. */
  private later = false
  /** The app the last agent.act's own screen showed, before [refill] may replace an empty one; undefined when it sent none. */
  private actShown: string | undefined
  /** The screen the last agent.act ended on, after [refill]; null when it sent none. */
  private lastShown: AgentScreen | null = null

  /** Whether the phone said it takes [name] in an action (StartInfo.acts). */
  acts = (name: string) => this.state.started?.info.acts.includes(name) ?? false

  /** One agent.act, answered with what was done and the settled screen. [after] adds a note, given what the elements said before. */
  async act(plan: Plan, args: Record<string, unknown>, after?: (before: string | undefined) => string | null): Promise<string> {
    const settle = args.settle !== false
    const before = this.state.look
    for (const step of plan.pre ?? []) await this.actRequest(step, true)
    const raw = await this.actRequest(plan.params, settle)
    this.actShown = raw.screen === undefined || raw.screen === null ? undefined : parseScreen(raw.screen)?.pkg
    const reply = await this.refill(raw, settle)
    this.lastShown = reply.screen === undefined || reply.screen === null ? null : parseScreen(reply.screen)
    return this.afterAct(plan.done?.(reply) ?? plan.said, reply, settle, after ? () => after(before) : undefined)
  }

  /**
   * [act], then the plan's own check ([Plan.follow]) when it has one: the
   * check's line replaces the act's first line, and the screen it ended on
   * is sent whole when the check read the phone again.
   */
  async actFollow(plan: Plan, args: Record<string, unknown>): Promise<string> {
    const out = await this.act(plan, args)
    if (!plan.follow || args.settle === false || !this.state.nodes) return out
    const shown = this.lastShown
    const [first, ...rest] = out.split('\n')
    const after = await plan.follow(first!, shown, false)
    if (CHECKED.test(after.line)) this.cue('done')
    if (after.screen === shown) return [after.line, ...rest].join('\n')
    return `${after.line}\n\n${renderScreen(after.screen)}`
  }

  /** read_screen with text_only: the screen's words. The agent saw no element lines, so the next action sends the whole screen. */
  async readText(): Promise<string> {
    const screen = await this.readScreen()
    this.state.seen = undefined
    return screenText(screen)
  }

  has = (feature: string) => this.phone.features.includes(feature)

  /** For a step that needs [AGENT_DO]: a clear error on a phone without it. */
  needDo(tool: string) {
    if (!this.has(AGENT_DO)) throw new ToolFail(needsUpdate(tool))
  }

  /**
   * One agent.act. A phone without [AGENT_DO] takes the request number ("id")
   * for a view id when an action has no element, so there it goes as a batch
   * of one step, whose steps carry no id, and the batch's answer is read as
   * an act's. A phone too old for batches gets the plain act.
   */
  private async actRequest(params: Record<string, unknown>, settle: boolean): Promise<Record<string, unknown>> {
    if (this.has(AGENT_DO)) return this.agent('agent.act', { ...params, settle })
    let reply: Record<string, unknown>
    try {
      reply = await this.agent('agent.batch', { steps: [settle ? params : { ...params, settle: false }] })
    } catch (error) {
      if (error instanceof ToolFail && error.failure?.code === 'unsupported' && !/payment and banking/i.test(error.failure.message)) return this.agent('agent.act', { ...params, settle })
      throw error
    }
    const step = list(reply.steps)[0]
    if (!step) throw new ToolFail('The phone did not run it. Read the screen and try again.')
    if (typeof step.error === 'string') {
      const failure = { code: typeof step.code === 'string' ? step.code : 'failed', message: step.error }
      throw new ToolFail(explainFailure(failure), failure)
    }
    return { ...step, screen: reply.screen, ...(reply.blocked !== undefined ? { blocked: reply.blocked } : {}) }
  }

  /**
   * [reply] with its screen read again, up to twice, when it came back with no
   * elements: an app still drawing its next page shows none for a moment.
   */
  private async refill(reply: Record<string, unknown>, settle: boolean): Promise<Record<string, unknown>> {
    if (!settle) return reply
    for (let k = 0; k < EMPTY_READS; k++) {
      const screen = reply.screen === undefined || reply.screen === null ? null : parseScreen(reply.screen)
      if (!screen || screen.nodes.length) return reply
      await this.sleep(EMPTY_WAIT_MS)
      reply = { ...reply, screen: await this.agent('agent.screen', {}) }
    }
    return reply
  }

  private afterAct(done: string, reply: Record<string, unknown>, settle: boolean, note?: () => string | null): string {
    const lines = [`${done}.`]
    const read = this.screenAfter(reply, settle)
    const extra = read.screen ? note?.() : null
    if (extra) lines[0] += ` ${extra}`
    return [...lines, ...read.lines].join('\n')
  }

  /** The lines that follow an action: the new screen (or its changes), or why there is none. */
  private screenAfter(reply: Record<string, unknown>, settle: boolean): { screen: boolean; lines: string[] } {
    if (typeof reply.blocked === 'string' && reply.blocked) {
      this.forget()
      return { screen: false, lines: ['', `${reply.blocked.replace(/[.\s]+$/, '')}. The screen now shows an app agents can't use. Use navigate with back or home to leave it, or tell the person.`] }
    }
    const screen = reply.screen === undefined || reply.screen === null ? null : parseScreen(reply.screen)
    if (screen) {
      const changes = renderChanges(this.state.seen, screen)
      // The keyboard opening or closing moves the fields under it, and numbers them again.
      const moved = !changes && this.state.keyboard !== undefined && this.state.keyboard !== screen.keyboard
      this.remember(screen)
      const note = moved ? [`The keyboard ${screen.keyboard ? 'opened' : 'closed'}, so element numbers changed: use the ones below.`] : []
      return { screen: true, lines: ['', ...note, changes ?? renderScreen(screen)] }
    }
    if (!settle) return { screen: false, lines: ['The screen was not read. Call read_screen before using element numbers again.'] }
    return { screen: false, lines: ['Call read_screen to see the screen now.'] }
  }

  // ---- what each screen tool asks of the phone ----

  planTouch(args: Record<string, unknown>): Plan {
    const long = args.long === true
    const target = this.target(args)
    if (!target) throw new ToolFail(`Say what to ${long ? 'press' : 'tap'}: element (its number on the latest screen), text (its words), or both x and y.`)
    return { params: { action: long ? 'long_press' : 'tap', ...target.params }, said: `${long ? 'Long pressed' : 'Tapped'} ${target.label}` }
  }

  planType(args: Record<string, unknown>): Plan {
    const into = s(args.into).trim()
    if (into && typeof args.element === 'number') throw new ToolFail('Give element or into, not both.')
    let target = this.target({ element: args.element }, false)
    let field = typeof args.element === 'number' ? this.state.nodes?.get(args.element) : undefined
    let pre: Record<string, unknown>[] | undefined
    if (into) {
      // A field on the last screen, by its words, hint or id, unless an earlier step moved on from it; else the phone finds it, or a tap on it goes first.
      field = this.later || !this.state.nodes ? undefined : findNodes([...this.state.nodes.values()], into).find((node) => node.edit)
      if (field && this.state.snap !== undefined) target = this.elementTarget(field)
      else if (this.acts('into')) target = { params: { into }, label: `the field matching ${quoted(into)}` }
      else {
        pre = [{ action: 'tap', text: into }]
        target = { params: {}, label: `the field matching ${quoted(into)}` }
      }
    }
    if (!target) field = [...(this.state.nodes?.values() ?? [])].find((node) => node.edit && node.focus)
    const text = s(args.text)
    const replace = args.replace !== false
    const submit = args.submit === true
    const label = target?.label ?? 'the focused field'
    if (!text && replace && !submit) return { params: { action: 'clear', ...target?.params }, said: `Cleared ${label}`, pre, field }
    return {
      params: { action: 'type', ...target?.params, text, replace, submit },
      said: `${replace ? 'Typed' : 'Added'} ${quoted(short(text, 80))}${target ? ` into ${label}` : ''}${submit ? ' and pressed Enter' : ''}`,
      pre,
      field,
    }
  }

  planScroll(args: Record<string, unknown>): Plan {
    const target = this.target({ element: args.element, text: args.text })
    const direction = s(args.direction)
    return {
      params: { action: 'scroll', ...target?.params, direction, amount: args.amount === 'half' ? 'half' : 'page' },
      said: `Scrolled ${direction}${target ? ` in ${target.label}` : ''}`,
    }
  }

  planKey(args: Record<string, unknown>): Plan {
    return { params: { action: 'key', key: args.key }, said: `Pressed ${s(args.key)}` }
  }

  planNav(args: Record<string, unknown>): Plan {
    return { params: { action: 'nav', nav: args.action }, said: `Pressed ${s(args.action).replace('_', ' ')}` }
  }

  /** open_app's app, found by name or package; the plan is a do_steps step. [fresh] starts it at its first screen, where the phone can. */
  async planOpen(query: string, fresh = false): Promise<Plan & { pkg: string }> {
    const { app, note } = await this.findApp(query, 'open_app')
    const restart = fresh ? (this.acts('fresh') ? ' from its first screen' : ". CalmOS on this phone can't restart apps yet, so it may show what was left there") : ''
    const said = (note ?? `Opened ${app.label} (${app.pkg})`) + restart
    return { params: { action: 'open', pkg: app.pkg, ...(fresh ? { fresh: true } : {}) }, said, done: (reply) => said + actionsHint(app, reply), pkg: app.pkg }
  }

  /** The app [query] names, through the app list; without it, a package name or a well-known app's. [tool] names what to call again. */
  async findApp(query: string, tool: string): Promise<{ app: PhoneApp; note?: string }> {
    if (this.has('apps')) {
      let match = resolveApp(await this.apps(), query)
      // Installed since the list was read: ask once more.
      if (!match.ok && this.state.apps && this.now() - this.state.apps.at > 2_000) match = resolveApp(await this.apps(true), query)
      if (!match.ok) throw new ToolFail(match.error.replace('Call open_app again', `Call ${tool} again`))
      return match
    }
    const pkg = knownPackage(query)
    if (pkg) return { app: { pkg, label: pkg === query.trim() ? pkg : query.trim() } }
    throw new ToolFail(`${missingFeature('apps', this.deps.computerName())} Or call ${tool} with the app's package name.`)
  }

  /** Whether [pkg] is known to be on the phone; false when the app list is off. */
  private async installed(pkg: string): Promise<boolean> {
    if (!this.has('apps')) return false
    return (await this.apps()).some((a) => a.pkg === pkg)
  }

  /** An intent (protocol.md, section 3) as a plan; [said] words what was done, given the app that took it. */
  private planIntent(tool: string, fields: Record<string, unknown>, said: (app: string) => string, app?: PhoneApp): Plan {
    this.needDo(tool)
    return { params: { action: 'intent', ...fields }, said: said(app ? `${app.label} (${app.pkg})` : 'the phone'), done: (reply) => said(handler(reply) ?? (app ? `${app.label} (${app.pkg})` : 'the phone')) }
  }

  planTimer(args: Record<string, unknown>): Plan {
    const total = n(args.hours) * 3600 + n(args.minutes) * 60 + n(args.seconds)
    if (total < 1) throw new ToolFail('Give the timer a length: hours, minutes and/or seconds, such as {minutes: 5}.')
    if (total > 86400) throw new ToolFail('A timer can run at most 24 hours.')
    const label = s(args.label).trim()
    const show = args.show !== false
    const what = `a ${duration(total)} timer${label ? ` ${quoted(label)}` : ''}`
    // The app that took the intent, from the phone's reply: its notifications and screen are where the countdown shows.
    let to: { pkg: string; name: string } | undefined
    const plan = this.planIntent('set_timer', { kind: 'timer', seconds: total, ...(label ? { message: label } : {}), show }, (app) => `Asked ${app} to start ${what}`)
    return {
      ...plan,
      done: (reply) => {
        const took = reply.to && typeof reply.to === 'object' ? (reply.to as Record<string, unknown>) : {}
        const pkg = s(took.pkg)
        to = pkg && pkg !== 'android' ? { pkg, name: s(took.app) ? `${s(took.app)} (${pkg})` : pkg } : undefined
        return plan.done!(reply)
      },
      follow: (line, shown) => this.checkTimer(line, shown, to, what, total),
    }
  }

  /**
   * set_timer's check: the countdown running, from the clock app's own
   * notification (act "timers") or its Pause button. A clock that only
   * opened its picker has Start pressed once. Up to [TIMER_WAIT_MS]; the
   * line says what was seen, and never "Started" without a sign.
   */
  private async checkTimer(line: string, shown: AgentScreen | null, to: { pkg: string; name: string } | undefined, what: string, total: number): Promise<{ line: string; screen: AgentScreen }> {
    let screen = shown ?? (await this.readScreen())
    const pkg = to?.pkg ?? screen.pkg
    const app = to?.name ?? (screen.app ? `${screen.app} (${pkg})` : pkg)
    const start = this.now()
    let pressed = false
    let reset = false
    let wrong: number | undefined
    let status: Awaited<ReturnType<Turn['timerStatus']>> = null
    while (true) {
      status = await this.timerStatus(pkg, total)
      if (status?.running) return { line: `Started ${what} with ${app}; checked: its notification shows it running${status.running === true ? '' : `, ${status.running}`}.`, screen }
      if (screen.pkg === pkg) {
        const button = (re: RegExp) => screen.nodes.find((node) => !node.dis && re.test(this.words(screen, node)))
        // A countdown in its notifications of another length (status.other) may be this one wrong: the screen says.
        if (!status?.paused && button(PAUSE_BUTTON)) {
          // Running, but for how long: a clock may start what its own wheels held and not the length asked.
          const left = shownCountdown(screen)
          if (left === null) return { line: `Started ${what} with ${app}; checked: it shows Pause, so it is running, but its time left isn't on screen to check the length.`, screen }
          if (timerFits(left, total)) return { line: `Started ${what} with ${app}; checked: it shows Pause with ${duration(left) || '0 s'} left${reset ? ` (the clock first started ${duration(wrong!)} from its own wheels, so that was reset and the wheels set)` : ''}.`, screen }
          wrong ??= left
          if (reset) break
          reset = true
          const fixed = await this.resetTimer(screen, total)
          if (!fixed) break
          screen = fixed
          continue
        }
        const go = button(START_BUTTON)
        if (go && go.click && !pressed) {
          pressed = true
          screen = await this.setWheels(screen, total)
          const start = screen.nodes.find((node) => !node.dis && node.click && START_BUTTON.test(this.words(screen, node)))
          if (start) {
            await this.act(this.planTouch({ element: start.i }), { settle: true })
            screen = this.lastShown ?? (await this.readScreen())
          }
          continue
        }
      }
      if (this.now() - start >= TIMER_WAIT_MS) break
      await this.sleep(LOOK_STEP_MS)
      screen = await this.readScreen()
    }
    const said = line.replace(/\.$/, '')
    if (wrong !== undefined) {
      const how = reset ? ' and resetting it and setting its wheels did not fix it' : ", and its screen has no Reset and hour, minute and second wheels to fix it"
      return { line: `${said}, but the clock is counting down ${duration(wrong) || '0 s'}, not ${duration(total)}${how}. Read the screen and set the wheels with set_value before saying it started.`, screen }
    }
    const why = status?.off
      ? "the clock's notifications aren't shared with computers in CalmOS (Settings > Computers), and the screen shows no Pause"
      : status?.other
      ? `the countdown in its notifications has a different time left, so it may be an older timer${pressed ? ', even after Start was pressed' : ''}`
      : status?.paused
      ? 'its notification says it is paused'
      : status
        ? `no running countdown shows in its notifications${pressed ? ' after Start was pressed' : ''}`
        : `${this.acts('timers') ? "CalmOS on the phone has no notification access to see it" : "CalmOS on the phone is too old to report timers"}, and the screen shows no Pause`
    return { line: `${said}, but it isn't confirmed running: ${why}. Read the screen before saying it started.`, screen }
  }

  /**
   * A clock that started its own wheels' time and not [total] (OnePlus Clock
   * takes the intent but keeps its wheels): paused, reset, its wheels set and
   * Start pressed. Null when its screen has no Reset or no wheels to set.
   */
  private async resetTimer(screen: AgentScreen, total: number): Promise<AgentScreen | null> {
    const press = async (re: RegExp): Promise<boolean> => {
      const node = screen.nodes.find((n) => !n.dis && n.click && re.test(this.words(screen, n)))
      if (!node) return false
      await this.act(this.planTouch({ element: node.i }), { settle: true })
      screen = this.lastShown ?? (await this.readScreen())
      return true
    }
    if (!screen.nodes.some((n) => !n.dis && n.click && RESET_BUTTON.test(this.words(screen, n)))) return null
    await press(PAUSE_BUTTON)
    if (!(await press(RESET_BUTTON))) return null
    if (timerWheels(screen).length !== 3) return null
    screen = await this.setWheels(screen, total)
    if (!(await press(START_BUTTON))) return null
    return screen
  }

  /** A timer's hour, minute and second wheels, when [screen] shows exactly those three, set to [total]: only the ones that differ. */
  private async setWheels(screen: AgentScreen, total: number): Promise<AgentScreen> {
    const wheels = timerWheels(screen)
    if (wheels.length !== 3) return screen
    const want = [Math.floor(total / 3600), Math.floor((total % 3600) / 60), total % 60]
    for (let k = 0; k < 3; k++) {
      const wheel = wheels[k]!
      if (wheel.rng?.[2] === want[k]) continue
      await this.act(this.planSet({ element: wheel.i, value: String(want[k]).padStart(2, '0') }), { settle: true })
      screen = this.lastShown ?? (await this.readScreen())
    }
    return screen
  }

  /** What [pkg]'s notifications say of its timers (agent.timers); null when the phone can't tell. [running] is true, or the time left when known. */
  private async timerStatus(pkg: string, total: number): Promise<{ running: string | true | false; paused: boolean; other: boolean; off?: boolean } | null> {
    if (!pkg || !this.acts('timers')) return null
    let reply: Record<string, unknown>
    try {
      reply = await this.agent('agent.timers', { pkg })
    } catch (error) {
      if (error instanceof ToolFail) return null
      throw error
    }
    if (reply.off === true) return { running: false, paused: false, other: false, off: true }
    if (reply.access !== true) return null
    const now = n(reply.now) || this.now()
    let running: string | true | false = false
    let paused = false
    let other = false
    for (const timer of list(reply.timers)) {
      const words = [s(timer.title), s(timer.text), s(timer.sub)].filter(Boolean).join(' · ')
      const buttons = (Array.isArray(timer.buttons) ? timer.buttons : []).map((b) => s(b))
      const timerish = timer.countdown === true || /timer/i.test(`${words} ${s(timer.channel)}`)
      if (!timerish) continue
      if (buttons.some((b) => /^resume$/i.test(b)) || /\bpaused\b/i.test(words)) {
        paused = true
        continue
      }
      const left = timer.chrono === true && timer.countdown === true && n(timer.when) > now ? Math.round((n(timer.when) - now) / 1000) : 0
      if (left > 0) {
        // Only a countdown with about the time asked left is this timer: an older one may be running too.
        if (timerFits(left, total)) return { running: `${duration(left)} left`, paused: false, other: false }
        other = true
        continue
      }
      // Running, with no time to match it by: it counts only when no other countdown or paused timer is there.
      if (timer.ongoing === true || buttons.some((b) => PAUSE_BUTTON.test(b))) running = true
    }
    return { running: paused || other ? false : running, paused, other }
  }

  /** An element's words as a line would show them: its own, else its row's. */
  private words(screen: AgentScreen, node: ScreenNode): string {
    return (node.text || node.desc || rowWords(screen.nodes, node.i) || '').trim()
  }

  /** Whether [screen] shows [query] as words (not only as a field's hint): the start of it, case and accents ignored. */
  private shows(screen: AgentScreen, query: string): boolean {
    const want = fold(query).slice(0, 40)
    if (!want) return false
    return screen.nodes.some((node) => !node.pw && [node.text, node.desc].some((w) => !!w && w !== node.hint && fold(w).includes(want)))
  }

  /** The screen's words as a step's answer, from the first line that holds [after] when given, cut at [ANSWER_MAX]. */
  private answer(screen: AgentScreen, after?: string): string {
    const lines = screenText(screen, ANSWER_MAX * 2).split('\n').slice(1)
    const from = after ? lines.findIndex((l) => fold(l).includes(fold(after).slice(0, 40))) : -1
    let text = lines.slice(from >= 0 ? from + 1 : 0).join(' · ')
    if (text.length > ANSWER_MAX) text = `${text.slice(0, ANSWER_MAX)}…`
    return text || '(no words on screen)'
  }

  planAlarm(args: Record<string, unknown>): Plan {
    const hour = n(args.hour)
    const minute = n(args.minute)
    const label = s(args.label).trim()
    const at = `${String(hour).padStart(2, '0')}:${String(minute).padStart(2, '0')}`
    return this.planIntent('set_alarm', { kind: 'alarm', hour, minutes: minute, ...(label ? { message: label } : {}), show: args.show !== false }, (app) => `Set an alarm for ${at}${label ? ` ${quoted(label)}` : ''} with ${app}`)
  }

  async planSearch(args: Record<string, unknown>): Promise<Plan> {
    this.needDo('web_search')
    const query = s(args.query).trim()
    const app = typeof args.app === 'string' ? (await this.findApp(args.app, 'web_search')).app : undefined
    const url = `https://www.google.com/search?q=${encodeURIComponent(query)}`
    const plan = this.planIntent('web_search', { kind: 'view', url, ...(app ? { pkg: app.pkg } : {}) }, (by) => `Searched Google for ${quoted(short(query, 80))} in ${by}`, app)
    return { ...plan, follow: (line, shown, batch) => this.checkResults(line, shown, query, batch) }
  }

  /**
   * web_search's wait: the results loaded, meaning the query shows, the page
   * has [RESULTS_MIN] words or more and two reads in a row agree. Up to
   * [RESULTS_WAIT_MS]. In do_steps the line carries the results' words.
   */
  private async checkResults(line: string, shown: AgentScreen | null, query: string, batch: boolean): Promise<{ line: string; screen: AgentScreen }> {
    const said = line.replace(/\.$/, '')
    const loaded = (screen: AgentScreen) => this.shows(screen, query) && screen.nodes.filter((node) => node.text || node.desc).length >= RESULTS_MIN
    let screen = shown ?? (await this.readScreen())
    let look = this.state.look
    const start = this.now()
    let ready = false
    while (this.now() - start < RESULTS_WAIT_MS) {
      await this.sleep(LOOK_STEP_MS)
      screen = await this.readScreen()
      if (loaded(screen) && this.state.look === look) {
        ready = true
        break
      }
      look = this.state.look
    }
    const head = ready ? `${said}; the results have loaded.` : `${said}, but the results hadn't finished loading after ${RESULTS_WAIT_MS / 1000} s.`
    return { line: batch ? `${head} They say: ${this.answer(screen, query)}` : head, screen }
  }

  async planAppSearch(args: Record<string, unknown>): Promise<Plan> {
    this.needDo('search_in_app')
    const query = s(args.query).trim()
    const { app } = await this.findApp(s(args.app), 'search_in_app')
    const q = encodeURIComponent(query)
    const urls: Record<string, string> = {
      [PKG.youtube]: `https://www.youtube.com/results?search_query=${q}`,
      [PKG.play]: `https://play.google.com/store/search?q=${q}`,
      [PKG.maps]: `https://www.google.com/maps/search/?api=1&query=${q}`,
    }
    const fields = urls[app.pkg] ? { kind: 'view', url: urls[app.pkg], pkg: app.pkg } : { kind: 'search', query, pkg: app.pkg }
    const plan = this.planIntent('search_in_app', fields, (by) => `Asked ${by} to search for ${quoted(short(query, 80))}`, app)
    return { ...plan, follow: (line, shown, batch) => this.checkSearch(line, shown, app, query, batch) }
  }

  /**
   * search_in_app's check: the query on screen in the app. Where the app
   * landed elsewhere (YouTube's Home for a results link), its own search is
   * used: the field, or its Search button then the field, typed with Enter.
   * Up to [SEARCH_WAIT_MS] each way; never "Searched" without the query showing.
   */
  private async checkSearch(line: string, shown: AgentScreen | null, app: PhoneApp, query: string, batch: boolean): Promise<{ line: string; screen: AgentScreen }> {
    const said = line.replace(/\.$/, '')
    const name = `${app.label} (${app.pkg})`
    let screen = shown ?? (await this.readScreen())
    const found = (s: AgentScreen) => s.pkg === app.pkg && this.shows(s, query)
    const watch = async () => {
      const start = this.now()
      while (!found(screen) && this.now() - start < SEARCH_WAIT_MS) {
        await this.sleep(LOOK_STEP_MS)
        screen = await this.readScreen()
      }
      return found(screen)
    }
    const done = (how: string) => ({ line: `Searched for ${quoted(short(query, 80))} in ${name}${how}; checked: the query shows.${batch ? ` The screen says: ${this.answer(screen, query)}` : ''}`, screen })
    if (await watch()) return done('')
    if (screen.pkg === app.pkg) {
      // Only a field that says it is for searching: typing with Enter into any other (a chat's composer) could send the query.
      const searchField = (s: AgentScreen) => s.nodes.find((node) => node.edit && !node.dis && !node.pw && /search/i.test(`${node.hint ?? ''} ${node.desc ?? ''} ${node.id ?? ''}`))
      let field = searchField(screen)
      if (!field) {
        const button = screen.nodes.find((node) => node.click && !node.dis && (SEARCH_BUTTON.test(this.words(screen, node)) || /search/i.test(node.id ?? '')))
        if (button) {
          await this.act(this.planTouch({ element: button.i }), { settle: true })
          screen = this.lastShown ?? (await this.readScreen())
          field = searchField(screen)
        }
      }
      if (field) {
        await this.act(this.planType({ element: field.i, text: query, submit: true }), { settle: true })
        screen = this.lastShown ?? (await this.readScreen())
        if (await watch()) return done(`, using its own search after it opened on another page`)
      }
    }
    const where = screen.pkg === app.pkg ? `${app.label} shows another page` : `the phone shows ${screen.app || screen.pkg}`
    return { line: `${said}, but the query doesn't show on screen (${where}), so the search isn't confirmed. Read the screen before saying it searched.`, screen }
  }

  async planDirections(args: Record<string, unknown>): Promise<Plan> {
    this.needDo('directions')
    const to = s(args.to).trim()
    const from = s(args.from).trim()
    const mode = s(args.mode) || 'driving'
    const url = `https://www.google.com/maps/dir/?api=1${from ? `&origin=${encodeURIComponent(from)}` : ''}&destination=${encodeURIComponent(to)}&travelmode=${mode}`
    const maps = (await this.installed(PKG.maps)) ? { pkg: PKG.maps, label: 'Maps' } : undefined
    const plan = this.planIntent(
      'directions',
      { kind: 'view', url, ...(maps ? { pkg: maps.pkg } : {}) },
      (by) => `Opened ${mode} directions ${from ? `from ${quoted(short(from, 60))} ` : ''}to ${quoted(short(to, 60))} in ${by}`,
      maps,
    )
    return { ...plan, follow: (line, shown) => this.checkRoute(line, shown) }
  }

  /** directions' wait: Maps showing a distance, up to [ROUTE_WAIT_MS]; the line gives the distance and time it shows. */
  private async checkRoute(line: string, shown: AgentScreen | null): Promise<{ line: string; screen: AgentScreen }> {
    const said = line.replace(/\.$/, '')
    const words = (node: ScreenNode) => `${node.text ?? ''} ${node.desc ?? ''}`.trim()
    const has = (screen: AgentScreen) => screen.nodes.some((node) => DISTANCE.test(words(node)))
    let screen = shown ?? (await this.readScreen())
    const start = this.now()
    while (!has(screen) && this.now() - start < ROUTE_WAIT_MS) {
      await this.sleep(LOOK_STEP_MS)
      screen = await this.readScreen()
    }
    if (!has(screen)) return { line: `${said}. No distance showed within ${ROUTE_WAIT_MS / 1000} s.`, screen }
    const route = [...new Set(screen.nodes.map(words).filter((w) => DISTANCE.test(w) || TRIP_TIME.test(w)).map((w) => short(w, 80)))].slice(0, 4)
    return { line: `${said}. Maps shows: ${route.join(' · ')}.`, screen }
  }

  async planNote(args: Record<string, unknown>): Promise<Plan & { app: PhoneApp; typed: Set<string> }> {
    this.needDo('create_note')
    let app: PhoneApp | undefined
    if (typeof args.app === 'string') app = (await this.findApp(args.app, 'create_note')).app
    else if (this.has('apps')) app = appOfKind(await this.apps(), kindNamed('notes app'))
    if (!app) throw new ToolFail(this.has('apps') ? 'No notes app is on the phone. Pass app with the app to write in, or ask the person which to use.' : `${missingFeature('apps', this.deps.computerName())} Or pass app with the notes app's package name.`)
    const title = s(args.title).trim()
    const plan = this.planIntent(
      'create_note',
      { kind: 'share', pkg: app.pkg, text: s(args.text), ...(title ? { subject: title } : {}) },
      (by) => `Opened a new note with the text in ${by}. If it shows Save, Done or a tick, tap it to keep the note`,
      app,
    )
    const typed = noteLines(title, s(args.text))
    const follow = async (_line: string, shown: AgentScreen | null) => {
      const saved = await this.saveNote(app, typed, shown?.pkg)
      return { line: `Wrote the note in ${app.label} (${app.pkg}) ${saved.said}`, screen: saved.screen }
    }
    return { ...plan, app, typed, follow }
  }

  /**
   * create_note: the text shared to the notes app, and the save finished
   * there. Some apps (Notion) load for a while, then want Done tapped, then
   * show "Creating…" and close their note screen: that close is the sign the
   * note was kept.
   */
  async createNote(args: Record<string, unknown>): Promise<string> {
    const plan = await this.planNote(args)
    const out = await this.act(plan, args)
    if (args.settle === false || !this.state.nodes) return out
    // Only the screen this share brought back counts as where it landed, even one still loading.
    const saved = await this.saveNote(plan.app, plan.typed, this.actShown)
    return `Wrote the note in ${plan.app.label} (${plan.app.pkg}) ${saved.said}\n\n${renderScreen(saved.screen)}`
  }

  /**
   * The save finished in [app] after its note screen opened: Done or Save
   * tapped once it shows (never a text field), then the note screen leaving
   * is the sign the note was kept. A note screen that never came to the
   * front is no sign of anything, so that is said as it is. "Loading" and
   * the like only count as a wait when they aren't the note's own words
   * ([typed]) or a text field. Up to NOTE_WAIT_MS. [shown] is the app the
   * share's own settled screen showed, if it brought one back: the note app
   * in front then counts as its note screen seen, and no earlier read does.
   */
  private async saveNote(app: PhoneApp, typed: Set<string>, shown: string | undefined): Promise<{ said: string; screen: AgentScreen }> {
    const start = this.now()
    let seen = shown === app.pkg
    let screen = await this.readScreen()
    let tapped: string | undefined
    // The shade, a keyboard, the chooser or CalmOS's own overlay over the note screen: not the app closing it.
    let covered: string | undefined
    while (true) {
      covered = undefined
      if (screen.pkg === app.pkg) seen = true
      else if (seen && NOT_AN_APP.test(screen.pkg)) covered = screen.app || screen.pkg
      else if (seen) {
        const sign = await this.savedSign(app, start)
        return {
          said: tapped
            ? `and saved it: ${tapped} was tapped and ${app.label} closed its note screen${sign ? `, and ${sign}` : ''}.`
            : `and ${app.label} closed its note screen by itself, which most apps do once the note is kept${sign ? `, and ${sign}` : ''}.`,
          screen,
        }
      }
      if (screen.pkg === app.pkg) {
        const nodes = screen.nodes
        const own = (node: ScreenNode) => (node.text || node.desc || '').trim()
        const busy = nodes.some((node) => !node.edit && !typed.has(own(node).toLowerCase()) && NOTE_BUSY.test(own(node)))
        // Done can be a row whose word sits on a child (Notion's share sheet): the row is what takes the tap.
        const button = busy ? undefined : nodes.find((node) => node.click && !node.dis && !node.edit && NOTE_SAVE.test(this.words(screen, node)))
        if (button && !tapped) {
          tapped = nodeLabel(button, this.words(screen, button))
          await this.act(this.planTouch({ element: button.i }), { settle: false })
        }
      }
      if (this.now() - start >= NOTE_WAIT_MS) break
      await this.sleep(LOOK_STEP_MS)
      screen = await this.readScreen()
    }
    const wait = NOTE_WAIT_MS / 1000
    const said = covered
      ? `but ${covered} stayed over ${app.label}'s note screen for ${wait} s, so the save isn't confirmed.${tapped ? ` ${tapped} was tapped.` : ''} Read the screen once it's gone, or open ${app.label} to check.`
      : !seen
      ? `but ${app.label}'s note screen never came to the front within ${wait} s (the phone shows ${screen.app || screen.pkg}), so the note may not have been made. Read the screen, or open ${app.label} to check.`
      : tapped
        ? `and tapped ${tapped}, but ${app.label} still shows its note screen after ${wait} s, so the save isn't confirmed. Read the screen to see whether it saved.`
        : `but found no Done or Save to tap within ${wait} s. If the app keeps notes as they are typed, it is saved; otherwise tap its save control.`
    return { said, screen }
  }

  /** The notes app's own word that the note was kept, from a notification it posted since [since] ("Added to …", "Saved"); null when none or the phone can't say. */
  private async savedSign(app: PhoneApp, since: number): Promise<string | null> {
    if (!this.has('notifications')) return null
    try {
      const items = await this.notifications()
      const own = items.find((item) => s(item.pkg) === app.pkg && n(item.time) >= since - 30_000 && /\b(added to|saved|created)\b/i.test(`${s(item.title)} ${s(item.text)}`))
      return own ? `${app.label}'s notification says ${quoted(short([s(own.title), s(own.text)].filter(Boolean).join(': '), 120))}` : null
    } catch (error) {
      if (error instanceof ToolFail) return null
      throw error
    }
  }

  planSettings(args: Record<string, unknown>): Plan {
    const page = s(args.page)
    if (!page) throw new ToolFail(`Say which page: ${Object.keys(SETTINGS_PAGES).join(', ')}.`)
    // Some makers' About page shows their own version, not Android's: the phone's own answer goes with it.
    const about = () => (page === 'about' && this.state.started ? androidLine(this.state.started.info) : '')
    return this.planIntent('open_settings', { kind: 'settings', page }, () => {
      const info = about()
      return `Opened ${page === 'main' ? 'Settings' : `the ${SETTINGS_PAGES[page] ?? page} page of Settings`}${info ? `. The phone says: ${info}` : ''}`
    })
  }

  /** For a tool the phone takes once agent.start lists [act] (app actions, drawing): else the error says what to do until it does. */
  private needAct(act: string, tool: string) {
    this.needDo(tool)
    if (!this.acts(act)) throw new ToolFail(needsUpdate(tool))
  }

  /** app_actions: each app's actions as a line, with its params (? when optional). */
  async appActions(args: Record<string, unknown>): Promise<string> {
    this.needAct(APP_ACTIONS, 'app_actions')
    const asked = [...new Set(s(args.apps).split(',').map((a) => a.trim()).filter(Boolean))]
    if (!asked.length) throw new ToolFail('Say which apps, such as "maps, whatsapp".')
    if (asked.length > MAX_ACTION_APPS) throw new ToolFail(`Ask about at most ${MAX_ACTION_APPS} apps at once.`)
    const apps: PhoneApp[] = []
    for (const query of asked) {
      const { app } = await this.findApp(query, 'app_actions')
      if (!apps.some((a) => a.pkg === app.pkg)) apps.push(app)
    }
    const query = s(args.query).trim()
    const reply = await this.agent('agent.actions', { pkgs: apps.map((a) => a.pkg), ...(query ? { query } : {}) })
    const out: string[] = []
    let home = false
    let any = false
    for (const entry of list(reply.apps)) {
      const pkg = s(entry.pkg)
      const name = s(entry.app) || apps.find((a) => a.pkg === pkg)?.label || pkg
      if (entry.missing === true) {
        out.push(`${name} (${pkg}) isn't on the phone.`)
        continue
      }
      if (entry.allowed === false) {
        out.push(`${name} (${pkg}): ${s(entry.why) || 'not for agents'}.`)
        continue
      }
      if (entry.shortcuts === 'home') home = true
      const actions = list(entry.actions)
      if (!actions.length) {
        out.push(`${name} (${pkg}): no actions${query ? ` match ${quoted(query)}` : ''}.`)
        continue
      }
      any = true
      out.push(`${name} (${pkg}):`)
      for (const action of actions) out.push(`- ${actionLine(action)}`)
    }
    if (any) out.push('Run one with run_app_action {app, id, params}.')
    if (home) out.push("App shortcuts need CalmOS as the phone's home app; ask the person if you need them.")
    return out.join('\n')
  }

  /** run_app_action as a plan. */
  async planAppAction(args: Record<string, unknown>): Promise<Plan> {
    this.needAct(APP_ACTIONS, 'run_app_action')
    const { app } = await this.findApp(s(args.app), 'run_app_action')
    const id = s(args.id).trim()
    const params = args.params && typeof args.params === 'object' ? (args.params as Record<string, string>) : {}
    const said = (by: string) => `Started ${id} in ${by}`
    return {
      // action_id: a request's own number goes out as id and replaces it there. id stays for
      // phones that read only id, which still find it in a do_steps step (no request number).
      params: { action: 'app_action', pkg: app.pkg, action_id: id, id, ...(Object.keys(params).length ? { params } : {}) },
      said: said(`${app.label} (${app.pkg})`),
      done: (reply) => said(handler(reply) ?? `${app.label} (${app.pkg})`),
    }
  }

  /** draw_on_screen: every mark checked and put in screen pixels, then the phone's pointer draws them. */
  async draw(args: Record<string, unknown>): Promise<string> {
    this.needAct(DRAW, 'draw_on_screen')
    const marks = (args.marks as Record<string, unknown>[]).map((mark, k) => this.mark(mark, k + 1, args.coords))
    // Clears by itself unless clear_after: 0 asks to keep it; a phone from before that keeps every drawing.
    const timed = this.acts(DRAW_CLEARS)
    const after = typeof args.clear_after === 'number' ? args.clear_after : DRAW_CLEAR_S
    const reply = await this.agent('agent.draw', { marks, ...(args.clear === true ? { clear: true } : {}), ...(timed ? { clear_ms: after * 1000 } : {}) })
    const drawn = typeof reply.drawn === 'number' ? reply.drawn : marks.length
    const one = drawn === 1
    const until = timed && after > 0 ? `${one ? 'It clears' : 'They clear'} by ${one ? 'itself' : 'themselves'} in ${duration(after)}, or sooner on` : `${one ? 'It stays' : 'They stay'} until`
    return `Drew ${drawn} mark${one ? '' : 's'}. ${until} clear_drawing or your next action on the phone.`
  }

  /**
   * test_pointer: the phone's pointer plays the motions named, as animation alone, and says how each went. With
   * Show pointer off nothing plays; the switch is the person's to turn on.
   */
  async testPointer(args: Record<string, unknown>): Promise<string> {
    this.needAct(POINTER_TEST, 'test_pointer')
    const motions = (Array.isArray(args.motions) ? args.motions : []).map((m) => s(m).trim()).filter(Boolean)
    if (!motions.length) throw new ToolFail(`Name some motions, or "all": ${POINTER_MOTIONS.join(', ')}.`)
    const reply = await this.agent('agent.pointer_test', { motions })
    const out: string[] = []
    if (reply.on === false) {
      out.push("Show pointer is off on the phone, so nothing played. It's in CalmOS Settings > Labs: ask the person to turn it on, then test again.")
    } else {
      const results = list(reply.results)
      const played = results.filter((r) => r.played === true).map((r) => s(r.motion))
      const skipped = results.filter((r) => r.played !== true)
      if (played.length) out.push(`Played on the phone: ${played.join(', ')}.`)
      for (const r of skipped) out.push(`Didn't play ${s(r.motion)}: ${s(r.why) || 'no reason given'}.`)
      if (reply.calm === true) out.push('Remove animations is on (Settings > Accessibility), so the pointer jumps and its effects hold still.')
      if (played.length) out.push('Nothing on the phone was touched. Ask the person whether each looked right.')
    }
    const unknown = (Array.isArray(reply.unknown) ? reply.unknown : []).map(s).filter(Boolean)
    if (unknown.length) out.push(`Not pointer motions: ${unknown.join(', ')}. They are: ${POINTER_MOTIONS.join(', ')}.`)
    if (!out.length) out.push('Nothing played.')
    return out.join('\n')
  }

  async clearDrawing(): Promise<string> {
    this.needAct(DRAW, 'clear_drawing')
    await this.agent('agent.draw', { clear: true })
    return 'Cleared.'
  }

  /**
   * Mark [k] as agent.draw takes it: its element sent as a tap sends one, or
   * its own fields in screen pixels (positions as [point] reads them, lengths
   * scaled alike), with only the fields given.
   */
  private mark(mark: Record<string, unknown>, k: number, coords: unknown): Record<string, unknown> {
    const kind = mark.kind as MarkKind
    const place = MARK_PLACES[kind]
    const about = `Mark ${k} (${kind})`
    const fields = place.fields.join(', ')
    const given = place.fields.filter((f) => mark[f] !== undefined)
    const element = typeof mark.element === 'number'
    if (place.newer && !this.acts(DRAW2))
      throw new ToolFail(`${about} needs a newer CalmOS on the phone: ask the person to update it. Until then, use ${FIRST_MARKS.join(', ')}.`)
    if (kind === 'text' && typeof mark.text !== 'string') throw new ToolFail(`${about} needs text.`)
    if (kind === 'badge' && !(typeof mark.text === 'string' && mark.text.trim().length <= MAX_BADGE))
      throw new ToolFail(`${about} needs text of up to ${MAX_BADGE} characters, such as its step's number.`)
    if (element && !place.element) throw new ToolFail(`${about} needs ${fields}, not an element.`)
    if (element && given.length) throw new ToolFail(`${about}: give ${fields} or an element, not both.`)
    if (!element && given.length < place.fields.length && (given.length || !place.optional)) throw new ToolFail(`${about} needs ${fields}${place.element ? ' or an element' : ''}.`)
    const color = s(mark.color).trim().toLowerCase()
    if (color && !MARK_COLORS.includes(color) && !/^#[0-9a-f]{6}$/.test(color)) throw new ToolFail(`${about}: color should be ${MARK_COLORS.join(', ')} or #RRGGBB.`)
    const out: Record<string, unknown> = { kind, ...(element ? this.target({ element: mark.element }, false)!.params : {}) }
    for (const [fx, fy] of [['x', 'y'], ['x1', 'y1'], ['x2', 'y2']] as const) {
      if (!given.includes(fx)) continue
      const [x, y] = this.point(mark[fx] as number, mark[fy] as number, coords)
      out[fx] = x
      out[fy] = y
    }
    // Lengths come after the positions, whose point() says when coords "screenshot" has no screenshot to scale by.
    const scale = coords === 'screenshot' ? (this.state.shot?.scale ?? 1) : 1
    for (const f of ['w', 'h', 'r']) if (given.includes(f)) out[f] = Math.round((mark[f] as number) * scale)
    if (given.includes('points')) out.points = (mark.points as number[][]).map(([x, y]) => this.point(x, y, coords))
    for (const f of ['text', 'size', 'width', 'id']) if (mark[f] !== undefined) out[f] = mark[f]
    if (color) out.color = color
    return out
  }

  planSet(args: Record<string, unknown>): Plan {
    this.needDo('set_value')
    const target = this.target({ element: args.element, text: args.text })
    if (!target) throw new ToolFail('Say which control to set: element (its number on the latest screen) or text (its words).')
    const value = s(args.value)
    return {
      params: { action: 'set', ...target.params, value },
      said: `Set ${target.label} to ${quoted(value)}`,
      done: (reply) => `Set ${target.label} to ${quoted(s(reply.value) || value)}`,
    }
  }

  /** open_link with [AGENT_DO]: a view intent, in an app or a new tab if asked. */
  async planLink(args: Record<string, unknown>): Promise<Plan> {
    this.needDo('open_link')
    const url = checkLink(s(args.url), true)
    const app = typeof args.app === 'string' ? (await this.findApp(args.app, 'open_link')).app : undefined
    const tab = args.new_tab === true
    return this.planIntent('open_link', { kind: 'view', url, ...(app ? { pkg: app.pkg } : {}), new_tab: tab }, (by) => `Opened ${short(url, 120)}${tab ? ' in a new tab' : ''} in ${by}`, app)
  }

  /**
   * open_link: an intent on phones with [AGENT_DO]; else link.open, which
   * can't pick the app or a tab and answers before the page is up, so the
   * screen is watched until another app or page shows. A route waits for its
   * distance, as directions does.
   */
  async openLink(args: Record<string, unknown>): Promise<string> {
    const route = /google\.[a-z.]+\/maps\/dir\//i.test(s(args.url))
    if (this.has(AGENT_DO)) {
      const out = await this.act(await this.planLink(args), args)
      return route ? this.untilDistance(out) : out
    }
    const url = checkLink(s(args.url), false)
    if (typeof args.app === 'string' || args.new_tab === true) throw new ToolFail(`Opening a link in a chosen app or a new tab ${needsUpdate('open_link').slice('open_link '.length)} Until then, call open_link with url alone.`)
    if (!this.has('links')) throw new ToolFail(missingFeature('links', this.deps.computerName()))
    const pkg = this.state.seen?.pkg
    const look = this.state.look
    this.send('link.open', { url })
    const said = `Opened ${short(url, 120)}.`
    const start = this.now()
    let screen: AgentScreen | null = null
    while (this.now() - start < LINK_WAIT_MS) {
      await this.sleep(LOOK_STEP_MS)
      screen = await this.readScreen()
      if (screen.nodes.length && (screen.pkg !== pkg || this.state.look !== look)) break
    }
    if (!screen) return `${said} Call read_screen to see it.`
    const out = `${said}\n\n${renderScreen(screen)}`
    return route ? this.untilDistance(out) : out
  }

  /** [out] when the screen it ends with shows a distance; else the screen read again until one shows, up to [ROUTE_WAIT_MS]. */
  private async untilDistance(out: string): Promise<string> {
    const shows = () => [...(this.state.nodes?.values() ?? [])].some((node) => DISTANCE.test(`${node.text ?? ''} ${node.desc ?? ''}`))
    if (!this.state.nodes || shows()) return out
    const first = out.split('\n')[0]
    const start = this.now()
    while (this.now() - start < ROUTE_WAIT_MS) {
      await this.sleep(LOOK_STEP_MS)
      const screen = await this.readScreen()
      if (shows()) return `${first}\n\n${renderScreen(screen)}`
    }
    return `${first} No distance showed within ${ROUTE_WAIT_MS / 1000} s.\n\n${renderScreen(await this.readScreen())}`
  }

  planSwipe(args: Record<string, unknown>): Plan {
    const zoom = s(args.zoom)
    if (zoom) return this.planPinch(zoom, args)
    const ms = typeof args.duration_ms === 'number' ? args.duration_ms : 300
    const direction = s(args.direction)
    if (direction) {
      // The finger goes [direction] across the middle 40% of the element, or of the screen.
      const node = typeof args.element === 'number' ? this.state.nodes?.get(args.element) : undefined
      if (typeof args.element === 'number' && !node) throw new ToolFail(`There is no element [${args.element}] on the last screen read. Use a number from the latest screen.`)
      const info = this.state.started?.info
      const size = this.state.size ?? (info?.w && info.h ? { w: info.w, h: info.h } : undefined)
      const box = node?.b ?? (size ? [0, 0, size.w, size.h] : undefined)
      if (!box) throw new ToolFail('The screen size is not known yet. Call read_screen first.')
      const [l, t, r, b] = box
      const cx = Math.round((l + r) / 2)
      const cy = Math.round((t + b) / 2)
      const dx = Math.round((r - l) * 0.2)
      const dy = Math.round((b - t) * 0.2)
      const way: Record<string, [number, number, number, number]> = {
        up: [cx, cy + dy, cx, cy - dy],
        down: [cx, cy - dy, cx, cy + dy],
        left: [cx + dx, cy, cx - dx, cy],
        right: [cx - dx, cy, cx + dx, cy],
      }
      const [x1, y1, x2, y2] = way[direction]!
      return { params: { action: 'swipe', x1, y1, x2, y2, ms }, said: `Swiped ${direction}${node ? ` on ${nodeLabel(node)}` : ''}` }
    }
    if (typeof args.element === 'number') throw new ToolFail('Give direction with element: up, down, left or right.')
    if (![args.x1, args.y1, args.x2, args.y2].every((v) => typeof v === 'number')) throw new ToolFail('Give direction (up, down, left or right), or x1, y1, x2 and y2.')
    const [x1, y1] = this.point(args.x1 as number, args.y1 as number, args.coords)
    const [x2, y2] = this.point(args.x2 as number, args.y2 as number, args.coords)
    return { params: { action: 'swipe', x1, y1, x2, y2, ms }, said: `Swiped from ${x1},${y1} to ${x2},${y2}` }
  }

  /** swipe with zoom: two fingers pinch apart (in) or together (out), round the element, x1,y1 or the screen's middle. */
  planPinch(zoom: string, args: Record<string, unknown>): Plan {
    if (!this.acts('pinch')) throw new ToolFail('Pinching needs a newer CalmOS on the phone: ask the person to update it.')
    // An element goes as act's own target fields, so the phone finds it again (or refuses it) when a step before moved it.
    const element = typeof args.element === 'number' ? this.target({ element: args.element }, false) : null
    let at: { params: Record<string, unknown>; label: string } | null = element
    if (!at && typeof args.x1 === 'number' && typeof args.y1 === 'number') {
      const [x, y] = this.point(args.x1, args.y1, args.coords)
      at = { params: { x, y }, label: `${x},${y}` }
    }
    return { params: { action: 'pinch', zoom, ...(at?.params ?? {}) }, said: `Pinched to zoom ${zoom}${element ? ` on ${element.label}` : ''}` }
  }

  /** wait as a do_steps step: the phone waits, and reads the screen until the text shows. */
  planWait(args: Record<string, unknown>): Plan {
    const ms = typeof args.ms === 'number' ? args.ms : 1000
    const until = typeof args.until_text === 'string' ? args.until_text : null
    return { params: { action: 'wait', ms, ...(until ? { until } : {}) }, said: until ? `${quoted(until)} showed` : `Waited ${ms} ms` }
  }

  async plan(tool: StepTool, args: Record<string, unknown>): Promise<Plan> {
    switch (tool) {
      case 'swipe':
        return this.planSwipe(args)
      case 'set_value':
        return this.planSet(args)
      case 'open_link':
        return this.planLink(args)
      case 'set_timer':
        return this.planTimer(args)
      case 'set_alarm':
        return this.planAlarm(args)
      case 'web_search':
        return this.planSearch(args)
      case 'search_in_app':
        return this.planAppSearch(args)
      case 'directions':
        return this.planDirections(args)
      case 'create_note':
        return this.planNote(args)
      case 'open_settings':
        return this.planSettings(args)
      case 'tap':
        return this.planTouch(args)
      case 'type_text':
        return this.planType(args)
      case 'scroll':
        return this.planScroll(args)
      case 'press_key':
        return this.planKey(args)
      case 'navigate':
        return this.planNav(args)
      case 'open_app': {
        const plan = await this.planOpen(s(args.app), args.fresh === true)
        if (args.fresh !== true || !isKind(plan.pkg, 'calculator')) return plan
        return {
          ...plan,
          follow: async (line) => {
            const screen = await this.readScreen()
            const cleared = await this.clearSum(line)
            return cleared ?? { line, screen }
          },
        }
      }
      case 'wait':
        return this.planWait(args)
      case 'read_screen': {
        const all = args.all === true
        if (args.text_only === false) return { params: {}, said: 'Read the screen', reads: true, local: async () => `The screen now:\n${renderScreen(await this.readScreen(all), all)}` }
        return { params: {}, said: 'Read the screen', reads: true, local: async () => `The screen says:\n${await this.readText()}` }
      }
      case 'set_clipboard': {
        if (!this.has('clipboard')) throw new ToolFail(missingFeature('clipboard', this.deps.computerName()))
        const text = s(args.text)
        return {
          params: {},
          said: 'Put the text on the clipboard',
          local: async () => {
            this.send('clip.set', { text })
            this.cue('carry', { text })
            return `Put ${quoted(short(text, 60))} on the phone’s clipboard.`
          },
        }
      }
      case 'phone_status':
        return { params: {}, said: 'Read the phone status', local: async () => `Phone status:\n${await this.status()}` }
      case 'run_app_action':
        return this.planAppAction(args)
    }
  }

  async touch(args: Record<string, unknown>): Promise<string> {
    return this.act(this.planTouch(args), args)
  }

  /**
   * type_text. A browser's address bar may not take Enter from accessibility,
   * or take it and do nothing: when it says no, or still holds what was typed
   * with the keyboard up, what was typed is opened directly.
   */
  async type(args: Record<string, unknown>): Promise<string> {
    const plan = this.planType(args)
    const bar = args.submit === true && plan.field && addressBar(plan.field) ? plan.field : undefined
    // With replace false the text went after what the bar held.
    const whole = args.replace === false ? before(bar) + s(args.text) : s(args.text)
    let out: string
    try {
      out = await this.act(plan, args)
    } catch (error) {
      if (bar && enterFailed(error)) return this.openTyped(args.replace === false ? await this.barText(whole) : whole, args)
      throw error
    }
    if (bar && this.stillTyped(whole)) return this.openTyped(whole, args)
    return out
  }

  /** What the focused address bar holds on the screen now, read without changing what the agent was last told; [fallback] when none shows. */
  private async barText(fallback: string): Promise<string> {
    const seen = this.state.seen
    try {
      const screen = await this.readScreen()
      return screen.nodes.find((node) => node.edit && node.focus && addressBar(node))?.text?.trim() || fallback
    } catch (error) {
      if (error instanceof ToolFail) return fallback
      throw error
    } finally {
      this.state.seen = seen
    }
  }

  /** press_key. Enter that an address bar didn't take opens what it holds directly. */
  async pressKey(args: Record<string, unknown>): Promise<string> {
    const bar = [...(this.state.nodes?.values() ?? [])].find((node) => node.edit && node.focus && node.text && addressBar(node))
    try {
      return await this.act(this.planKey(args), args)
    } catch (error) {
      if (args.key === 'enter' && bar?.text && enterFailed(error)) return this.openTyped(bar.text, args)
      throw error
    }
  }

  /** Whether the focused address bar on the screen now still holds [text], so Enter didn't open it. */
  private stillTyped(text: string): boolean {
    const want = text.trim().toLowerCase()
    return [...(this.state.nodes?.values() ?? [])].some((node) => node.edit && node.focus && addressBar(node) && (node.text ?? '').trim().toLowerCase() === want)
  }

  /** What was typed in an address bar, opened as a link: the address itself, or a Google search for it, in the browser on screen. */
  private async openTyped(text: string, args: Record<string, unknown>, pkg = this.state.seen?.pkg): Promise<string> {
    const url = typedAddress(text.trim()) ?? `https://www.google.com/search?q=${encodeURIComponent(text.trim())}`
    const why = `The address bar didn't take Enter, so opened ${short(url, 120)} directly`
    if (this.has(AGENT_DO)) {
      return this.act({ params: { action: 'intent', kind: 'view', url, ...(pkg ? { pkg } : {}) }, said: why }, { settle: args.settle })
    }
    const [, ...screen] = (await this.openLink({ url })).split('\n')
    return [`${why}.`, ...screen].join('\n')
  }

  /** set_value: on the phone in one step; a phone without [AGENT_DO] has its wheel dragged from here, a few rows at a time. */
  async setValue(args: Record<string, unknown>): Promise<string> {
    if (this.has(AGENT_DO)) return this.act(this.planSet(args), args)
    return this.dragWheel(args)
  }

  /**
   * A number wheel set by drags, for a phone that can't step it itself: one
   * row first, to learn which way and how far a row moves it, then as many
   * rows at once as the wheel shows, reading it after each drag.
   */
  private async dragWheel(args: Record<string, unknown>): Promise<string> {
    const value = s(args.value).trim()
    const want = Number(value)
    if (!/^-?\d+$/.test(value)) throw new ToolFail(needsUpdate('set_value'))
    const nodes = () => [...(this.state.nodes?.values() ?? [])]
    let wheel = typeof args.element === 'number' ? this.state.nodes?.get(args.element) : typeof args.text === 'string' ? findNodes(nodes(), args.text)[0] : undefined
    if (!wheel) throw new ToolFail('Say which wheel to set: element (its number on the latest screen) or text (its words).')
    wheel = pickerOf(nodes(), wheel)
    if (!wheel) throw new ToolFail(`That isn't a number wheel. ${needsUpdate('set_value')}`)
    const box = wheel.b
    const label = nodeLabel(wheel)
    let perRow = 0
    // Which way the one-row drags that learn the wheel go: the other way after one that didn't move it (an end of a wheel that doesn't wrap).
    let probeUp = true
    let rowsShown = 3
    const done = async () => `Set ${label} to ${quoted(value)} by dragging it.\n\n${renderScreen(await this.readScreen())}`
    for (let k = 0; k < WHEEL_DRAGS; k++) {
      const read = wheelValue(nodes(), box)
      if (!read) throw new ToolFail(`Can't read what ${label} shows. ${needsUpdate('set_value')}`)
      rowsShown = Math.max(3, read.rows)
      if (read.value === want) return done()
      const rows = perRow ? Math.max(1, Math.min(rowsShown - 1, Math.round(Math.abs(want - read.value) / Math.abs(perRow)))) : 1
      const up = perRow ? (want - read.value > 0) === (perRow > 0) : probeUp
      const height = (box[3] - box[1]) / rowsShown
      const cx = Math.round((box[0] + box[2]) / 2)
      const cy = Math.round((box[1] + box[3]) / 2)
      const half = Math.round((height * rows) / 2)
      const [y1, y2] = up ? [cy + half, cy - half] : [cy - half, cy + half]
      await this.actRequest({ action: 'swipe', x1: cx, y1, x2: cx, y2, ms: WHEEL_ROW_MS * rows }, false)
      await this.sleep(WHEEL_SETTLE_MS)
      await this.readScreen()
      const after = wheelValue(nodes(), box)
      if (!perRow && after) {
        const moved = after.value - read.value
        if (!moved) probeUp = !probeUp
        // A jump further than the rows dragged could move it is the wheel going round from one end to the other: no row size from that.
        else if (Math.abs(moved) <= wheelReach(read, rows, wheel.rng)) perRow = (moved / rows) * (up ? 1 : -1)
      }
    }
    // The last drag may have reached it.
    const now = wheelValue(nodes(), box)
    if (now?.value === want) return done()
    throw new ToolFail(`${label} is at ${now ? now.value : 'a value that can\'t be read'}, could not reach ${value} by dragging. ${needsUpdate('set_value')}`)
  }

  async scroll(args: Record<string, unknown>): Promise<string> {
    return this.act(this.planScroll(args), args, (before) => (before !== undefined && before === this.state.look ? 'Nothing changed: this is probably the end in that direction.' : null))
  }

  async swipe(args: Record<string, unknown>): Promise<string> {
    return this.act(this.planSwipe(args), args)
  }

  /**
   * do_steps: every step checked here as its own tool would check it, then
   * all of them in as few agent.batch calls as the phone's limit allows. The
   * phone runs them in order, with the same checks as one at a time, and
   * stops at the first that fails.
   */
  async steps(raw: Record<string, unknown>[]): Promise<string | ToolResult> {
    const plans: Plan[] = []
    for (const [k, step] of raw.entries()) {
      const { tool: name, ...rest } = step
      const tool = STEP_TOOLS.find((t) => t === name)
      if (!tool) throw new ToolFail(`Step ${k + 1}: "tool" should be one of ${STEP_TOOLS.join(', ')}.`)
      if ('device' in rest) throw new ToolFail(`Step ${k + 1}: device goes on do_steps itself, not on a step.`)
      const checked = checkArgs(BY_NAME.get(tool)!.inputSchema, fixArgs(tool, rest))
      if (!checked.ok) throw new ToolFail(`Step ${k + 1} (${tool}): ${checked.error}`)
      if (tool === 'open_app' && 'background' in checked.args) throw new ToolFail(`Step ${k + 1}: start or end a background run with open_app on its own, then do_steps; every step acts where the run is.`)
      try {
        this.later = k > 0
        const plan = await this.plan(tool, checked.args)
        plans.push(checked.args.settle === false ? { ...plan, params: { ...plan.params, settle: false } } : plan)
      } catch (error) {
        if (error instanceof ToolFail) throw new ToolFail(`Step ${k + 1} (${tool}): ${error.message}`)
        throw error
      }
    }
    // As many whole plans in one agent.batch as the phone takes, counting the taps that go first ([Plan.pre]).
    const limit = this.has(AGENT_DO) ? MAX_STEPS : OLD_MAX_STEPS
    const size = (plan: Plan) => (plan.pre?.length ?? 0) + 1
    const lines: string[] = []
    let reply: Record<string, unknown> = {}
    let tail: string[] | null = null
    let k = 0
    let failed = false
    let followed: AgentScreen | null = null
    // Whether the last step run was the desktop's own read, which already gave the screen's words.
    let readLast = false
    while (k < plans.length && !failed) {
      const own = plans[k]!
      if (own.local) {
        // A step the desktop does itself, between the phone's batches.
        try {
          lines.push(`${k + 1}. ${await own.local()}`)
        } catch (error) {
          if (!(error instanceof ToolFail)) throw error
          lines.push(`${k + 1}. Stopped: ${error.message}`)
          failed = true
          break
        }
        readLast = own.reads === true
        if (readLast) followed = null
        k++
        continue
      }
      readLast = false
      const chunk: Plan[] = []
      for (let count = 0; k + chunk.length < plans.length; ) {
        const next = plans[k + chunk.length]!
        if (next.local) break
        if (chunk.length && count + size(next) > limit) break
        chunk.push(next)
        count += size(next)
        if (next.follow) break
      }
      // Every snap the steps still to come name, so the phone keeps those reads through batches that name none (fresh opens).
      const keep = [...new Set(plans.slice(k).flatMap((p) => [...(p.pre ?? []), p.params]).map((params) => params.snap).filter((snap): snap is number => typeof snap === 'number'))]
      reply = await this.batch(chunk, keep)
      tail = null
      followed = null
      // The screen at the end of this batch: a step with a follow ends its batch, so it is that step's own.
      const shown = reply.screen === undefined || reply.screen === null ? null : parseScreen(reply.screen)
      const results = Array.isArray(reply.steps) ? reply.steps : []
      let at = 0
      for (const plan of chunk) {
        // A plan's own steps first: the first that failed, else its last, says how it went.
        const own = results.slice(at, at + size(plan))
        at += size(plan)
        const result = own.find((r) => typeof r === 'object' && r !== null && typeof (r as { error?: unknown }).error === 'string') ?? (own.length === size(plan) ? own[own.length - 1] : undefined)
        if (typeof result !== 'object' || result === null) {
          failed = true
          break
        }
        const { error, code } = result as { error?: unknown; code?: unknown }
        if (typeof error === 'string') {
          const failure = { code: typeof code === 'string' ? code : 'failed', message: error }
          // Enter that a browser's address bar didn't take: what it holds is opened directly, and the steps after it go on.
          const opened = await this.enterInBatch(plan, failure, reply, k === plans.length - 1)
          if (opened) {
            lines.push(`${k + 1}. ${opened[0]}`)
            tail = opened.slice(1)
            k++
          } else {
            lines.push(`${k + 1}. Stopped: ${explainFailure(failure)}`)
            failed = true
          }
          break
        }
        const line = `${plan.done?.(result as Record<string, unknown>) ?? plan.said}.`
        if (plan.follow && plan.params.settle !== false) {
          // The batch's screen is the one the check starts from and may hand back: its numbers are the ones later taps use.
          if (shown) this.remember(shown)
          const after = await plan.follow(line, shown, true)
          if (CHECKED.test(after.line)) this.cue('done')
          lines.push(`${k + 1}. ${after.line}`)
          followed = after.screen
        } else lines.push(`${k + 1}. ${line}`)
        k++
      }
    }
    if (lines.length < plans.length) {
      const from = lines.length + 1
      lines.push(from === plans.length ? `Step ${from} was not run.` : `Steps ${from} to ${plans.length} were not run.`)
      failed = true
    }
    if (readLast && !failed) {
      // The last step read the screen's words: no second copy of the screen.
    } else lines.push(...(tail ?? (followed ? ['', renderScreen(followed)] : this.screenAfter(await this.refill(reply, true), true).lines)))
    const text = lines.join('\n')
    return failed ? { content: [{ type: 'text', text }], isError: true } : text
  }

  /** One agent.batch of [plans]' steps. */
  private async batch(plans: Plan[], keep: number[] = []): Promise<Record<string, unknown>> {
    try {
      return await this.agent('agent.batch', { steps: plans.flatMap((p) => [...(p.pre ?? []), p.params]), ...(keep.length ? { keep } : {}) })
    } catch (error) {
      if (error instanceof ToolFail && error.failure?.code === 'unsupported' && !/payment and banking/i.test(error.failure.message)) {
        throw new ToolFail("CalmOS on this phone can't run several steps in one call yet. Do them one at a time with the single tools, and ask the person to update CalmOS on the phone.")
      }
      throw error
    }
  }

  /**
   * A do_steps type step stopped because a browser's address bar didn't take
   * Enter: what the bar holds is opened directly, as type_text does. Its
   * answer's lines, the screen after it used only when it was the [last]
   * step; null when that isn't what stopped the step, or opening it failed.
   */
  private async enterInBatch(plan: Plan, failure: { code: string; message: string }, reply: Record<string, unknown>, last: boolean): Promise<string[] | null> {
    const { action, submit, text, replace } = plan.params
    if (action !== 'type' || submit !== true || !/didn.t take Enter/i.test(failure.message)) return null
    const screen = reply.screen === undefined || reply.screen === null ? null : parseScreen(reply.screen)
    const bar = screen?.nodes.find((node) => node.edit && node.focus && addressBar(node))
    if (!bar && !(plan.field && addressBar(plan.field))) return null
    const typed = replace === false ? bar?.text?.trim() || before(plan.field) + s(text) : s(text)
    const seen = this.state.seen
    try {
      const out = (await this.openTyped(typed, { settle: true }, screen?.pkg ?? seen?.pkg)).split('\n')
      // With steps still to go, the screen at the end is told against what the agent last saw.
      if (!last) this.state.seen = seen
      return out
    } catch (error) {
      if (error instanceof ToolFail) return null
      throw error
    }
  }

  async apps(fresh = false): Promise<PhoneApp[]> {
    const kept = this.state.apps
    if (!fresh && kept && kept.session === this.phone.session && this.now() - kept.at < APPS_FRESH_MS) return kept.list
    const apps = parseApps((await this.request('apps.list', {})).apps)
    this.state.apps = { session: this.phone.session, at: this.now(), list: apps }
    return apps
  }

  /**
   * open_app. A calculator keeps its last sum even through a fresh start, so
   * when one asked for fresh still shows old input, its Clear button is
   * pressed and the cleared screen returned.
   */
  async openApp(query: string, settle: boolean, fresh = false, background?: boolean): Promise<string> {
    const plan = await this.planOpen(query, fresh)
    if (background === false && this.state.hidden) await this.endBackground()
    const made = background === true ? await this.startBackground() : false
    let reply: Record<string, unknown>
    try {
      reply = await this.refill(await this.agent('agent.open', { pkg: plan.pkg, settle, ...(fresh ? { fresh: true } : {}) }), settle)
    } catch (error) {
      // A hidden display made for this call goes again when its app couldn't open there.
      if (made) await this.endBackground().catch(() => {})
      throw error
    }
    const said = this.state.hidden ? `In the background, on a hidden display: ${plan.done?.(reply) ?? plan.said}` : plan.done?.(reply) ?? plan.said
    const out = this.afterAct(said, reply, settle, () => this.leftover(fresh))
    if (!fresh || !settle || !isKind(plan.pkg, 'calculator')) return out
    const cleared = await this.clearSum(`${plan.said}.`)
    return cleared ? `${cleared.line}\n\n${renderScreen(cleared.screen)}` : out
  }

  /**
   * A background run for this agent: the phone makes (or keeps) its hidden display, and every call after names it.
   * True when this call made it.
   */
  private async startBackground(): Promise<boolean> {
    const info = await this.start()
    if (!info.acts.includes(BACKGROUND_ACT)) throw new ToolFail(`CalmOS on ${this.phone.name} is too old for background runs. Ask the person to update it, or work on the phone's screen.`)
    if (this.deps.runs?.current(this.agentKey())) throw new ToolFail("Your Dev Mode run's calls act on its test display already. Finish it with dev_finish before a background run.")
    if (this.state.hidden) {
      // Still open on the phone? It may have moved onto the person's screen (a hand-off tapped) or ended.
      const now = await this.agent('agent.hidden', { op: 'status', agent_key: this.agentKey() }).catch(() => undefined)
      if (now?.open === true && n(now.id) === this.state.hidden?.display) return false
      this.forgetBackground()
    }
    const reply = await this.agent('agent.hidden', { op: 'open', agent_key: this.agentKey() })
    const display = n(reply.id)
    if (!display) throw new ToolFail(`${this.phone.name} didn't make a hidden display. Work on the phone's screen instead.`)
    this.state.hidden = { display }
    this.state.nodes = undefined
    this.state.seen = undefined
    return true
  }

  /** Ends this agent's background run; its app's hidden screen goes with it (the app keeps running). Nothing to end is fine. */
  private async endBackground(): Promise<void> {
    if (!this.state.hidden) return
    try {
      await this.agent('agent.hidden', { op: 'close', agent_key: this.agentKey() })
    } catch (error) {
      // A run the phone had already ended is gone (agent() forgot it); any other failure leaves it open, to try again.
      if (this.state.hidden) throw error
    }
    this.forgetBackground()
  }

  private forgetBackground() {
    this.state.hidden = undefined
    this.state.nodes = undefined
    this.state.seen = undefined
  }

  /** The background tool: status, show (its app onto the person's screen) or end. */
  async background(action: string): Promise<string> {
    if (!this.state.hidden) {
      return action === 'end' ? 'No background run to end.' : "No background run of yours is open, so your calls act on the phone's screen. open_app with background true starts one, when the person asked for it done in the background."
    }
    switch (action) {
      case 'end':
        await this.endBackground()
        return "Ended your background run: its app's hidden screen closed (the app itself keeps running), and your calls act on the phone's screen now."
      case 'show': {
        const reply = await this.agent('agent.hidden', { op: 'show', agent_key: this.agentKey() })
        this.forgetBackground()
        const app = s(reply.label) || s(reply.pkg) || 'The app'
        return `${app} is on the person's screen now, as you left it, and your calls act on the phone's screen. For a step that's theirs, call hand_off, then wait_for with until "person".`
      }
      default: {
        const reply = await this.agent('agent.hidden', { op: 'status', agent_key: this.agentKey() })
        if (reply.open !== true) {
          this.state.hidden = undefined
          return reply.moved === true ? "Your background run's app was moved onto the person's screen, so your calls act there now." : "Your background run has ended, so your calls act on the phone's screen."
        }
        const pkg = s(reply.pkg)
        return `Your background run is open on hidden display ${n(reply.id)}${pkg ? `, with ${pkg} on it` : ''}. Your calls act there until background end (or show, to hand its app to the person).`
      }
    }
  }

  /** Opens [pkg] by its package name, from its first screen where the phone can (Dev Mode's test apps). */
  async openPackage(pkg: string): Promise<string> {
    const fresh = this.acts('fresh')
    const reply = await this.refill(await this.agent('agent.open', { pkg, settle: true, ...(fresh ? { fresh: true } : {}) }), true)
    return this.afterAct(`Opened ${pkg}${fresh ? ' from its first screen' : ''}`, reply, true, () => this.leftover(fresh))
  }

  /** A calculator's old sum, on the last screen read, cleared with its Clear button; null when there is none to clear. [line] is the open's own line. */
  private async clearSum(line: string): Promise<{ line: string; screen: AgentScreen } | null> {
    if (!this.oldInput() || !this.keypad()) return null
    const clear = this.clearButton()
    if (!clear) return null
    await this.act(this.planTouch({ element: clear.i }), { settle: false })
    const screen = await this.readScreen()
    const still = this.oldInput()
    const said = `${line.replace(/\.$/, '')}. Its old sum survived the restart, so I pressed ${nodeLabel(clear)}.`
    return { line: still ? `${said} It still holds ${quoted(short(still.text!, 60))}: type over it with type_text.` : `${said} It is clear now.`, screen }
  }

  /** A text field on the last screen that holds old input, such as a sum or a search. */
  private oldInput(): ScreenNode | undefined {
    return [...(this.state.nodes?.values() ?? [])].find(
      (node) => node.edit && !node.pw && node.text?.trim() && node.text !== node.hint && !addressBar(node) && !/^(https?:\/\/|www\.)\S+$/i.test(node.text.trim()),
    )
  }

  /** Whether the last screen has a calculator's keypad: at least 8 of the keys 0 to 9 as buttons. Clear is pressed only there. */
  private keypad(): boolean {
    const digits = new Set<string>()
    for (const node of this.state.nodes?.values() ?? []) {
      const key = (node.text || node.desc || '').trim()
      if (node.click && !node.edit && /^[0-9]$/.test(key)) digits.add(key)
    }
    return digits.size >= 8
  }

  /** A calculator's Clear (C, AC, CLR) button on the last screen. */
  private clearButton(): ScreenNode | undefined {
    return [...(this.state.nodes?.values() ?? [])].find((node) => node.click && !node.dis && !node.edit && CLEAR.test((node.desc || node.text || '').trim()))
  }

  /** A note when the app opened on a text field that still holds old input. [fresh] says fresh was asked for already, so it isn't offered again. */
  private leftover(fresh = false): string | null {
    const old = this.oldInput()
    if (!old) return null
    const where = `[${old.i}] holds ${quoted(short(old.text!, 60))}`
    const replace = `type_text with element ${old.i} replaces it`
    if (!fresh) return `It opened on old input: ${where}. ${replace}, or open_app again with fresh: true.`
    if (this.acts('fresh')) return `The app kept old input through the restart: ${where}. ${replace}.`
    return `It opened on old input: ${where}. ${replace}.`
  }

  /**
   * wait: up to [ms], or until [until] shows. A phone that waits itself
   * (agentWait) watches its own screen and answers once, so the screen
   * crosses the link once at the end; an older one is read again and again,
   * less often the longer it takes.
   */
  async wait(ms: number, until: string | null): Promise<string> {
    const start = this.now()
    if (!until) {
      await this.sleep(ms)
      return `Waited ${ms} ms.\n\n${renderScreen(await this.readScreen())}`
    }
    const found = (screen: AgentScreen, waited: number) => `${quoted(until)} is on screen${waited >= 50 ? ` after ${Math.round(waited)} ms` : ''}.\n\n${renderScreen(screen)}`
    const missed = (screen: AgentScreen) => `${quoted(until)} did not show within ${ms} ms.\n\n${renderScreen(screen)}`
    if (this.phone.features.includes('agentWait')) {
      const met = await this.waitOnPhone(until, ms)
      if (met !== null) {
        const waited = this.now() - start
        const screen = await this.readScreen()
        // Newer phones match as screenHas does (text, description, hint or id, case and accents ignored);
        // an older one matched only text and descriptions, so either is enough.
        return met || screenHas(screen, until) ? found(screen, waited) : missed(screen)
      }
    }
    let step = WAIT_STEP_MS
    for (;;) {
      const screen = await this.readScreen()
      const waited = this.now() - start
      if (screenHas(screen, until)) return found(screen, waited)
      // The whole budget is used: the last sleep is what is left of it, and a last read follows.
      if (waited >= ms) return missed(screen)
      await this.sleep(Math.min(step, ms - waited))
      step = Math.min(WAIT_STEP_MAX_MS, step * 2)
    }
  }

  /** agent.wait for [text] on the phone, for up to [ms]: whether it showed, or null when this phone can't wait for text after all. */
  private async waitOnPhone(text: string, ms: number): Promise<boolean | null> {
    try {
      const reply = await this.agent('agent.wait', { until: 'text', text, ms: Math.max(300, Math.min(WAIT_PHONE_MS, ms)) })
      return reply.met === true
    } catch (error) {
      if (error instanceof ToolFail && error.failure?.code === 'unsupported') return null
      throw error
    }
  }

  /** hand_off: the person gets the step on the phone, with Done and Cancel. */
  async handOff(reason: string, doneWhenGone: string | null): Promise<string> {
    this.checkSecret(reason)
    const reply = await this.agent('agent.handoff', { reason: short(reason, 160), ...(doneWhenGone ? { until_gone: short(doneWhenGone, 160) } : {}) })
    const watch =
      reply.anchor === 'field' ? 'until the field on screen is gone' : reply.anchor === 'words' ? 'until those words are gone' : reply.anchor === 'screen' ? 'until the screen changes' : 'until they tap Done'
    return `The phone is showing the person: ${quoted(short(reason, 160))}. Call wait_for with until "person"; it waits ${watch}, or for Done or Cancel. Leaving the app doesn't count.`
  }

  /** wait_for: agent.wait on the phone in turns of up to WAIT_PHONE_MS, for up to WAIT_CALL_MS a call and timeoutS in all. */
  async waitFor(until: string, app: string | null, text: string | null, timeoutS: number): Promise<string> {
    if ((until === 'text' || until === 'gone') && !text) throw new ToolFail(`Say which text to wait for.`)
    if (until === 'open' && !app) throw new ToolFail('Say which app to wait for.')
    const target = app?.trim() ?? ''
    const pkg = /^[a-z][\w]*(\.[\w]+)+$/i.test(target) ? target : ''
    const params: Record<string, unknown> = { until, ...(pkg ? { pkg } : target ? { name: target } : {}), ...(text ? { text } : {}) }
    const what = waitWhat(until, target, text)
    const key = JSON.stringify(params)
    const start = this.now()
    const kept = this.state.waiting
    const since = kept && kept.key === key ? kept.since : start
    this.state.waiting = { key, since }
    const end = Math.min(start + WAIT_CALL_MS, since + timeoutS * 1000)
    for (;;) {
      const ms = Math.min(WAIT_PHONE_MS, end - this.now())
      if (ms < 300) break
      const reply = await this.agent('agent.wait', { ...params, ms })
      if (reply.met === true) {
        this.state.waiting = undefined
        const said = s(reply.what)
        const after = seconds(this.now() - since)
        if (said === NOTHING_HANDED) return 'Nothing is waiting on the person. Read the screen and go on.'
        if (reply.why === 'cancelled') return `The person cancelled the step after ${after}. Ask them how they want to go on; don't do it another way.`
        if (reply.why === 'changed') return `The screen moved on after ${after}: ${said}. Read the screen to check the step is done, then go on.`
        return `Done: ${said || what}, after ${after}. Go on with the task.`
      }
      if (this.now() >= end) break
    }
    const total = this.now() - since
    if (total >= timeoutS * 1000) {
      this.state.waiting = undefined
      return `Still not done after ${seconds(total)}. Ask the person whether they're on it, then call wait_for again if they are.`
    }
    return `Still waiting for ${what} (${seconds(total)} so far). Call wait_for again with the same arguments.`
  }

  async find(query: string): Promise<string> {
    const screen = await this.readScreen()
    const found = findNodes(screen.nodes, query)
    const app = screen.app || screen.pkg
    if (!found.length)
      return `Nothing on screen${app ? ` in ${app}` : ''} matches ${quoted(query)}. It may be further down (scroll), behind a menu, or drawn as a picture (screenshot).`
    return [`${found.length === 1 ? '1 element matches' : `${found.length} elements match`} ${quoted(query)}${app ? ` in ${app}` : ''}:`, ...found.map((node) => nodeLine(node))].join('\n')
  }

  async screenshot(maxSize: number): Promise<ToolResult> {
    const info = await this.start()
    if (!info.screenshot) throw new ToolFail('Screenshots need Android 11 or newer on the phone. Use read_screen instead.')
    const data = await this.agent('agent.screenshot', { maxSize, quality: 70 })
    const image = s(data.data)
    if (!image) throw new ToolFail('The phone sent no picture. Try again, or use read_screen.')
    const w = n(data.w)
    const h = n(data.h)
    const known = this.state.size ?? (info.w && info.h ? { w: info.w, h: info.h } : null)
    const lines = [`Screenshot, ${w}×${h} pixels.`]
    if (known && w && h) {
      const long = Math.max(known.w, known.h)
      const shortSide = Math.min(known.w, known.h)
      const real = w >= h ? { w: long, h: shortSide } : { w: shortSide, h: long }
      const scale = real.w / w
      this.state.shot = { w, h, scale }
      this.state.size = real
      lines[0] = `Screenshot, ${w}×${h} pixels, of the ${real.w}×${real.h} screen.`
      if (Math.abs(scale - 1) > 0.001) lines.push(`To act on what you see here, pass its position with coords "screenshot", or multiply by ${Number(scale.toFixed(4))} for screen pixels.`)
    } else {
      this.state.shot = undefined
    }
    if (data.blank === true) lines.push("This hidden display drew black, which an app that blocks screenshots does there. read_screen still reads it.")
    return { content: [{ type: 'image', data: image, mimeType: s(data.mime) || 'image/jpeg' }, { type: 'text', text: lines.join(' ') }] }
  }

  // ---- the rest ----

  async notifications(): Promise<Record<string, unknown>[]> {
    return list((await this.request('notif.list', {})).items).sort((a, b) => n(b.time) - n(a.time))
  }

  async notification(key: string): Promise<Record<string, unknown>> {
    const found = (await this.notifications()).find((item) => s(item.key) === key)
    if (!found) throw new ToolFail('No notification has that key now. Call list_notifications for the current ones.')
    return found
  }

  /**
   * dismiss_notification: the key checked first (notif.dismiss is sent with no
   * answer, so a wrong key would say nothing), then the list read again to
   * say whether it went: an app can keep an ongoing one.
   */
  async dismissNotification(key: string): Promise<string> {
    await this.notification(key)
    this.send('notif.dismiss', { key })
    await this.sleep(DISMISS_WAIT_MS)
    if ((await this.notifications()).some((item) => s(item.key) === key)) {
      throw new ToolFail('Asked the phone to clear it, but it still shows: its app keeps it, as with an ongoing one. Use open_notification or the app instead.')
    }
    return 'Dismissed.'
  }

  notificationsText(items: Record<string, unknown>[]): string {
    if (!items.length) return 'No notifications.'
    const now = this.now()
    return items
      .map((item) => {
        const head = `key=${s(item.key)} · ${s(item.appName) || s(item.pkg)} · ${ago(n(item.time), now)}${item.canReply === true ? ' · can reply' : ''}`
        const lines = [head]
        const title = s(item.title)
        const text = s(item.text)
        if (title || text) lines.push(`  ${[title, text].filter(Boolean).map((t) => short(t, 300)).join(': ')}`)
        for (const m of list(item.messages).slice(-3)) lines.push(`  ${s(m.sender) || '?'}: ${short(s(m.text), 200)}`)
        const actions = list(item.actions)
        if (actions.length) lines.push(`  buttons: ${actions.map((a) => `${s(a.id)} ${quoted(s(a.title))}`).join(', ')}`)
        return lines.join('\n')
      })
      .join('\n')
  }

  async status(): Promise<string> {
    const info = await this.start()
    const lines = [`Phone: ${this.phone.name}, connected.`]
    const android = androidLine(info)
    if (android) lines.push(`${android}.`)
    if (this.phone.features.includes('device')) {
      try {
        const d = await this.phone.request('device.status', {}, timeoutFor('device.status'))
        lines.push(`Battery ${n(d.battery)}%${d.charging === true ? ', charging' : ''}. Ringer ${s(d.ringer) || 'unknown'}. Do not disturb ${d.dnd === true ? 'on' : 'off'}.`)
      } catch {}
    }
    const screen = this.state.size ?? (info.w && info.h ? { w: info.w, h: info.h } : null)
    lines.push(`Screen control: on${screen ? `, ${screen.w}×${screen.h}` : ''}; screenshots ${info.screenshot ? 'yes' : 'no (needs Android 11)'}.`)
    lines.push(
      this.has(AGENT_DO)
        ? 'Direct tools (set_timer, web_search, directions, create_note, set_value…): yes.'
        : 'Direct tools (set_timer, web_search, directions, create_note, set_value…): need a newer CalmOS on the phone.',
    )
    const computer = this.deps.computerName()
    const groups: [string, string][] = [
      ['notifications', 'notifications'],
      ['sms', 'texts'],
      ['calls', 'calls and contacts'],
      ['calllog', 'call history'],
      ['phonefiles', 'files'],
      ['photos', 'photos'],
      ['media', 'music'],
      ['device', 'Do not disturb and ringing'],
      ['launcher', 'volume'],
      ['apps', 'app list'],
      ['clipboard', 'clipboard'],
      ['links', 'links'],
    ]
    const on = groups.filter(([f]) => this.phone.features.includes(f))
    const off = groups.filter(([f]) => !this.phone.features.includes(f))
    if (on.length) lines.push(`Also works: ${on.map(([, label]) => label).join(', ')}.`)
    if (off.length) lines.push('Off for this computer:', ...off.map(([f]) => `- ${missingFeature(f, computer)}`))
    return lines.join('\n')
  }
}

/**
 * Runs one tools/call for one agent. Phone failures and bad arguments come
 * back as the tool's error, for the agent to read and correct.
 */
export async function callTool(name: string, rawArgs: unknown, agent: { id?: string; name: string; state: AgentState; app?: AgentAppId }, deps: ToolDeps): Promise<ToolResult> {
  const fail = (text: string): ToolResult => ({ content: [{ type: 'text', text }], isError: true })
  const tool = BY_NAME.get(name)
  if (!tool) return fail(`There is no tool "${name}".`)
  const checked = checkArgs(tool.inputSchema, fixArgs(name, rawArgs))
  if (!checked.ok) return fail(checked.error)
  const phones = phonesOf(deps)
  if (tool.local) return { content: [{ type: 'text', text: tool.local(checked.args, agent.state, phones) }] }
  const pick = pickPhone(phones, s(checked.args.device), agent.state.phoneId)
  if ('fail' in pick) return fail(pick.fail)
  const phone = pick.phone
  const id = phoneId(phone)
  if (agent.state.phoneId !== id) {
    // Another phone: what this agent knew of the last one's screen no longer holds.
    const old = agent.state.phoneId ? phones.find((p) => phoneId(p) === agent.state.phoneId) : undefined
    if (old) void endAgent({ name: agent.name, state: { ...agent.state } }, old)
    for (const key of Object.keys(agent.state)) delete (agent.state as Record<string, unknown>)[key]
    agent.state.phoneId = id
  }
  if (!phone.connected) return fail(`${phone.name} isn't connected to CalmOS on this computer. Ask the person to open CalmOS on the phone and check it shows as connected.`)
  if (!phone.features.includes('agent')) return fail(agentsOff(phone.name, deps.computerName()))
  if (tool.needs === AGENT_DO && !phone.features.includes(AGENT_DO)) return fail(needsUpdate(name))
  if (tool.needs && !phone.features.includes(tool.needs)) return fail(missingFeature(tool.needs, deps.computerName()))
  // A run another agent's start ended while this agent was quiet: said once, instead of acting on a screen it no longer has.
  const dropped = name === 'dev_start' ? undefined : deps.runs?.takeDropped(agent.id ?? agent.name)
  if (dropped) return fail(dropped)
  const turn = new Turn(phone, agent.state, agent.name, deps, name, agent.app, agent.id)
  // The run as the call starts: a step that ends after dev_finish and a new dev_start isn't put in the new run.
  const run = deps.runs?.current(agent.id ?? agent.name)
  const result = await (async (): Promise<ToolResult> => {
    try {
      await turn.start()
      const out = await tool.run(turn, checked.args)
      return typeof out === 'string' ? { content: [{ type: 'text', text: out }] } : out
    } catch (error) {
      if (error instanceof ToolFail) return fail(error.message)
      return fail(explainFailure(failureOf(error)))
    }
  })()
  // A Dev Mode run under way records every call but its own start and checks, which record themselves.
  if (name !== 'dev_start' && name !== 'dev_check' && name !== 'dev_finish') run?.step(name, checked.args, result, (deps.now ?? Date.now)())
  return result
}

/** Every phone the tools may use. */
export function phonesOf(deps: ToolDeps): PhonePort[] {
  if (deps.phones) return deps.phones()
  const one = deps.phone?.()
  return one ? [one] : []
}

/** Tells the phone this agent is done, when it has a session on the connection that is up now. */
export async function endAgent(agent: { name: string; state: AgentState }, phone: PhonePort | null | undefined): Promise<void> {
  const started = agent.state.started
  agent.state.started = undefined
  if (!started || !phone?.connected || started.session !== phone.session) return
  try {
    await phone.request('agent.end', { agent: agent.name }, timeoutFor('agent.end'))
  } catch {}
}

/** The phone [state] last used, to end its session there. */
export function phoneFor(state: AgentState, phones: readonly PhonePort[]): PhonePort | undefined {
  return phones.find((p) => phoneId(p) === state.phoneId) ?? (phones.length === 1 ? phones[0] : undefined)
}
