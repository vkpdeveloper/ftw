import type { PathKind } from '../shared/bridge'
import { WIFI } from '../shared/home'
import { safeLocale } from '../shared/locale'
import type { PhoneChoice } from '../shared/pairing'
import type { Ringer } from '../shared/protocol'
import type { ShortcutId } from '../shared/shortcuts'

/**
 * The tray menu as plain data: what it shows for a phone that is missing,
 * away or here. index.ts turns it into Electron's Menu and runs the actions.
 */

export type DeepLength = 25 | 50 | 90
export const DEEP_LENGTHS: readonly DeepLength[] = [25, 50, 90]

export type PauseLength = 'hour' | 'tomorrow'

export type TrayAction =
  | { kind: 'open' }
  | { kind: 'pair' }
  | { kind: 'settings' }
  | { kind: 'update' }
  | { kind: 'quit' }
  | { kind: 'ask' }
  | { kind: 'copyCode' }
  | { kind: 'screen' }
  | { kind: 'screenStop' }
  | { kind: 'record' }
  | { kind: 'ringer'; mode: Ringer }
  | { kind: 'dnd' }
  | { kind: 'deepStart'; minutes: DeepLength }
  | { kind: 'deepEnd' }
  | { kind: 'pause'; length: PauseLength }
  | { kind: 'resume' }
  | { kind: 'sendClipboard' }
  | { kind: 'photo' }
  | { kind: 'findPhone' }
  | { kind: 'mic' }
  | { kind: 'headset' }
  | { kind: 'notification'; key: string }
  | { kind: 'choosePhone'; id: string }

export interface TrayItem {
  /** Absent on a separator. */
  label?: string
  type?: 'separator' | 'checkbox' | 'radio'
  checked?: boolean
  /** Only status lines are off; an item that can't work is left out instead. */
  enabled?: boolean
  action?: TrayAction
  /** The global shortcut shown beside it, when one is set. */
  shortcut?: ShortcutId
  submenu?: TrayItem[]
}

export interface TrayPhone {
  name: string
  connected: boolean
  battery: number | null
  path: PathKind | null
  /** What the phone offers this computer. */
  device: boolean
  deep: boolean
  camera: boolean
  /** The phone can be this computer's mic, and whether it is now. */
  mic?: boolean
  micOn?: boolean
  /** The phone can play this computer's sound, and whether it does now. */
  headset?: boolean
  headsetOn?: boolean
  ringer: Ringer | null
  deepActive: boolean
  deepEndsAt: number | null
  /** A sign-in code while it is fresh. */
  code: string | null
  /** Newest first, labels already cut to fit. */
  recent: { key: string; label: string }[]
}

export interface TrayState {
  phone: TrayPhone | null
  /** Every paired phone, the one in use checked (shared/pairing.ts); Phone ▸ shows only with more than one. */
  phones: PhoneChoice[]
  /** Do not disturb as the tray shows it. */
  dnd: boolean
  /** Banners from the phone held back until then; 0 when not paused. */
  pausedUntil: number
  mirror: {
    open: boolean
    live: boolean
    recording: boolean
    /** Visible, not minimized and focused: the screen item hides it then. */
    front: boolean
  }
  update: { label: string; enabled: boolean }
  now: number
  /** A time of day in the system's own format: "4:15 PM" or "16:15". */
  clock: (ms: number) => string
}

const SEPARATOR: TrayItem = { type: 'separator' }

const RINGERS: { mode: Ringer; label: string }[] = [
  { mode: 'normal', label: 'Ring' },
  { mode: 'vibrate', label: 'Vibrate' },
  { mode: 'silent', label: 'Silent' },
]

const PATH_NAMES: Record<PathKind, string> = { lan: WIFI, tailscale: 'Tailscale', usb: 'USB', relay: 'Relay' }

/** "Pixel 9 · 82% · Wi-Fi", or "Pixel 9 is away, trying again…". */
export function trayStatus(phone: TrayPhone | null): string {
  if (!phone) return 'No phone paired'
  if (!phone.connected) return `${phone.name} is away, trying again…`
  return [phone.name, phone.battery !== null ? `${phone.battery}%` : null, phone.path ? PATH_NAMES[phone.path] : null].filter(Boolean).join(' · ')
}

function sameDay(a: Date, b: Date): boolean {
  return a.getFullYear() === b.getFullYear() && a.getMonth() === b.getMonth() && a.getDate() === b.getDate()
}

/** "4:15 PM", or "8:00 AM tomorrow" when the time falls on the next day. */
export function untilLabel(end: number, now: number, clock: (ms: number) => string): string {
  const time = clock(end)
  const tomorrow = new Date(now)
  tomorrow.setDate(tomorrow.getDate() + 1)
  return sameDay(new Date(end), tomorrow) ? `${time} tomorrow` : time
}

/** Morning comes at this hour for "Until tomorrow". */
export const TOMORROW_HOUR = 8

/** When a pause started [now] ends: an hour on, or tomorrow at 8:00 in this computer's time. */
export function pauseEnd(length: PauseLength, now: number): number {
  if (length === 'hour') return now + 60 * 60_000
  const end = new Date(now)
  end.setDate(end.getDate() + 1)
  end.setHours(TOMORROW_HOUR, 0, 0, 0)
  return end.getTime()
}

/** A saved pause end, or 0 when it is missing, broken or already over. */
export function savedPause(value: unknown, now: number): number {
  return typeof value === 'number' && Number.isFinite(value) && value > now ? value : 0
}

/** The phone screen item: open it, hide it when it is in front, or bring it back. */
export function screenLabel(mirror: TrayState['mirror']): string {
  if (!mirror.open) return 'Show phone screen'
  return mirror.front ? 'Hide phone screen' : 'Bring phone screen to front'
}

function noPhoneMenu(state: TrayState): TrayItem[] {
  return [
    { label: trayStatus(null), enabled: false },
    SEPARATOR,
    { label: 'Pair a phone…', action: { kind: 'pair' } },
    { label: 'Open CalmOS', action: { kind: 'open' } },
    SEPARATOR,
    { label: state.update.label, enabled: state.update.enabled, action: { kind: 'update' } },
    { label: 'Quit CalmOS', action: { kind: 'quit' } },
  ]
}

/** Drops separators at the ends and doubled ones, left by groups with nothing to show. */
function tidy(items: TrayItem[]): TrayItem[] {
  const out: TrayItem[] = []
  for (const item of items) {
    if (item.type === 'separator' && (!out.length || out[out.length - 1].type === 'separator')) continue
    out.push(item)
  }
  while (out.length && out[out.length - 1].type === 'separator') out.pop()
  return out
}

export function trayMenu(state: TrayState): TrayItem[] {
  const phone = state.phone
  if (!phone) return noPhoneMenu(state)
  const here = phone.connected
  const { mirror } = state
  const items: TrayItem[] = [{ label: trayStatus(phone), enabled: false }]
  // With several phones, Phone ▸ picks the one everything here acts on.
  if (state.phones.length > 1) {
    items.push({
      label: 'Phone',
      submenu: state.phones.map((choice) => ({ label: choice.label, type: 'radio', checked: choice.checked, action: { kind: 'choosePhone', id: choice.id } })),
    })
  }
  // The code is kept here, so it can be copied while the phone is away.
  if (phone.code) items.push({ label: `Copy code ${phone.code}`, action: { kind: 'copyCode' }, shortcut: 'copyCode' })

  items.push(SEPARATOR)
  // The bar works while the phone is away too: rows that need it say so.
  items.push({ label: 'Search or ask…', action: { kind: 'ask' }, shortcut: 'ask' })
  if (here || mirror.open) items.push({ label: screenLabel(mirror), action: { kind: 'screen' }, shortcut: 'showScreen' })
  if (mirror.open) {
    if (mirror.recording) items.push({ label: 'Stop recording', action: { kind: 'record' } })
    else if (mirror.live) items.push({ label: 'Record phone screen', action: { kind: 'record' }, shortcut: 'record' })
    items.push({ label: 'Stop showing phone screen', action: { kind: 'screenStop' } })
  }

  items.push(SEPARATOR)
  if (here && phone.device && phone.ringer) {
    const ringer = phone.ringer
    items.push({
      label: 'Ringer',
      submenu: RINGERS.map(({ mode, label }) => ({ label, type: 'radio', checked: ringer === mode, action: { kind: 'ringer', mode } })),
    })
  }
  // Without the phone this computer still keeps its own Do not disturb.
  const dndBoth = here && phone.device
  items.push({ label: dndBoth ? 'Do not disturb' : 'Do not disturb on this computer', type: 'checkbox', checked: state.dnd, action: { kind: 'dnd' }, shortcut: 'dnd' })
  if (here && phone.deep) {
    if (phone.deepActive) {
      const label = phone.deepEndsAt ? `Deep mode until ${untilLabel(phone.deepEndsAt, state.now, state.clock)} · End` : 'Deep mode on · End'
      items.push({ label, action: { kind: 'deepEnd' } })
    } else {
      items.push({
        label: 'Start deep mode',
        submenu: DEEP_LENGTHS.map((minutes, i) => ({ label: `${minutes} min`, action: { kind: 'deepStart', minutes }, ...(i === 0 ? { shortcut: 'deep' as const } : {}) })),
      })
    }
  }
  if (state.pausedUntil > state.now) {
    items.push({ label: `Notifications paused until ${untilLabel(state.pausedUntil, state.now, state.clock)} · Resume`, action: { kind: 'resume' }, shortcut: 'pause' })
  } else {
    items.push({
      label: 'Pause notifications',
      submenu: [
        { label: '1 hour', action: { kind: 'pause', length: 'hour' }, shortcut: 'pause' },
        { label: 'Until tomorrow', action: { kind: 'pause', length: 'tomorrow' } },
      ],
    })
  }

  items.push(SEPARATOR)
  if (here) {
    items.push({ label: 'Send clipboard to phone', action: { kind: 'sendClipboard' }, shortcut: 'sendClipboard' })
    if (phone.camera) items.push({ label: 'Take a photo with the phone', action: { kind: 'photo' }, shortcut: 'photo' })
    if (phone.mic || phone.micOn) items.push({ label: phone.micOn ? 'Stop using the phone as mic' : 'Use the phone as mic', action: { kind: 'mic' } })
    if (phone.headset || phone.headsetOn) items.push({ label: phone.headsetOn ? 'Stop playing sound on the phone' : 'Play sound on the phone', action: { kind: 'headset' } })
    items.push({ label: 'Find my phone', action: { kind: 'findPhone' }, shortcut: 'findPhone' })
  }
  if (phone.recent.length) {
    items.push({
      label: 'Recent notifications',
      submenu: phone.recent.map((notif) => ({ label: notif.label, action: { kind: 'notification', key: notif.key } })),
    })
  }

  items.push(SEPARATOR)
  items.push({ label: 'Open CalmOS', action: { kind: 'open' }, shortcut: 'open' })
  items.push({ label: 'Settings…', action: { kind: 'settings' } })
  items.push({ label: state.update.label, enabled: state.update.enabled, action: { kind: 'update' } })
  items.push({ label: 'Quit CalmOS', action: { kind: 'quit' } })
  return tidy(items)
}

/** "16:15", for when Intl can't format a time at all. */
function plainClock(ms: number): string {
  const d = new Date(ms)
  return `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`
}

/**
 * A clock in [locale], 24-hour when the system asks for it. Never throws: a locale Intl
 * rejects falls back to the default one, and a formatter that still fails gives "16:15".
 */
export function clockFormat(locale: string | undefined, force24: boolean): (ms: number) => string {
  const options: Intl.DateTimeFormatOptions = { hour: 'numeric', minute: '2-digit', ...(force24 ? { hourCycle: 'h23' as const } : {}) }
  let format: Intl.DateTimeFormat | null = null
  for (const tag of [safeLocale(locale), undefined]) {
    try {
      format = new Intl.DateTimeFormat(tag, options)
      break
    } catch (error) {
      console.error(`clock format for locale ${JSON.stringify(locale)} failed:`, error)
    }
  }
  if (!format) return plainClock
  const made = format
  return (ms) => {
    try {
      return made.format(new Date(ms))
    } catch (error) {
      console.error('clock format failed:', error)
      return plainClock(ms)
    }
  }
}
