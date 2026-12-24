// The bar's rows: what the phone mirror store in main sends the bar (BarData),
// the actions main runs for a row (BarAction), and the providers that turn the
// data into palette rows. Pure, so the bar window, main and tests share it.

import type { OsName, PathKind, View } from './bridge'
import { safeLocale } from './locale'
import type { CallLogType, CallState, ClockSet, DeepState, DeviceStatus, Feature, MediaAction, PhoneApp, PhoneEntry, ProfileState, Ringer, SyncKind, SystemCommand } from './protocol'
import { LAUNCHER_SCREENS, MENU_LABEL, type LauncherScreen } from './launcher'
import { boundedDistance, fold, words } from './textmatch'
import { emptyMemory, type PaletteEntry, type PaletteMemory, type PaletteProvider, type QueryProvider } from './palette'
import { calculate, type Rates } from './barcalc'
import { clockText, parseClock, usesHour12 } from './barclock'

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

/** A contact from contacts.list, as the bar keeps it (main/barmirror.ts). */
export interface BarContact {
  id: string
  name: string
  numbers: string[]
  starred: boolean
  /** How often it was called or texted, where the phone still keeps it. */
  times?: number
  last?: number
}

/** What device.glance said last: kept in memory only. */
export interface BarGlance {
  /** When the next alarm rings; null for none set. */
  nextAlarm: number | null
  /** Today's steps; null when the phone couldn't read them. */
  steps: number | null
  at: number
}

/** A recent call (calllog.list, full build): the newest call with one number. */
export interface BarCall {
  number: string
  name?: string
  type: CallLogType
  time: number
}

/** A text thread (sms.threads, full build). */
export interface BarThread {
  threadId: string
  address: string
  /** The contact's name, or the names in a group. */
  name?: string
  snippet: string
  time: number
  unread: boolean
  group?: boolean
}

/** A notification in the phone's shade now that takes a reply. */
export interface BarReplyable {
  key: string
  pkg: string
  appName: string
  title: string
  /** Who wrote its messages, where the app says (a group chat's members). */
  senders: string[]
  time: number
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
  /** The phone's contacts, while Search contacts from the bar is on; else empty. */
  contacts: BarContact[]
  /** Recent calls, newest first, while the phone shares call history. */
  calls: BarCall[]
  /** Text threads, newest first, while the phone shares texts. */
  threads: BarThread[]
  /** Notifications in the shade that take a reply, newest first. */
  replies: BarReplyable[]
  glance: BarGlance | null
  /** The torch as the phone last said; null when not known. */
  torch: boolean | null
  rates: Rates | null
  memory: PaletteMemory
  /** The global keys given to rows (shared/barkeys.ts), by row id. */
  keys: Record<string, string>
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
  contacts: [],
  calls: [],
  threads: [],
  replies: [],
  glance: null,
  torch: null,
  rates: null,
  memory: emptyMemory(),
  keys: {},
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
  /** One of the phone's own commands (system.run); [mirror]: the phone screen comes up with it. */
  | { do: 'system'; command: SystemCommand; mirror?: boolean }
  /** An alarm or timer for the phone's Clock app (clock.set). */
  | { do: 'clock'; set: ClockSet }
  | { do: 'dial'; number: string; name?: string }
  /** A file found on the phone: into the save folder, then opened, or shown in its folder with [reveal]. */
  | { do: 'phoneFile'; entry: PhoneEntry; reveal: boolean }
  /** A text sent by the phone (sms.send, full build); [name] is who it goes to, for the status line. */
  | { do: 'sms'; address: string; body: string; name?: string }
  /** A reply to a notification in the phone's shade (notif.reply); [to] names it for the status line. */
  | { do: 'reply'; key: string; text: string; to: string }
  /** A text thread, opened in Messages. */
  | { do: 'thread'; threadId: string; address: string; name?: string }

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
  | 'torch'
  | 'lock'
  | 'screenshot'
  | 'panel'
  | 'recents'
  | 'wifi'
  | 'bluetooth'
  | 'internet'
  | 'alarm'
  | 'timer'
  | 'steps'
  | 'contact'
  | 'folder'
  | 'text'
  | 'reply'
  | 'missed'
  | 'keyboard'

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
  /** Tab opens the contact's numbers: Call, Text and Copy. */
  contact?: BarContact
  /** For rows the bar runs itself; 'fill' puts the row's [fill] in the field, 'quiet' only says something. */
  local?: 'ponshi' | 'choice' | 'rowAction' | 'fill' | 'quiet'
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
  out.push(...phoneActionRows(data, now))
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
    const texts = has('sms') ? data.threads.filter((t) => t.unread).length : 0
    out.push({
      id: 'answer:unread',
      kind: 'answer',
      title: n === 1 ? '1 notification' : n ? `${n} notifications` : 'No notifications',
      detail: join('In the shade', texts === 1 ? '1 unread text' : texts > 1 && `${texts} unread texts`, stale(data.deviceAt)),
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

/** The phone's panels and screens system.run opens: [command], title, words that find it, glyph. */
const PANELS: { command: SystemCommand; title: string; keywords: string; glyph: BarGlyph }[] = [
  { command: 'notifications', title: 'Notification shade', keywords: 'notifications pull down status bar', glyph: 'notification' },
  { command: 'quick_settings', title: 'Quick settings', keywords: 'toggles tiles shade', glyph: 'panel' },
  { command: 'recents', title: 'Recent apps', keywords: 'recents overview switcher multitask', glyph: 'recents' },
  { command: 'wifi_panel', title: 'Wi-Fi panel', keywords: 'wifi wireless network', glyph: 'wifi' },
  { command: 'bluetooth_panel', title: 'Bluetooth panel', keywords: 'bt headphones earbuds pair', glyph: 'bluetooth' },
  { command: 'internet_panel', title: 'Internet panel', keywords: 'mobile data network connectivity', glyph: 'internet' },
  { command: 'volume_panel', title: 'Volume panel', keywords: 'sound sliders levels ringer', glyph: 'volume' },
]

const DAY = 24 * 60 * MINUTE

/** When an alarm rings, as the row says it: "6:45 AM", "tomorrow 6:45 AM", "Mon 6:45 AM", "12 Jan 6:45 AM". */
export function alarmWhen(at: number, now: number, hour12: boolean, locale?: string): string {
  const d = new Date(at)
  const time = clockText(d.getHours(), d.getMinutes(), hour12)
  const startOf = (t: number) => {
    const x = new Date(t)
    x.setHours(0, 0, 0, 0)
    return x.getTime()
  }
  const days = Math.round((startOf(at) - startOf(now)) / DAY)
  if (days <= 0) return time
  if (days === 1) return `tomorrow ${time}`
  if (days < 7) return `${d.toLocaleDateString(safeLocale(locale), { weekday: 'short' })} ${time}`
  return `${d.toLocaleDateString(safeLocale(locale), { day: 'numeric', month: 'short' })} ${time}`
}

let hour12Here: boolean | undefined
const hour12 = () => (hour12Here ??= usesHour12())

/** The phone's own commands (torch, lock, screenshot, panels), alarms and timers, and the glance's answers. */
export function phoneActionRows(data: BarData, now: number): BarEntry[] {
  const out: BarEntry[] = []
  const has = (feature: Feature) => lists(data, feature)
  const here = !!data.phone?.connected
  if (has('system')) {
    const torch = data.torch
    out.push(
      command(
        'cmd:torch',
        torch === true ? 'Torch off' : torch === false ? 'Torch on' : 'Torch on or off',
        'torch flashlight flash light lamp',
        'torch',
        { label: torch === true ? 'Turn off' : torch === false ? 'Turn on' : 'Switch', action: { do: 'system', command: torch === true ? 'torch_off' : torch === false ? 'torch_on' : 'torch_toggle' } },
        { detail: torch === null ? undefined : torch ? 'On now' : 'Off now' },
      ),
    )
    out.push(command('cmd:lock', 'Lock phone', 'lock screen sleep', 'lock', { label: 'Lock', action: { do: 'system', command: 'lock' } }))
    out.push(
      command('cmd:screenshot', 'Take a screenshot', 'screenshot screen capture grab phone', 'screenshot', { label: 'Take', action: { do: 'system', command: 'screenshot' } }, {
        detail: 'Of the phone, to the clipboard here',
      }),
    )
    const mirror = has('screen')
    for (const p of PANELS) {
      out.push(
        command(`cmd:system:${p.command}`, p.title, p.keywords, p.glyph, { label: 'Open', action: { do: 'system', command: p.command, mirror } }, {
          alt: mirror ? { label: 'Open on phone only', action: { do: 'system', command: p.command, mirror: false } } : undefined,
        }),
      )
    }
  }
  if (has('clock')) {
    // Typing the rest makes the row that sets it (the clock query provider).
    const fill = (id: string, title: string, keywords: string, glyph: BarGlyph, text: string, detail: string): BarEntry => ({
      id,
      kind: 'command',
      title,
      detail,
      keywords,
      onPhone: true,
      fill: text,
      data: { run: null, local: 'fill', icon: { glyph } },
    })
    out.push(fill('cmd:alarm', 'Set an alarm', 'alarm clock wake', 'alarm', 'alarm ', 'Type "alarm 7am" or "alarm in 20 min"'))
    out.push(fill('cmd:timer', 'Start a timer', 'timer countdown clock', 'timer', 'timer ', 'Type "timer 10 min" or "timer 1h30 for pasta"'))
  }
  const g = data.glance
  if (has('glance') && g) {
    const stale = here ? '' : asOf(g.at, now)
    const join = (...parts: (string | undefined | false)[]) => parts.filter(Boolean).join(', ')
    // An alarm time that has passed says nothing about the next one.
    if (g.nextAlarm === null || g.nextAlarm > now) {
      const when = g.nextAlarm ? alarmWhen(g.nextAlarm, now, hour12()) : null
      out.push({
        id: 'answer:alarm',
        kind: 'answer',
        title: when ? `Next alarm ${when}` : 'No alarm set',
        detail: join(data.phone?.name, stale),
        keywords: 'alarm next wake clock',
        onPhone: false,
        data: when ? { run: { label: 'Copy', action: { do: 'copy', text: when } }, icon: { glyph: 'alarm' }, value: when } : { run: null, local: 'fill', icon: { glyph: 'alarm' } },
        ...(when ? {} : { fill: 'alarm ' }),
      })
    }
    if (g.steps !== null) {
      const value = g.steps.toLocaleString()
      out.push({
        id: 'answer:steps',
        kind: 'answer',
        title: `Steps today ${value}`,
        detail: join(data.phone?.name, stale),
        keywords: 'steps walk walking health today',
        onPhone: false,
        data: { run: { label: 'Copy', action: { do: 'copy', text: value } }, icon: { glyph: 'steps' }, value },
      })
    }
  }
  return out
}

// ---- contacts ------------------------------------------------------------------------

/**
 * How much a contact rises above others that match as well: starred, called
 * or texted often, and lately. At most 1.3, so a better match still wins.
 */
export function contactBoost(c: BarContact, now: number): number {
  let boost = 1
  if (c.starred) boost += 0.12
  if (c.times) boost += Math.min(0.12, 0.03 * Math.log2(1 + c.times))
  if (c.last && c.last <= now) {
    const days = (now - c.last) / DAY
    if (days < 30) boost += 0.06 * (1 - days / 30)
  }
  return boost
}

/** "98450 12345", or "98450 12345 and 1 more". */
export function numbersText(c: BarContact): string {
  const more = c.numbers.length - 1
  return more > 0 ? `${c.numbers[0]} and ${more} more` : (c.numbers[0] ?? '')
}

/** The phone's contacts: Enter calls the first number, Alt+Enter copies it, Tab shows every number. */
export function contactRows(data: BarData, now: number): BarEntry[] {
  if (!lists(data, 'contacts') || !data.contacts.length) return []
  const calls = lists(data, 'calls')
  const out: BarEntry[] = []
  for (const c of data.contacts) {
    const number = c.numbers[0]
    if (!number) continue
    out.push({
      id: `contact:${c.id}`,
      kind: 'contact',
      title: c.name,
      detail: numbersText(c),
      onPhone: calls,
      boost: contactBoost(c, now),
      fill: c.name,
      data: {
        run: calls ? { label: 'Call', action: { do: 'dial', number, name: c.name } } : { label: 'Copy', action: { do: 'copy', text: number } },
        alt: calls ? { label: 'Copy number', action: { do: 'copy', text: number } } : undefined,
        icon: { glyph: 'contact' },
        value: number,
        contact: c,
      },
    })
  }
  return out
}

/** One row of a contact's Tab list, for one of its numbers; null where it doesn't apply. */
export type ContactAction = (contact: BarContact, number: string, data: BarData) => BarEntry | null

const callNumber: ContactAction = (c, number, data) =>
  lists(data, 'calls')
    ? { id: `ca:call:${c.id}:${number}`, kind: 'contact', title: `Call ${number}`, detail: c.name, onPhone: true, data: { run: { label: 'Call', action: { do: 'dial', number, name: c.name } }, icon: { glyph: 'call' }, value: number } }
    : null

const copyNumber: ContactAction = (c, number) => ({
  id: `ca:copy:${c.id}:${number}`,
  kind: 'contact',
  title: `Copy ${number}`,
  detail: c.name,
  onPhone: false,
  data: { run: { label: 'Copy', action: { do: 'copy', text: number } }, icon: { glyph: 'copy' }, value: number },
})

/** Text, once per contact, under its first number: types "text <name> " for the words to follow. */
const textContact: ContactAction = (c, number, data) =>
  lists(data, 'sms') && number === c.numbers[0]
    ? {
        id: `ca:text:${c.id}`,
        kind: 'contact',
        title: `Text ${c.name}`,
        detail: 'Type the words, then Enter sends',
        onPhone: true,
        fill: `text ${c.name} `,
        data: { run: null, local: 'fill', icon: { glyph: 'text' }, value: number },
      }
    : null

/** What a contact's Tab shows for each number, in order. */
export const CONTACT_ACTIONS: ContactAction[] = [callNumber, textContact, copyNumber]

export function contactSubRows(contact: BarContact, data: BarData, actions: readonly ContactAction[] = CONTACT_ACTIONS): BarEntry[] {
  const out: BarEntry[] = []
  for (const number of contact.numbers) {
    for (const make of actions) {
      const row = make(contact, number, data)
      if (row) out.push(row)
    }
  }
  return out
}

/** Folded name words per contact list, worked out once per list the bar gets. */
const nameWords = new WeakMap<readonly BarContact[], string[][]>()

/**
 * The contacts whose names hold every typed word (whole, as a word's start,
 * or one typo off for words of 4 letters or more), best first, starred and
 * often-called ones above others that match as well.
 */
export function matchContacts(list: readonly BarContact[], text: string, now: number, max = 3): { contact: BarContact; score: number }[] {
  const want = [...new Set(words(text))].slice(0, 6)
  if (!want.length || !list.length) return []
  const names = contactWords(list)
  const found: { contact: BarContact; score: number }[] = []
  const bounded = Number.isInteger(max) && max > 0 && max < list.length
  for (let i = 0; i < list.length; i++) {
    let worst = 1
    for (const term of want) {
      let best = 0
      for (const word of names[i]) {
        const q =
          word === term
            ? 1
            : word.startsWith(term)
              ? 0.75
              : term.length >= 4 && Math.abs(word.length - term.length) <= 1 && boundedDistance(term, word, 1).whole <= 1
                ? 0.5
                : 0
        if (q > best) best = q
      }
      if (best < worst) worst = best
      if (!worst) break
    }
    if (worst && list[i].numbers.length) {
      const score = worst * contactBoost(list[i], now)
      if (!bounded) found.push({ contact: list[i], score })
      else {
        let at = 0
        while (at < found.length && found[at].score >= score) at++
        if (at < max) {
          found.splice(at, 0, { contact: list[i], score })
          if (found.length > max) found.pop()
        }
      }
    }
  }
  if (bounded) return found
  // Sorting keeps equal scores in the phone's order, by name.
  found.sort((a, b) => b.score - a.score)
  return found.slice(0, max)
}

// ---- phone files -----------------------------------------------------------------------

const sizeText = (bytes: number) => {
  if (bytes < 1024) return `${bytes} B`
  const units = ['KB', 'MB', 'GB', 'TB']
  let value = bytes / 1024
  let unit = 0
  while (value >= 1024 && unit < units.length - 1) {
    value /= 1024
    unit++
  }
  return `${value < 10 ? value.toFixed(1) : Math.round(value)} ${units[unit]}`
}

/** "Download" for /storage/emulated/0/Download/a.pdf; the card's name and folder for others. */
export function phoneFolderText(path: string): string {
  const parent = path.slice(0, path.lastIndexOf('/'))
  const inside = /^\/storage\/emulated\/\d+\/?(.*)$/.exec(parent)
  if (inside) return inside[1] || 'Phone storage'
  return parent.replace(/^\/storage\//, '') || '/'
}

/** A file or folder files.search found: Enter brings it here and opens it, Cmd or Ctrl+Enter shows it in its folder. */
export function phoneFileRow(entry: PhoneEntry, os: BarData['os'], locale?: string): BarEntry {
  const where = os === 'darwin' ? 'Show in Finder' : os === 'win32' ? 'Show in Explorer' : 'Show in folder'
  const when = entry.modified ? new Date(entry.modified).toLocaleDateString(safeLocale(locale), { day: 'numeric', month: 'short', year: 'numeric' }) : ''
  return {
    id: `q:file:${entry.path}`,
    kind: 'file',
    title: entry.name,
    detail: [phoneFolderText(entry.path), entry.dir ? 'Folder' : sizeText(entry.size), when].filter(Boolean).join(', '),
    onPhone: true,
    data: {
      run: { label: entry.dir ? 'Download' : 'Open', action: { do: 'phoneFile', entry, reveal: entry.dir } },
      third: { label: where, action: { do: 'phoneFile', entry, reveal: true } },
      icon: { glyph: entry.dir ? 'folder' : 'file' },
      value: entry.name,
    },
  }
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
    { id: 'contacts', entries: () => contactRows(get(), now()) },
    { id: 'items', entries: () => itemRows(get()) },
    { id: 'calls', entries: () => callRows(get(), now()) },
    { id: 'threads', entries: () => threadRows(get(), now()) },
  ]
}

/** The row with [id] from the providers, made from [data] as it is now; for a row's global key. */
export function findBarRow(data: BarData, id: string, now: number = Date.now()): BarEntry | undefined {
  for (const provider of barProviders(() => data, () => now)) {
    const found = provider.entries().find((e) => e.id === id)
    if (found) return found
  }
  return undefined
}

// ---- calls and texts --------------------------------------------------------------------

/** Phones write one number many ways (+91 98450 12345, 09845012345): the last 10 digits say which. */
export const numberKey = (number: string) => number.replace(/\D/g, '').slice(-10)

/** When something happened, as a row says it: "9:40 AM", "yesterday 9:40 AM", "Mon 9:40 AM", "12 Jan". */
export function pastWhen(at: number, now: number, hour12: boolean, locale?: string): string {
  const d = new Date(at)
  const time = clockText(d.getHours(), d.getMinutes(), hour12)
  const startOf = (t: number) => {
    const x = new Date(t)
    x.setHours(0, 0, 0, 0)
    return x.getTime()
  }
  const days = Math.round((startOf(now) - startOf(at)) / DAY)
  if (days <= 0) return time
  if (days === 1) return `yesterday ${time}`
  if (days < 7) return `${d.toLocaleDateString(safeLocale(locale), { weekday: 'short' })} ${time}`
  return d.toLocaleDateString(safeLocale(locale), { day: 'numeric', month: 'short' })
}

const CALL_WORDS: Record<CallLogType, string> = {
  in: 'Incoming',
  out: 'Outgoing',
  missed: 'Missed',
  rejected: 'Declined',
  blocked: 'Blocked',
  voicemail: 'Voicemail',
}

/** Recent calls (full build): Enter calls back, Alt+Enter copies the number. "calls" lists them, newest first. */
export function callRows(data: BarData, now: number): BarEntry[] {
  if (!lists(data, 'calllog') || !data.calls.length) return []
  const calls = lists(data, 'calls')
  return data.calls.map((c) => ({
    id: `call:${numberKey(c.number) || c.number}`,
    kind: 'call' as const,
    title: c.name || c.number,
    detail: [CALL_WORDS[c.type], pastWhen(c.time, now, hour12()), c.name ? c.number : ''].filter(Boolean).join(', '),
    keywords: `calls recent ${c.type === 'missed' ? 'missed' : ''} ${c.number.replace(/[^\d+]/g, '')}`,
    onPhone: calls,
    fill: c.name || c.number,
    data: {
      run: calls ? { label: 'Call back', action: { do: 'dial', number: c.number, ...(c.name ? { name: c.name } : {}) } } : { label: 'Copy', action: { do: 'copy', text: c.number } },
      alt: calls ? { label: 'Copy number', action: { do: 'copy', text: c.number } } : undefined,
      icon: { glyph: c.type === 'missed' ? 'missed' : 'call' },
      value: c.number,
    },
  }))
}

/** Text threads (full build), found by who and by their last words: Enter opens the conversation in Messages. */
export function threadRows(data: BarData, now: number): BarEntry[] {
  if (!lists(data, 'sms') || !data.threads.length) return []
  return data.threads.map((t) => {
    const who = t.name || t.address
    const snippet = t.snippet.replace(/\s+/g, ' ').trim()
    return {
      id: `thread:${t.threadId}`,
      kind: 'text' as const,
      title: who,
      detail: [t.unread && 'Unread', pastWhen(t.time, now, hour12()), snippet.slice(0, 120)].filter(Boolean).join(', '),
      keywords: `texts messages sms ${t.address.replace(/[^\d+]/g, '')} ${snippet.slice(0, 200)}`,
      onPhone: false,
      // Tab starts a text to them.
      fill: t.group ? who : `text ${who} `,
      data: {
        run: { label: 'Open', action: { do: 'thread', threadId: t.threadId, address: t.address, ...(t.name ? { name: t.name } : {}) } },
        icon: { glyph: 'text' },
        value: snippet,
      },
    }
  })
}

/** How well typed [terms] name someone whose name has [name]'s words: each term whole or as a word's start, or, with [typos], one letter off. */
export function nameFit(name: readonly string[], terms: readonly string[], typos: boolean): { score: number; exact: boolean } | null {
  let worst = 1
  let exact = true
  for (const term of terms) {
    let best = 0
    for (const word of name) {
      const q =
        word === term
          ? 1
          : word.startsWith(term)
            ? 0.75
            : typos && term.length >= 4 && Math.abs(word.length - term.length) <= 1 && boundedDistance(term, word, 1).whole <= 1
              ? 0.5
              : 0
      if (q > best) best = q
    }
    if (!best) return null
    if (best < 1) exact = false
    if (best < worst) worst = best
  }
  return { score: worst, exact }
}

/** One way of reading "sam running late": who it names, the words after, and everyone who fits. */
export interface Reading<T> {
  who: string
  body: string
  found: T[]
}

/**
 * The ways typed text splits into who and the words: each start of up to
 * [max] words that names someone, longest first, with the rest as the words.
 * A start of two words or more that names someone whole settles it, so "sam
 * lee hi" doesn't also read as "sam" with "lee hi". Typos count only in a
 * one-word name.
 */
export function readWho<T>(rest: string, find: (terms: string[], typos: boolean) => { item: T; exact: boolean }[], max = 4): Reading<T>[] {
  const tokens = [...rest.matchAll(/\S+/g)]
  const out: Reading<T>[] = []
  for (let k = Math.min(max, tokens.length); k >= 1; k--) {
    const who = tokens
      .slice(0, k)
      .map((t) => t[0])
      .join(' ')
    const terms = [...new Set(words(who))]
    if (!terms.length) continue
    const found = find(terms, k === 1)
    if (!found.length) continue
    const last = tokens[k - 1]
    out.push({ who, body: rest.slice((last.index ?? 0) + last[0].length).trim(), found: found.map((f) => f.item) })
    if (k >= 2 && found.some((f) => f.exact)) break
  }
  return out
}

/** At most this many people fit one reading; more means the name needs more letters. */
const MAX_FIT = 5
/** The words of a text or a reply, as the action carries them. */
const MAX_WORDS = 5000

/** A contact's numbers, each once however the phone wrote it. */
export function distinctNumbers(c: BarContact): string[] {
  const seen = new Set<string>()
  return c.numbers.filter((n) => {
    const key = numberKey(n) || n
    if (seen.has(key)) return false
    seen.add(key)
    return true
  })
}

/** A row that only says something: Enter keeps the bar as it is. */
const quietRow = (id: string, title: string, detail: string, glyph: BarGlyph, score: number): BarEntry => ({
  id,
  kind: 'command',
  title,
  detail,
  onPhone: false,
  score,
  data: { run: null, local: 'quiet', icon: { glyph } },
})

const SOMEONE_ELSE = 'More than one person fits'
const PICK_ONE = 'Pick one with the arrow keys, or type more of the name'

/**
 * "text aabha running late": one row per person and number it could go to,
 * each showing the name, the number and the words, so Enter sends what is on
 * screen. When the text fits more than one person, a quiet row comes first
 * and holds the selection, so Enter alone never picks one of them.
 */
export function textRows(data: BarData, rest: string, now: number): BarEntry[] {
  const text = rest.trim()
  const first = /^\S+/.exec(text)?.[0] ?? ''
  if (!first) return []
  type Target = { key: string; name: string; number: string; body: string }
  const targets: Target[] = []
  if (/^\+?\d[\d().-]*$/.test(first) && first.replace(/\D/g, '').length >= 3) {
    targets.push({ key: 'number', name: first, number: first, body: text.slice(first.length).trim() })
  } else if (lists(data, 'contacts') && data.contacts.length) {
    const names = contactWords(data.contacts)
    const readings = readWho(text, (terms, typos) => {
      const fits: { item: BarContact; exact: boolean; score: number }[] = []
      data.contacts.forEach((c, i) => {
        const fit = c.numbers.length ? nameFit(names[i], terms, typos) : null
        if (fit) fits.push({ item: c, exact: fit.exact, score: fit.score * contactBoost(c, now) })
      })
      return fits.sort((a, b) => b.score - a.score).slice(0, MAX_FIT)
    })
    for (const r of readings) {
      for (const c of r.found) for (const number of distinctNumbers(c)) targets.push({ key: c.id, name: c.name, number, body: r.body })
    }
  }
  if (!targets.length) {
    return [
      quietRow(
        'q:text:none',
        `No contact called ${first}`,
        data.contacts.length ? 'Type a name from the phone’s contacts, or a number' : 'Contacts aren’t on this computer. Type a number instead.',
        'text',
        PARSED_SCORE,
      ),
    ]
  }
  const picks = new Set(targets.map((t) => `${t.key}\n${t.body}`))
  const out: BarEntry[] = []
  if (picks.size > 1) out.push({ ...quietRow('q:text:pick', SOMEONE_ELSE, PICK_ONE, 'text', PARSED_SCORE + 1), onPhone: true })
  targets.slice(0, 8).forEach((t, i) => {
    const body = t.body.slice(0, MAX_WORDS)
    out.push({
      id: `q:text:${t.key}:${numberKey(t.number) || t.number}:${i}`,
      kind: 'contact',
      title: body ? `Text ${t.name}: ${body}` : `Text ${t.name}`,
      detail: body ? t.number : `${t.number}. Type the words, then Enter sends.`,
      onPhone: true,
      score: PARSED_SCORE - i * 0.01,
      fill: body ? `text ${t.name} ${body}` : `text ${t.name} `,
      data: body
        ? { run: { label: 'Send', action: { do: 'sms', address: t.number, body, name: t.name } }, icon: { glyph: 'text' }, value: body }
        : { run: null, local: 'fill', icon: { glyph: 'text' }, value: t.number },
    })
  })
  return out
}

/**
 * "reply aabha on my way": a row for the newest notification from each
 * person who fits, among those in the shade that take a reply. As with texts,
 * more than one person puts a quiet row first; nobody to reply to is a quiet
 * row that says so.
 */
export function replyRows(data: BarData, rest: string, now: number): BarEntry[] {
  const text = rest.trim()
  const first = /^\S+/.exec(text)?.[0] ?? ''
  if (!first) return []
  if (!data.replies.length) {
    return [quietRow('q:reply:none', 'No notifications to reply to right now', 'Replies go to notifications that offer Reply on the phone', 'reply', PARSED_SCORE)]
  }
  // The newest notification per title: one person, or one group.
  const people: { n: BarReplyable; names: string[][] }[] = []
  const seen = new Set<string>()
  for (const n of data.replies) {
    const key = fold(n.title).trim()
    if (seen.has(key)) continue
    seen.add(key)
    people.push({ n, names: [words(n.title), ...n.senders.map((s) => words(s))] })
  }
  const readings = readWho(text, (terms, typos) => {
    const fits: { item: BarReplyable; exact: boolean; score: number }[] = []
    for (const p of people) {
      let best: { score: number; exact: boolean } | null = null
      for (const name of p.names) {
        const fit = nameFit(name, terms, typos)
        if (fit && (!best || fit.score > best.score)) best = fit
      }
      if (best) fits.push({ item: p.n, exact: best.exact, score: best.score })
    }
    return fits.sort((a, b) => b.score - a.score).slice(0, MAX_FIT)
  })
  if (!readings.length) return [quietRow('q:reply:none', `Nothing from ${first} to reply to`, 'Replies go to notifications that offer Reply on the phone', 'reply', PARSED_SCORE)]
  const targets = readings.flatMap((r) => r.found.map((n) => ({ n, who: r.who, body: r.body.slice(0, MAX_WORDS) })))
  const out: BarEntry[] = []
  if (new Set(targets.map((t) => `${t.n.key}\n${t.body}`)).size > 1) out.push({ ...quietRow('q:reply:pick', SOMEONE_ELSE, PICK_ONE, 'reply', PARSED_SCORE + 1), onPhone: true })
  targets.slice(0, 8).forEach((t, i) => {
    const when = pastWhen(t.n.time, now, hour12())
    out.push({
      id: `q:reply:${i}`,
      kind: 'contact',
      title: t.body ? `Reply to ${t.n.title}: ${t.body}` : `Reply to ${t.n.title}`,
      detail: t.body ? `${t.n.appName}, ${when}` : `${t.n.appName}, ${when}. Type the words, then Enter sends.`,
      onPhone: true,
      score: PARSED_SCORE - i * 0.01,
      fill: t.body ? `reply ${t.who} ${t.body}` : `reply ${t.who} `,
      data: t.body
        ? { run: { label: 'Reply', action: { do: 'reply', key: t.n.key, text: t.body, to: t.n.title } }, icon: { app: t.n.pkg, label: t.n.appName }, value: t.body }
        : { run: null, local: 'fill', icon: { app: t.n.pkg, label: t.n.appName } },
    })
  })
  return out
}

/** Folded name words per contact list, worked out once per list the bar gets. */
function contactWords(list: readonly BarContact[]): string[][] {
  let names = nameWords.get(list)
  if (!names) {
    names = list.map((c) => words(c.name))
    nameWords.set(list, names)
  }
  return names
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
const TORCH = /^(?:turn\s+)?(?:the\s+)?(?:torch|flashlight|flash light)\s+(on|off)$|^turn\s+(on|off)\s+(?:the\s+)?(?:torch|flashlight|flash light)$/i
const CALL = /^(?:call|dial)\s+(.+)$/i
const TEXT = /^(?:text|sms)\s+(.+)$/i
const REPLY = /^(?:reply|respond)(?:\s+to)?\s+(.+)$/i
/** A number typed after "call": digits with the usual marks, at least three digits. */
const NUMBER = /^\+?[\d\s().-]+$/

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
      id: 'clock',
      rows(text) {
        if (!/^(?:set|start|alarm|wake|timer|\d|an? |half)/i.test(text.trim())) return []
        const data = get()
        if (!lists(data, 'clock')) return []
        const parsed = parseClock(text, { hour12: usesHour12(options.locale), now: now() })
        if (!parsed) return []
        return [
          {
            id: 'q:clock',
            kind: 'command',
            title: parsed.title,
            detail: parsed.detail,
            onPhone: true,
            score: PARSED_SCORE,
            data: { run: { label: 'Set', action: { do: 'clock', set: parsed.set } }, icon: { glyph: parsed.set.kind === 'timer' ? 'timer' : 'alarm' } },
          },
        ]
      },
    },
    {
      id: 'torch',
      rows(text) {
        const m = TORCH.exec(text.trim())
        if (!m || !lists(get(), 'system')) return []
        const on = (m[1] ?? m[2]).toLowerCase() === 'on'
        return [
          {
            id: 'q:torch',
            kind: 'command',
            title: on ? 'Torch on' : 'Torch off',
            onPhone: true,
            score: PARSED_SCORE,
            data: { run: { label: on ? 'Turn on' : 'Turn off', action: { do: 'system', command: on ? 'torch_on' : 'torch_off' } }, icon: { glyph: 'torch' } },
          },
        ]
      },
    },
    {
      id: 'call',
      rows(text) {
        const m = CALL.exec(text.trim())
        const data = get()
        if (!m || !lists(data, 'calls')) return []
        const who = m[1].trim()
        if (NUMBER.test(who) && who.replace(/\D/g, '').length >= 3) {
          return [
            {
              id: 'q:call:number',
              kind: 'command',
              title: `Call ${who}`,
              onPhone: true,
              score: PARSED_SCORE,
              data: { run: { label: 'Call', action: { do: 'dial', number: who } }, icon: { glyph: 'call' }, value: who },
            },
          ]
        }
        // Two people who fit show as two rows; the best is first.
        return matchContacts(data.contacts, who, now(), 3).map(({ contact }, i) => ({
          id: `q:call:${contact.id}`,
          kind: 'contact' as const,
          title: `Call ${contact.name}`,
          detail: numbersText(contact),
          onPhone: true,
          score: PARSED_SCORE - i * 0.01,
          data: {
            run: { label: 'Call', action: { do: 'dial', number: contact.numbers[0], name: contact.name } },
            alt: { label: 'Copy number', action: { do: 'copy', text: contact.numbers[0] } },
            icon: { glyph: 'contact' },
            value: contact.numbers[0],
            contact,
          },
        }))
      },
    },
    {
      id: 'text',
      rows(text) {
        const m = TEXT.exec(text.trim())
        const data = get()
        // Full build only: the Play build never lists sms, so it gets no text rows.
        if (!m || !lists(data, 'sms')) return []
        return textRows(data, m[1], now())
      },
    },
    {
      id: 'reply',
      rows(text) {
        const m = REPLY.exec(text.trim())
        const data = get()
        if (!m || !lists(data, 'notifications')) return []
        return replyRows(data, m[1], now())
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
  if (data.torch) live.push(find('cmd:torch'))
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
