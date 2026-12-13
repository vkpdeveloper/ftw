// The global shortcuts CalmOS offers, and how two Electron accelerators
// compare. Pure, so the main process, the renderer and tests share it.

import type { OsName } from './bridge'

export const SHORTCUT_IDS = ['ask', 'showScreen', 'findPhone', 'sendClipboard', 'dnd', 'copyCode', 'open', 'photo', 'pause', 'deep', 'reply', 'record'] as const
export type ShortcutId = (typeof SHORTCUT_IDS)[number]

/** The shortcuts besides Ask, kept in Settings.shortcuts. */
export type ExtraShortcutId = Exclude<ShortcutId, 'ask'>

export const isShortcutId = (value: unknown): value is ShortcutId => (SHORTCUT_IDS as readonly unknown[]).includes(value)

/** Who a shortcut is for: one of CalmOS's actions, or a row given a key from the bar (by the row's id). */
export type ShortcutOwner = ShortcutId | { bar: string }

/** A key given to a bar row, as the clash check and Settings see it. */
export interface BarShortcut {
  /** The row's id (shared/palette.ts). */
  id: string
  /** The row's title when the key was set. */
  title: string
  accelerator: string
}

/** Each action's row title in Settings. */
export const SHORTCUT_LABELS: Record<ShortcutId, string> = {
  ask: 'Search or ask',
  showScreen: 'Show phone screen',
  findPhone: 'Find my phone',
  sendClipboard: 'Send clipboard to phone',
  dnd: 'Do not disturb on/off',
  copyCode: 'Copy last code',
  open: 'Open CalmOS',
  photo: 'Take a photo with the phone',
  pause: 'Pause notifications for 1 hour',
  deep: 'Start deep mode for 25 min',
  reply: 'Reply to the latest notification',
  record: 'Record phone screen',
}

/** Each action as named when it already holds a shortcut. */
const HOLDER_NAMES: Record<ShortcutId, string> = {
  ask: 'Search or ask',
  showScreen: 'Show phone screen',
  findPhone: 'Find my phone',
  sendClipboard: 'Send clipboard to phone',
  dnd: 'Do not disturb',
  copyCode: 'Copy last code',
  open: 'Open CalmOS',
  photo: 'Take a photo',
  pause: 'Pause notifications',
  deep: 'Start deep mode',
  reply: 'Reply to the latest notification',
  record: 'Record phone screen',
}

export const ASK_DEFAULT = 'CommandOrControl+Shift+Space'

/**
 * Control, Option and Command with a letter on macOS: macOS gives that trio
 * no letter shortcuts, and skhd setups rarely use all three at once. Ctrl,
 * Alt and Shift with the letter elsewhere.
 */
const trio = (key: string, os: OsName) => (os === 'darwin' ? `CommandOrControl+Control+Alt+${key}` : `CommandOrControl+Alt+Shift+${key}`)

/**
 * Show phone screen and Copy last code are on out of the box, the rest off.
 * A default counts only while the person never chose one (configuredShortcut),
 * and it is registered only when nothing else holds it (ShortcutRegistry.applyAll).
 */
export function defaultShortcut(id: ShortcutId, os: OsName): string {
  if (id === 'ask') return ASK_DEFAULT
  if (id === 'showScreen') return trio('P', os)
  if (id === 'copyCode') return trio('C', os)
  return ''
}

/** What one shortcut is set to: '' when off. A missing extra means its default. */
export function configuredShortcut(settings: { shortcut: string; shortcuts?: Partial<Record<ExtraShortcutId, string>> }, id: ShortcutId, os: OsName): string {
  if (id === 'ask') return typeof settings.shortcut === 'string' ? settings.shortcut : ASK_DEFAULT
  const saved = settings.shortcuts?.[id]
  return typeof saved === 'string' ? saved : defaultShortcut(id, os)
}

/** Whether [id] still has its default because the person never chose one. */
export function isDefaultShortcut(settings: { shortcuts?: Partial<Record<ExtraShortcutId, string>> }, id: ShortcutId): boolean {
  return id !== 'ask' && typeof settings.shortcuts?.[id] !== 'string'
}

/** Whether [id] is set to what it is out of the box, so Settings has nothing to reset. */
export function atDefault(settings: { shortcut: string; shortcuts?: Partial<Record<ExtraShortcutId, string>> }, id: ShortcutId, os: OsName): boolean {
  const now = configuredShortcut(settings, id, os)
  const out = defaultShortcut(id, os)
  return now === out || sameShortcut(now, out, os)
}

/** One key as Settings shows it. A bar row's key is just this; CalmOS's own actions add Reset's info (ShortcutState). */
export interface KeyState {
  /** What it is set to; '' when off. */
  accelerator: string
  /** Registered with the system now. */
  on: boolean
  /** Why it is set but not working. */
  note?: string
}

/** One of CalmOS's actions as Settings shows it: its key, and what Reset would put back. */
export interface ShortcutState extends KeyState {
  /** What Reset puts back; '' when it is off out of the box. */
  default: string
  /** Set to its default, so there is nothing to reset. */
  atDefault: boolean
}

export type SetShortcutOutcome = { ok: true } | { ok: false; reason: string }

// ---- comparing ----------------------------------------------------------

type Mod = 'cmd' | 'ctrl' | 'alt' | 'shift' | 'super'
const MOD_ORDER: Mod[] = ['cmd', 'ctrl', 'alt', 'shift', 'super']

function modOf(part: string, os: OsName): Mod | null {
  const mac = os === 'darwin'
  switch (part.toLowerCase()) {
    case 'commandorcontrol':
    case 'cmdorctrl':
      return mac ? 'cmd' : 'ctrl'
    case 'command':
    case 'cmd':
    case 'super':
    case 'meta':
      return mac ? 'cmd' : 'super'
    case 'control':
    case 'ctrl':
      return 'ctrl'
    case 'alt':
    case 'option':
    case 'altgr':
      return 'alt'
    case 'shift':
      return 'shift'
    default:
      return null
  }
}

const KEY_ALIASES: Record<string, string> = {
  return: 'enter',
  esc: 'escape',
  plus: '+',
  arrowup: 'up',
  arrowdown: 'down',
  arrowleft: 'left',
  arrowright: 'right',
  spacebar: 'space',
  ' ': 'space',
}

/** The parts of an accelerator: its modifiers and its key, or null when it has no key. */
function split(accelerator: string): { mods: string[]; key: string } | null {
  const text = accelerator.trim()
  if (!text) return null
  // "Ctrl++" spells the plus key with the separator.
  if (text.endsWith('++')) return { mods: text.slice(0, -2).split('+').filter(Boolean), key: '+' }
  const parts = text.split('+').map((p) => p.trim())
  const key = parts.pop() ?? ''
  if (!key || parts.some((p) => !p)) return null
  return { mods: parts, key }
}

/**
 * One spelling for an accelerator, so two can be compared: modifiers in a
 * fixed order, CommandOrControl as Command on macOS and Control elsewhere,
 * Option as Alt, and the key in lower case. Null when it can't be read.
 */
export function normalizeAccelerator(accelerator: string, os: OsName): string | null {
  const parts = split(accelerator)
  if (!parts) return null
  const mods = new Set<Mod>()
  for (const part of parts.mods) {
    const mod = modOf(part, os)
    if (!mod) return null
    mods.add(mod)
  }
  const lower = parts.key.toLowerCase()
  if (modOf(lower, os)) return null
  const key = KEY_ALIASES[lower] ?? lower
  return [...MOD_ORDER.filter((m) => mods.has(m)), key].join('+')
}

export function sameShortcut(a: string, b: string, os: OsName): boolean {
  const left = normalizeAccelerator(a, os)
  return left !== null && left === normalizeAccelerator(b, os)
}

/**
 * Not safe as a shortcut that works everywhere: no modifier, or only Shift,
 * which would take over plain typing. Function keys may stand alone, as the
 * recorder allows.
 */
export function unsafeShortcut(accelerator: string, os: OsName): boolean {
  const normal = normalizeAccelerator(accelerator, os)
  if (!normal) return true
  const parts = normal.split('+')
  const key = parts.pop() ?? ''
  if (parts.some((m) => m !== 'shift')) return false
  return !/^f\d{1,2}$/.test(key)
}

// ---- who holds it -------------------------------------------------------

export type Holder =
  | { kind: 'unsafe' }
  | { kind: 'unreadable' }
  /** Another CalmOS action. */
  | { kind: 'calmos'; id: ShortcutId }
  /** A row given this key from the bar. */
  | { kind: 'bar'; title: string }
  /** A shortcut of the system that is switched on; [name] in sentence case. */
  | { kind: 'system'; name: string }
  /** A binding in the person's skhd config; [mode] when it works only in that mode. */
  | { kind: 'skhd'; path: string; line: number; mode?: string }
  /** The system refused to register it: another app holds it. */
  | { kind: 'taken' }

/** Why a shortcut can't be saved, as one plain sentence for Settings. */
export function refusal(holder: Holder, os: OsName): string {
  switch (holder.kind) {
    case 'unsafe':
      return os === 'darwin' ? 'Use Command, Control or Option with it' : os === 'win32' ? 'Use Ctrl, Alt or the Windows key with it' : 'Use Ctrl, Alt or Super with it'
    case 'unreadable':
      return 'This shortcut does not work here'
    case 'calmos':
      return `${HOLDER_NAMES[holder.id]} already uses this`
    case 'bar':
      return `${holder.title} from the bar already uses this`
    case 'system':
      return `${holder.name} already uses this`
    case 'skhd':
      return `Your skhd config uses this${holder.mode ? ` in its ${holder.mode} mode` : ''} (${holder.path}, line ${holder.line})`
    case 'taken':
      return 'Another app is already using this'
  }
}
