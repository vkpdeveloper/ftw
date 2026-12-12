// The phone buttons under the mirror and the More menu beside them. Pure, so
// the page that draws them, the window's own menu in main, and tests agree on
// what shows for which phone.
//
// A phone that lists `launcher` opens its home screen's own pages: the bell
// opens its Notifications page and the grid its app list, which show in the
// mirror (the system shade and quick settings don't help there). Those, and
// the More menu, need no control: they are what the computer may already do
// from its own window (open apps, Do not disturb, profiles, volume). Back,
// home and recents replay input on the phone, so they come with control only.
// An older phone keeps the old five buttons, with control only.

import type { ControlNav, DeviceStatus, ProfileState } from './protocol'

/** The home screen's pages `launcher.open` takes. */
export const LAUNCHER_SCREENS = ['notifications', 'apps', 'search', 'tasks', 'settings'] as const
export type LauncherScreen = (typeof LAUNCHER_SCREENS)[number]

/** What `launcher.open` takes: a page, or Android's Do not disturb access page. */
export type LauncherTarget = LauncherScreen | 'dnd_access'

export const isLauncherScreen = (value: unknown): value is LauncherScreen => (LAUNCHER_SCREENS as readonly unknown[]).includes(value)

/** The `launcher.caps` reply: the pages that open now (a profile can hide some), and whether Do not disturb can change. */
export interface LauncherCaps {
  screens: LauncherScreen[]
  dndAccess: boolean
}

/** Until the phone answers: every page, and Do not disturb as it says. */
export const ASSUMED_CAPS: LauncherCaps = { screens: [...LAUNCHER_SCREENS], dndAccess: true }

/** A `launcher.caps` reply, or null when it isn't one. Pages this computer doesn't know are left out. */
export function parseLauncherCaps(reply: unknown): LauncherCaps | null {
  if (!reply || typeof reply !== 'object') return null
  const { screens, dndAccess } = reply as { screens?: unknown; dndAccess?: unknown }
  if (!Array.isArray(screens)) return null
  return { screens: LAUNCHER_SCREENS.filter((s) => screens.includes(s)), dndAccess: dndAccess !== false }
}

export type PillId = 'back' | 'home' | 'recents' | 'notifications' | 'quick_settings' | 'apps' | 'more'

/** What a pill button does: a phone button (control), a home screen page, or the More menu. */
export type PillRun = { kind: 'nav'; action: ControlNav } | { kind: 'open'; screen: LauncherScreen } | { kind: 'more' }

export interface PillButton {
  id: PillId
  label: string
  run: PillRun
}

const nav = (id: PillId, action: ControlNav, label: string): PillButton => ({ id, label, run: { kind: 'nav', action } })
const open = (id: PillId, screen: LauncherScreen, label: string): PillButton => ({ id, label, run: { kind: 'open', screen } })

/** The old five, for a phone without `launcher`. */
export const OLD_PILL: readonly PillButton[] = [
  nav('back', 'back', 'Back'),
  nav('home', 'home', 'Home'),
  nav('recents', 'recents', 'Recent apps'),
  nav('notifications', 'notifications', 'Notifications'),
  nav('quick_settings', 'quick_settings', 'Quick settings'),
]

export interface PillInput {
  /** This computer controls the phone through the share. */
  control: boolean
  /** The phone lists `launcher` for this computer. */
  launcher: boolean
  /** The phone's `launcher.caps`, or null until it answers. */
  caps: LauncherCaps | null
  /** The More menu has something in it. */
  more: boolean
}

/** The buttons under the phone, in order; none hides the pill. */
export function pillButtons({ control, launcher, caps, more }: PillInput): PillButton[] {
  if (!launcher) return control ? [...OLD_PILL] : []
  const screens = (caps ?? ASSUMED_CAPS).screens
  const out: PillButton[] = control ? OLD_PILL.slice(0, 3) : []
  if (screens.includes('notifications')) out.push(open('notifications', 'notifications', 'Notifications'))
  if (screens.includes('apps')) out.push(open('apps', 'apps', 'All apps'))
  if (more) out.push({ id: 'more', label: 'More', run: { kind: 'more' } })
  return out
}

/** The tooltip of a pill button: what it does on the phone. */
export function pillTip(button: PillButton): string {
  if (button.run.kind === 'more') return 'More for the phone'
  if (button.run.kind === 'open') return button.run.screen === 'apps' ? 'Open all apps on the phone' : 'Open notifications on the phone'
  return button.label
}

/** A page in the More menu. */
export interface MoreScreen {
  screen: Extract<LauncherScreen, 'search' | 'tasks' | 'settings'>
  label: string
  tip: string
}

export interface MoreDnd {
  on: boolean
  /** False until Do not disturb access is allowed on the phone; [reason] says so. */
  allowed: boolean
  reason?: string
}

export interface MoreMenu {
  screens: MoreScreen[]
  dnd: MoreDnd | null
  profile: ProfileState | null
  volume: boolean
}

export const DND_REASON = 'Allow Do not disturb access on the phone first'

const MORE_SCREENS: readonly MoreScreen[] = [
  { screen: 'search', label: 'Search', tip: 'Open search on the phone' },
  { screen: 'tasks', label: 'Tasks', tip: 'Open tasks on the phone' },
  { screen: 'settings', label: 'Settings', tip: "Open the home screen's settings on the phone" },
]

export interface MoreInput {
  launcher: boolean
  caps: LauncherCaps | null
  /** device.status, while the phone lists `device`. */
  device: DeviceStatus | null
  /** profile.state, while the phone lists `profiles`. */
  profile: ProfileState | null
}

/** What the More menu holds. Only a phone that lists `launcher` gets one, so an older phone keeps the old pill. */
export function moreMenu({ launcher, caps, device, profile }: MoreInput): MoreMenu {
  if (!launcher) return { screens: [], dnd: null, profile: null, volume: false }
  const known = caps ?? ASSUMED_CAPS
  const allowed = known.dndAccess
  return {
    screens: MORE_SCREENS.filter((s) => known.screens.includes(s.screen)),
    dnd: device ? { on: device.dnd, allowed, ...(allowed ? {} : { reason: DND_REASON }) } : null,
    profile: profile && profile.profiles.length > 1 ? profile : null,
    volume: device !== null,
  }
}

export const hasMore = (menu: MoreMenu): boolean => menu.screens.length > 0 || menu.dnd !== null || menu.profile !== null || menu.volume

/** The `device.volume` reply, or null when it isn't one. */
export interface Volume {
  level: number
  min: number
  max: number
}

export function parseVolume(reply: unknown): Volume | null {
  if (!reply || typeof reply !== 'object') return null
  const { level, min, max } = reply as Record<string, unknown>
  if (typeof level !== 'number' || typeof max !== 'number' || !Number.isFinite(level) || !Number.isFinite(max)) return null
  const low = typeof min === 'number' && Number.isFinite(min) ? min : 0
  if (max <= low) return null
  return { level: Math.min(max, Math.max(low, level)), min: low, max }
}

/** How full the volume is, 0..1. */
export const volumeShare = (v: Volume): number => (v.level - v.min) / (v.max - v.min)

/**
 * Where the More menu opens: above the pill, its right edge at [anchorRight]
 * (the More button's), kept [margin] inside the window. [bottom] is from the
 * window's bottom, so the menu grows upward to fit what it holds, up to
 * [maxHeight].
 */
export function morePlacement(
  window: { width: number; height: number },
  pillTop: number,
  anchorRight: number,
  width: number,
  gap = 8,
  margin = 8,
): { x: number; bottom: number; width: number; maxHeight: number } {
  const w = Math.max(0, Math.min(width, window.width - 2 * margin))
  const x = Math.round(Math.max(margin, Math.min(window.width - margin - w, anchorRight - w)))
  return { x, bottom: Math.round(window.height - pillTop + gap), width: w, maxHeight: Math.max(0, Math.round(pillTop - gap - margin)) }
}

/**
 * What of the window's own controls shows. They show while the pointer is
 * near or once the share has ended, and also for as long as the More menu is
 * open: the open menu is closed only by Escape, a click elsewhere or a pick.
 * Tying the menu to the pointer made it flicker, as a pointer event the window
 * drops for a moment hid the menu, and the menu going changed the window's drag
 * areas, which brought the pointer back and the menu with it, over and over.
 */
export function frameShows({
  pointerNear,
  ended,
  moreOpen,
  moreButton,
}: {
  pointerNear: boolean
  ended: boolean
  /** The More menu was opened and not closed since. */
  moreOpen: boolean
  /** The phone buttons hold a More button: a live share whose phone offers something for it. */
  moreButton: boolean
}): { controls: boolean; more: boolean } {
  const more = moreOpen && moreButton
  return { controls: pointerNear || ended || more, more }
}

/** The window menu's phone items, from the page: only what the page offers. */
export interface LauncherMenuState {
  screens: LauncherScreen[]
  dnd?: { on: boolean; allowed: boolean }
  profiles?: { id: string; name: string; active: boolean }[]
}

/** [state] from the page, kept to what the menu can show. */
export function readLauncherMenu(state: unknown): LauncherMenuState {
  const s = state && typeof state === 'object' ? (state as Record<string, unknown>) : {}
  const screens = Array.isArray(s.screens) ? LAUNCHER_SCREENS.filter((x) => (s.screens as unknown[]).includes(x)) : []
  const out: LauncherMenuState = { screens }
  const dnd = s.dnd && typeof s.dnd === 'object' ? (s.dnd as Record<string, unknown>) : null
  if (dnd) out.dnd = { on: dnd.on === true, allowed: dnd.allowed === true }
  if (Array.isArray(s.profiles)) {
    const profiles = s.profiles
      .filter((p): p is Record<string, unknown> => !!p && typeof p === 'object')
      .filter((p) => typeof p.id === 'string' && typeof p.name === 'string' && p.id.length > 0 && p.id.length <= 100)
      .slice(0, 20)
      .map((p) => ({ id: p.id as string, name: (p.name as string).slice(0, 60), active: p.active === true }))
    if (profiles.length > 1) out.profiles = profiles
  }
  return out
}

/** A page's name in the window menu. */
export const MENU_LABEL: Record<LauncherScreen, string> = {
  notifications: 'Notifications',
  apps: 'All apps',
  search: 'Search',
  tasks: 'Tasks',
  settings: 'Settings',
}

/** The window menu's phone items for what the pill and the More menu offer now. */
export function launcherMenuState(pill: readonly PillButton[], more: MoreMenu): LauncherMenuState {
  const opened = pill.flatMap((b) => (b.run.kind === 'open' ? [b.run.screen] : []))
  const out: LauncherMenuState = { screens: [...opened, ...more.screens.map((s) => s.screen)] }
  if (more.dnd) out.dnd = { on: more.dnd.on, allowed: more.dnd.allowed }
  const profile = more.profile
  if (profile) out.profiles = profile.profiles.map((p) => ({ id: p.id, name: p.name, active: p.id === profile.id }))
  return out
}
