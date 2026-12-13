// The bar's rows: what the phone mirror store in main sends the bar (BarData),
// the actions main runs for a row (BarAction), and the providers that turn the
// data into palette rows. Pure, so the bar window, main and tests share it.

import type { OsName, PathKind, View } from './bridge'
import type { CallState, DeepState, DeviceStatus, Feature, MediaAction, PhoneApp, ProfileState, Ringer, SyncKind } from './protocol'
import { LAUNCHER_SCREENS, MENU_LABEL, type LauncherScreen } from './launcher'
import { fold } from './textmatch'
import { emptyMemory, type PaletteEntry, type PaletteMemory, type PaletteProvider, type QueryProvider } from './palette'
import { calculate, type Rates } from './barcalc'

// ---- data from main ------------------------------------------------------------

export interface BarPhone {
  id: string
  name: string
  connected: boolean
  path: PathKind | null
  relayed: boolean
  /** What the phone lists for this computer; while it is away, what it listed last. */
  features: Feature[]
  lastSeen: number | null
  /** While away: when the next dial is due. */
  nextTry: number | null
}

export interface BarTask {
  id: string
  text: string
  done: boolean
  date?: string
}

/** Everything the bar searches, as one message from main (main/barmirror.ts). */
export interface BarData {
  os: OsName
  /** The phone the bar acts on; null with none paired. */
  phone: BarPhone | null
  device: DeviceStatus | null
  /** When the device status last came, for "as of 12 min ago". */
  deviceAt: number
  deep: DeepState | null
  media: { playing: boolean; title?: string; artist?: string; appName?: string } | null
  mediaAt: number
  profile: ProfileState | null
  /** The last sign-in code, only while fresh (10 minutes). Never written to disk. */
  otp: { code: string; appName: string; time: number } | null
  /** Find my phone is ringing it, as far as this computer knows. */
  ringing: boolean
  call: CallState | null
  apps: PhoneApp[]
  screenTime: { minutes: number; top: { label: string; minutes: number }[]; at: number } | null
  /** Notifications in the phone's shade now. */
  notifications: number
  tasks: BarTask[]
  notes: { id: string; text: string }[]
  habits: { id: string; name: string; doneToday: boolean }[]
  chats: { id: string; title: string; updated: number }[]
  lastPhoto: { id: string; name: string; time: number } | null
  rates: Rates | null
  memory: PaletteMemory
}

export const emptyBarData = (os: OsName): BarData => ({
  os,
  phone: null,
  device: null,
  deviceAt: 0,
  deep: null,
  media: null,
  mediaAt: 0,
  profile: null,
  otp: null,
  ringing: false,
  call: null,
  apps: [],
  screenTime: null,
  notifications: 0,
  tasks: [],
  notes: [],
  habits: [],
  chats: [],
  lastPhoto: null,
  rates: null,
  memory: emptyMemory(),
})

// ---- actions main runs -------------------------------------------------------------

export type BarAction =
  | { do: 'ring'; on: boolean }
  | { do: 'dnd'; on: boolean }
  | { do: 'ringer'; mode: Ringer }
  | { do: 'deepStart'; minutes: 25 | 50 | 90; goal?: string }
  | { do: 'deepEnd' }
  | { do: 'camera'; mode: 'photo' | 'document' }
  | { do: 'volume'; step: 1 | -1 }
  | { do: 'media'; action: MediaAction }
  | { do: 'profile'; id: string }
  /** [mirror]: the phone screen comes up with it. */
  | { do: 'app'; pkg: string; shortcutId?: string; mirror: boolean }
  | { do: 'launcher'; screen: LauncherScreen }
  | { do: 'view'; view: View }
  | { do: 'mirror' }
  | { do: 'sendClipboard' }
  | { do: 'sendFinder' }
  | { do: 'copyCode' }
  | { do: 'lastPhoto' }
  | { do: 'clipLink' }
  /** A notification from the history: on the phone while it is still there, else in History with [search]. */
  | { do: 'notif'; phoneId: string; pkg: string; title: string; time: number; search: string; here?: boolean }
  | { do: 'list'; kind: SyncKind }
  | { do: 'chat'; chatId?: string }
  | { do: 'task'; text: string; date: string; time?: string }
  | { do: 'spend'; amount: number; note?: string }
  | { do: 'habit'; id: string }
  | { do: 'copy'; text: string }
  | { do: 'answerCall' }
  | { do: 'declineCall' }

/** What came of a row: [msg] says it in the bar's status line; [stay] keeps the bar open. */
export interface BarOutcome {
  ok: boolean
  msg?: string
  stay?: boolean
}

// ---- rows ------------------------------------------------------------------------

/** The glyphs rows draw when they have no app icon. */
export type BarGlyph =
  | 'ring'
  | 'dnd'
  | 'ringer'
  | 'deep'
  | 'camera'
  | 'scan'
  | 'volume'
  | 'media'
  | 'profile'
  | 'page'
  | 'phone'
  | 'screen'
  | 'clipboard'
  | 'file'
  | 'code'
  | 'photo'
  | 'link'
  | 'notification'
  | 'note'
  | 'task'
  | 'chat'
  | 'spend'
  | 'habit'
  | 'calc'
  | 'battery'
  | 'time'
  | 'call'
  | 'ponshi'
  | 'pin'
  | 'copy'
  | 'hide'

export type RowIcon = { app: string; label: string } | { glyph: BarGlyph }

export interface RowAction {
  label: string
  action: BarAction
}

export interface BarRow {
  /** What Enter does; none for rows the bar runs itself (Ponshi, a row action). */
  run: RowAction | null
  /** Option or Alt+Enter. */
  alt?: RowAction
  /** Cmd or Ctrl+Enter. */
  third?: RowAction
  icon: RowIcon
  /** Tab opens the app's shortcuts. */
  shortcuts?: { pkg: string; label: string }
  /** What Copy in the row's actions copies, when not its title. */
  value?: string
  /** For rows the bar runs itself. */
  local?: 'ponshi' | 'choice' | 'rowAction'
  /** The phone the app icon comes from, when not the bar's own (a notification from another phone). */
  phoneId?: string
}

export type BarEntry = PaletteEntry<BarRow>

const MINUTE = 60_000
/** A sign-in code can be copied this long after it came. */
export const CODE_FRESH_MS = 10 * MINUTE
/** After this, Find my phone's row stops offering Stop ringing. */
export const RING_SHOWN_MS = 2 * MINUTE

/** Whether the phone lists [feature]; with none paired, nothing does. */
export const lists = (data: BarData, feature: Feature) => !!data.phone && data.phone.features.includes(feature)

/** "as of 12 min ago" for a value read while the phone was here. */
export function asOf(at: number, now: number): string {
  if (!at) return ''
  const minutes = Math.round((now - at) / MINUTE)
  if (minutes < 1) return 'as of just now'
  if (minutes < 60) return `as of ${minutes} min ago`
  const hours = Math.round(minutes / 60)
  return hours < 24 ? `as of ${hours} h ago` : 'as of a while ago'
}

export function minutesText(minutes: number): string {
  const m = Math.round(minutes)
  if (m < 60) return `${m} min`
  const h = Math.floor(m / 60)
  const rest = m % 60
  return rest ? `${h} h ${rest} min` : `${h} h`
}

/** "Interior Designer" to "I": a letter for rows with no picture yet. */
export const letterOf = (label: string) => (label.trim()[0] ?? '?').toUpperCase()

const command = (
  id: string,
  title: string,
  keywords: string,
  glyph: BarGlyph,
  run: RowAction,
  more: Partial<Omit<BarEntry, 'data'>> & { alt?: RowAction; third?: RowAction; value?: string } = {},
): BarEntry => {
  const { alt, third, value, ...rest } = more
  return { id, kind: 'command', title, keywords, onPhone: true, fill: title, ...rest, data: { run, alt, third, value, icon: { glyph } } }
}

/** CalmOS's own pages, opened in the main window. These work without the phone. */
const PAGES: { view: View; title: string; keywords: string }[] = [
  { view: 'home', title: 'Home', keywords: 'calmos start' },
  { view: 'notifications', title: 'Notifications', keywords: 'calmos history' },
  { view: 'messages', title: 'Messages', keywords: 'calmos texts sms' },
  { view: 'calls', title: 'Calls', keywords: 'calmos phone dial' },
  { view: 'photos', title: 'Photos', keywords: 'calmos pictures gallery' },
  { view: 'files', title: 'Files', keywords: 'calmos phone files' },
  { view: 'apps', title: 'Apps', keywords: 'calmos' },
  { view: 'lists', title: 'Lists', keywords: 'calmos tasks notes habits spends' },
  { view: 'chats', title: 'Chats', keywords: 'calmos ponshi assistant' },
  { view: 'time', title: 'Screen time', keywords: 'calmos usage' },
  { view: 'settings', title: 'Settings', keywords: 'calmos preferences options' },
]

/** Phone actions, inline answers and moves between the two devices. */
export function commandRows(data: BarData, now: number): BarEntry[] {
  const out: BarEntry[] = []
  const has = (feature: Feature) => lists(data, feature)
  const here = !!data.phone?.connected
  const stale = (at: number) => (here ? '' : asOf(at, now))
  const join = (...parts: (string | undefined | false)[]) => parts.filter(Boolean).join(', ')

  if (has('device')) {
    out.push(
      data.ringing
        ? command('cmd:ring', 'Stop ringing', 'ring find phone locate stop', 'ring', { label: 'Stop', action: { do: 'ring', on: false } })
        : command('cmd:ring', 'Ring my phone', 'find locate lost where', 'ring', { label: 'Ring', action: { do: 'ring', on: true } }),
    )
    const dnd = !!data.device?.dnd
    out.push(command('cmd:dnd', dnd ? 'Do not disturb off' : 'Do not disturb on', 'dnd quiet focus silence', 'dnd', { label: dnd ? 'Turn off' : 'Turn on', action: { do: 'dnd', on: !dnd } }))
    const ringer = data.device?.ringer
    const ringers: { mode: Ringer; title: string; keywords: string }[] = [
      { mode: 'normal', title: 'Ringer on', keywords: 'ring sound loud normal ringer' },
      { mode: 'vibrate', title: 'Vibrate', keywords: 'ringer buzz' },
      { mode: 'silent', title: 'Silent', keywords: 'ringer mute quiet' },
    ]
    for (const r of ringers) {
      out.push(command(`cmd:ringer:${r.mode}`, r.title, r.keywords, 'ringer', { label: 'Set', action: { do: 'ringer', mode: r.mode } }, { detail: ringer === r.mode ? 'Now' : undefined }))
    }
    const d = data.device
    if (d) {
      const value = `${d.battery}%${d.charging ? ', charging' : ''}`
      out.push({
        id: 'answer:battery',
        kind: 'answer',
        title: `Battery ${value}`,
        detail: join(data.phone?.name, stale(data.deviceAt)),
        keywords: 'battery charge power level',
        onPhone: false,
        data: { run: { label: 'Copy', action: { do: 'copy', text: value } }, icon: { glyph: 'battery' }, value },
      })
    }
  }
  if (has('device') && has('launcher')) {
    out.push(command('cmd:volume:up', 'Volume up', 'louder sound media', 'volume', { label: 'Up', action: { do: 'volume', step: 1 } }))
    out.push(command('cmd:volume:down', 'Volume down', 'quieter softer sound media', 'volume', { label: 'Down', action: { do: 'volume', step: -1 } }))
  }
  if (has('deep')) {
    if (data.deep?.active) {
      const left = data.deep.endsAt ? Math.max(0, Math.ceil((data.deep.endsAt - now) / MINUTE)) : null
      out.push(
        command('cmd:deepEnd', 'End deep mode', 'deep focus stop finish', 'deep', { label: 'End', action: { do: 'deepEnd' } }, {
          detail: join(left !== null && `${minutesText(left)} left`, data.deep.goal),
        }),
      )
    } else {
      for (const minutes of [25, 50, 90] as const) {
        out.push(
          command(`cmd:deep:${minutes}`, `Deep mode ${minutes} min`, 'deep focus start', 'deep', { label: 'Start', action: { do: 'deepStart', minutes } }, { fill: `deep ${minutes} ` }),
        )
      }
    }
  }
  if (has('camera')) {
    out.push(command('cmd:photo', 'Take a photo', 'camera picture snap shot', 'camera', { label: 'Take', action: { do: 'camera', mode: 'photo' } }))
    out.push(command('cmd:scan', 'Scan a document', 'camera paper page receipt', 'scan', { label: 'Scan', action: { do: 'camera', mode: 'document' } }))
  }
  if (has('media')) {
    const m = data.media
    out.push(
      command('cmd:media:play', m?.playing ? 'Pause' : 'Play', 'music media song resume stop', 'media', { label: m?.playing ? 'Pause' : 'Play', action: { do: 'media', action: m?.playing ? 'pause' : 'play' } }, {
        detail: m?.title ? join(m.title, m.artist) : undefined,
      }),
    )
    out.push(command('cmd:media:next', 'Next track', 'music media song skip', 'media', { label: 'Next', action: { do: 'media', action: 'next' } }))
    out.push(command('cmd:media:prev', 'Previous track', 'music media song back', 'media', { label: 'Back', action: { do: 'media', action: 'prev' } }))
    if (m?.title) {
      const value = join(m.title, m.artist)
      out.push({
        id: 'answer:playing',
        kind: 'answer',
        title: `${m.playing ? 'Playing' : 'Paused'}: ${value}`,
        detail: join(m.appName, stale(data.mediaAt)),
        keywords: 'now playing music song media',
        onPhone: false,
        data: {
          run: { label: m.playing ? 'Pause' : 'Play', action: { do: 'media', action: m.playing ? 'pause' : 'play' } },
          alt: { label: 'Next', action: { do: 'media', action: 'next' } },
          icon: { glyph: 'media' },
          value,
        },
      })
    }
  }
  if (has('profiles') && data.profile) {
    for (const p of data.profile.profiles) {
      out.push(
        command(`cmd:profile:${p.id}`, `Profile ${p.name}`, 'switch mode', 'profile', { label: 'Switch', action: { do: 'profile', id: p.id } }, {
          detail: p.id === data.profile.id ? 'Now' : undefined,
          fill: `profile ${p.name}`,
        }),
      )
    }
  }
  if (has('screen')) out.push(command('cmd:mirror', 'Show phone screen', 'mirror screen view cast', 'screen', { label: 'Show', action: { do: 'mirror' } }))
  if (data.phone) {
    out.push(command('cmd:sendClipboard', 'Send clipboard to phone', 'paste copy share', 'clipboard', { label: 'Send', action: { do: 'sendClipboard' } }))
  }
  if (has('files') && data.os === 'darwin') {
    out.push(command('cmd:sendFinder', 'Send Finder selection to phone', 'file files share selected', 'file', { label: 'Send', action: { do: 'sendFinder' } }))
  }
  if (has('links')) out.push(command('cmd:clipLink', 'Open clipboard link on phone', 'url web browser', 'link', { label: 'Open', action: { do: 'clipLink' } }))
  if (has('otp') || data.otp) {
    const code = data.otp && now - data.otp.time < CODE_FRESH_MS ? data.otp : null
    out.push(
      command('cmd:copyCode', code ? `Copy code ${code.code}` : 'Copy last code', 'otp sign in code verification', 'code', { label: 'Copy', action: { do: 'copyCode' } }, {
        detail: code ? `From ${code.appName}` : undefined,
        onPhone: false,
      }),
    )
  }
  if (has('photos')) {
    out.push(
      command('cmd:lastPhoto', 'Last photo to this computer', 'latest picture download save', 'photo', { label: 'Get', action: { do: 'lastPhoto' } }, {
        detail: data.lastPhoto ? new Date(data.lastPhoto.time).toLocaleString([], { day: 'numeric', month: 'short', hour: 'numeric', minute: '2-digit' }) : undefined,
      }),
    )
  }
  if (has('screentime') && data.screenTime) {
    const s = data.screenTime
    const value = minutesText(s.minutes)
    out.push({
      id: 'answer:screentime',
      kind: 'answer',
      title: `Screen time today ${value}`,
      detail: join(s.top.map((a) => `${a.label} ${minutesText(a.minutes)}`).join(', '), stale(s.at)),
      keywords: 'screen time usage phone today',
      onPhone: false,
      data: { run: { label: 'Open', action: { do: 'view', view: 'time' } }, icon: { glyph: 'time' }, value },
    })
  }
  if (has('notifications')) {
    const n = data.notifications
    out.push({
      id: 'answer:unread',
      kind: 'answer',
      title: n === 1 ? '1 notification' : n ? `${n} notifications` : 'No notifications',
      detail: join('In the shade', stale(data.deviceAt)),
      keywords: 'unread notifications shade',
      onPhone: false,
      data: { run: { label: 'Open', action: { do: 'view', view: 'notifications' } }, icon: { glyph: 'notification' }, value: String(n) },
    })
  }
  if (data.call?.state === 'ringing' && has('calls')) {
    const who = data.call.name || data.call.number || 'Unknown'
    out.push(
      command('cmd:answer', `Answer call from ${who}`, 'call phone pick up', 'call', { label: 'Answer', action: { do: 'answerCall' } }, {
        alt: { label: 'Decline', action: { do: 'declineCall' } },
      }),
    )
  }
  return out
}

/** The phone's apps: Enter opens one with the phone screen, Alt+Enter on the phone only. */
export function appRows(data: BarData): BarEntry[] {
  if (!lists(data, 'apps')) return []
  const mirror = lists(data, 'screen')
  return data.apps.map((a) => ({
    id: `app:${a.pkg}`,
    kind: 'app' as const,
    title: a.label,
    keywords: a.pkg.split('.').slice(1).join(' '),
    onPhone: true,
    fill: a.label,
    data: {
      run: { label: 'Open', action: { do: 'app', pkg: a.pkg, mirror } },
      alt: mirror ? { label: 'Open on phone only', action: { do: 'app', pkg: a.pkg, mirror: false } } : undefined,
      icon: { app: a.pkg, label: a.label },
      shortcuts: { pkg: a.pkg, label: a.label },
    },
  }))
}

/** The phone's home screen pages, and CalmOS's own. */
export function pageRows(data: BarData): BarEntry[] {
  const out: BarEntry[] = []
  if (lists(data, 'launcher')) {
    for (const screen of LAUNCHER_SCREENS) {
      out.push({
        id: `launcher:${screen}`,
        kind: 'page',
        title: `${MENU_LABEL[screen]} on phone`,
        keywords: 'open phone launcher home screen',
        onPhone: true,
        data: { run: { label: 'Open', action: { do: 'launcher', screen } }, icon: { glyph: 'phone' } },
      })
    }
  }
  for (const page of PAGES) {
    out.push({
      id: `page:${page.view}`,
      kind: 'page',
      title: page.title,
      detail: 'CalmOS',
      keywords: page.keywords,
      onPhone: false,
      data: { run: { label: 'Open', action: { do: 'view', view: page.view } }, icon: { glyph: 'page' } },
    })
  }
  return out
}

const firstLine = (text: string) => text.split('\n').find((l) => l.trim())?.trim().slice(0, 120) ?? ''

/** Notes, open tasks and Ponshi's chats, from the lists this computer keeps. These open in CalmOS. */
export function itemRows(data: BarData): BarEntry[] {
  const out: BarEntry[] = []
  for (const task of data.tasks) {
    if (task.done || !task.text.trim()) continue
    out.push({
      id: `task:${task.id}`,
      kind: 'note',
      title: firstLine(task.text),
      detail: 'Task',
      onPhone: false,
      data: { run: { label: 'Open', action: { do: 'list', kind: 'tasks' } }, icon: { glyph: 'task' }, value: task.text },
    })
  }
  for (const note of data.notes) {
    const title = firstLine(note.text)
    if (!title) continue
    out.push({
      id: `note:${note.id}`,
      kind: 'note',
      title,
      detail: 'Note',
      keywords: note.text.slice(0, 400),
      onPhone: false,
      data: { run: { label: 'Open', action: { do: 'list', kind: 'notes' } }, icon: { glyph: 'note' }, value: note.text },
    })
  }
  for (const chat of data.chats) {
    out.push({
      id: `chat:${chat.id}`,
      kind: 'chat',
      title: chat.title || 'Untitled chat',
      detail: 'Chat with Ponshi',
      onPhone: false,
      data: { run: { label: 'Open', action: { do: 'chat', chatId: chat.id } }, icon: { glyph: 'chat' } },
    })
  }
  return out
}

/** The providers for the index, in the order that breaks ties. */
export function barProviders(get: () => BarData, now: () => number = Date.now): PaletteProvider<BarRow>[] {
  return [
    { id: 'commands', entries: () => commandRows(get(), now()) },
    { id: 'apps', entries: () => appRows(get()) },
    { id: 'pages', entries: () => pageRows(get()) },
    { id: 'items', entries: () => itemRows(get()) },
  ]
}

// ---- rows made from the text -----------------------------------------------------------

export interface TaskLineParse {
  text: string
  date?: string
  time?: string
}

export interface QueryOptions {
  /** "call mom tomorrow 9am" to its text, day and time; the bar passes the Lists page's own parser. */
  parseTask?: (text: string) => TaskLineParse
  /** Today's task day, YYYY-MM-DD. */
  today?: () => string
  locale?: string
}

/** A calculated row comes first; a typed command just under it. */
const CALC_SCORE = 50
const PARSED_SCORE = 5

const DEEP = /^(?:deep|focus)(?:\s+mode)?\s+(25|50|90)(?:\s*(?:min|mins|minutes|m))?(?:\s+(.+))?$/i
const TASK = /^(?:add task|add a task|new task|task|todo|remind me to)\s+(.+)$/i
const SPEND = /^(?:spent|spend|paid)\s+([\d.,]+)\s*(?:(?:on|for)\s+)?(.*)$/i
const DONE = /^(?:done|did|finished)\s+(.+)$/i

export function barQueryProviders(get: () => BarData, now: () => number = Date.now, options: QueryOptions = {}): QueryProvider<BarRow>[] {
  return [
    {
      id: 'calc',
      rows(text) {
        const answer = calculate(text, { rates: get().rates, now: now(), locale: options.locale })
        if (!answer) return []
        return [
          {
            id: 'q:calc',
            kind: 'calc',
            title: answer.title,
            detail: answer.detail,
            onPhone: false,
            score: CALC_SCORE,
            fill: answer.copy || undefined,
            data: { run: answer.missing ? null : { label: 'Copy', action: { do: 'copy', text: answer.copy } }, icon: { glyph: 'calc' }, value: answer.copy },
          },
        ]
      },
    },
    {
      id: 'deep',
      rows(text) {
        const data = get()
        const m = DEEP.exec(text.trim())
        if (!m || !lists(data, 'deep') || data.deep?.active) return []
        const minutes = Number(m[1]) as 25 | 50 | 90
        const goal = m[2]?.trim().slice(0, 120)
        return [
          {
            id: 'q:deep',
            kind: 'command',
            title: goal ? `Deep mode ${minutes} min: ${goal}` : `Deep mode ${minutes} min`,
            onPhone: true,
            score: PARSED_SCORE,
            data: { run: { label: 'Start', action: { do: 'deepStart', minutes, goal: goal || undefined } }, icon: { glyph: 'deep' } },
          },
        ]
      },
    },
    {
      id: 'task',
      rows(text) {
        const data = get()
        const m = TASK.exec(text.trim())
        if (!m || !lists(data, 'sync')) return []
        const parsed = options.parseTask?.(m[1]) ?? { text: m[1] }
        const body = parsed.text.trim().slice(0, 500)
        if (!body) return []
        const date = parsed.date ?? options.today?.() ?? new Date(now()).toISOString().slice(0, 10)
        return [
          {
            id: 'q:task',
            kind: 'command',
            title: `Add task: ${body}`,
            detail: [parsed.date ? parsed.date : 'Today', parsed.time].filter(Boolean).join(', '),
            onPhone: true,
            score: PARSED_SCORE,
            data: { run: { label: 'Add', action: { do: 'task', text: body, date, time: parsed.time } }, icon: { glyph: 'task' } },
          },
        ]
      },
    },
    {
      id: 'spend',
      rows(text) {
        const data = get()
        const m = SPEND.exec(text.trim())
        if (!m || !lists(data, 'sync')) return []
        const amount = Number(m[1].replace(/,/g, ''))
        if (!Number.isFinite(amount) || amount <= 0) return []
        const note = m[2].trim().slice(0, 200)
        return [
          {
            id: 'q:spend',
            kind: 'command',
            title: note ? `Log spend: ${m[1]} on ${note}` : `Log spend: ${m[1]}`,
            onPhone: true,
            score: PARSED_SCORE,
            data: { run: { label: 'Log', action: { do: 'spend', amount, note: note || undefined } }, icon: { glyph: 'spend' } },
          },
        ]
      },
    },
    {
      id: 'habit',
      rows(text) {
        const data = get()
        const m = DONE.exec(text.trim())
        if (!m || !lists(data, 'sync')) return []
        const want = fold(m[1]).trim()
        return data.habits
          .filter((h) => !h.doneToday && fold(h.name).includes(want))
          .slice(0, 3)
          .map((h, i) => ({
            id: `q:habit:${h.id}`,
            kind: 'command' as const,
            title: `Mark ${h.name} done`,
            detail: 'Habit, today',
            onPhone: true,
            score: PARSED_SCORE - i * 0.01,
            data: { run: { label: 'Mark', action: { do: 'habit', id: h.id } }, icon: { glyph: 'habit' } },
          }))
      },
    },
  ]
}

// ---- the empty bar -------------------------------------------------------------------------

/** Rows shown before anything is typed, at most 9: pinned, what is live now, recent, then suggestions. */
export function emptyRows(data: BarData, find: (id: string) => BarEntry | undefined, now: number, max = 9): BarEntry[] {
  const out: BarEntry[] = []
  const seen = new Set<string>()
  const add = (entry: BarEntry | undefined) => {
    if (!entry || seen.has(entry.id) || out.length >= max || data.memory.hidden.includes(entry.id)) return
    seen.add(entry.id)
    out.push(entry)
  }
  for (const id of data.memory.pins) add(find(id))
  // Now: at most two live rows.
  const live: (BarEntry | undefined)[] = []
  if (data.call?.state === 'ringing') live.push(find('cmd:answer'))
  if (data.otp && now - data.otp.time < CODE_FRESH_MS) live.push(find('cmd:copyCode'))
  if (data.deep?.active) live.push(find('cmd:deepEnd'))
  if (data.ringing) live.push(find('cmd:ring'))
  for (const entry of live.filter(Boolean).slice(0, 2)) add(entry)
  for (const r of data.memory.recent.slice(0, 5)) add(find(r.id))
  if (out.length < 6) {
    const hour = new Date(now).getHours()
    const at = (hours: number[] | undefined) => (hours ? hours[hour] * 2 + hours[(hour + 23) % 24] + hours[(hour + 1) % 24] : 0)
    const apps = Object.entries(data.memory.all)
      .filter(([id, pick]) => id.startsWith('app:') && at(pick.hours) > 0)
      .sort((a, b) => at(b[1].hours) - at(a[1].hours))
      .slice(0, 3)
    for (const [id] of apps) add(find(id))
  }
  // A first open, before anything was picked: a few things worth knowing the bar does.
  if (out.length < 3) for (const id of SUGGESTED) add(find(id))
  return out
}

const SUGGESTED = ['cmd:mirror', 'cmd:sendClipboard', 'cmd:ring', 'answer:battery']

/** The Ponshi row, always last; it runs only when picked. */
export function ponshiRow(text: string, ready: boolean, why: string | null): BarEntry {
  return {
    id: 'q:ponshi',
    kind: 'command',
    title: `Ask Ponshi: ${text.trim()}`,
    detail: ready ? undefined : (why ?? undefined),
    onPhone: true,
    data: { run: null, local: 'ponshi', icon: { glyph: 'ponshi' } },
  }
}
