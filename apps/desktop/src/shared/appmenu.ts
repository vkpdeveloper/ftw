// The app menu's pages and the shortcuts that work inside CalmOS's own
// windows. Pure, so the menu (main), the dock and Settings (renderer) and
// tests agree on one order and one set of keys.

import type { View } from './bridge'
import { MIRROR_ACCELERATORS } from './mirrormenu'

/**
 * The View menu in dock order, each with the key that opens it with Command
 * (Ctrl elsewhere): the nine pages on 1 to 9, Assistant on 0.
 */
export const MENU_PAGES: readonly { view: View; label: string; key: string }[] = [
  { view: 'home', label: 'Home', key: '1' },
  { view: 'notifications', label: 'Notifications', key: '2' },
  { view: 'messages', label: 'Messages', key: '3' },
  { view: 'calls', label: 'Calls', key: '4' },
  { view: 'photos', label: 'Photos', key: '5' },
  { view: 'files', label: 'Phone files', key: '6' },
  { view: 'apps', label: 'Apps', key: '7' },
  { view: 'lists', label: 'Lists', key: '8' },
  { view: 'time', label: 'Screen time', key: '9' },
  { view: 'chats', label: 'Assistant', key: '0' },
]

export const SETTINGS_ACCELERATOR = 'CmdOrCtrl+,'

/** The View menu's pages, without [hidden] ones (pages the phone's build can't fill). The rest keep their keys. */
export function menuPages(hidden: readonly View[] = []) {
  return MENU_PAGES.filter((page) => !hidden.includes(page.view))
}

/** The shortcut that opens [view] inside CalmOS, or null when it has none. */
export function pageAccelerator(view: View): string | null {
  if (view === 'settings') return SETTINGS_ACCELERATOR
  const page = MENU_PAGES.find((p) => p.view === view)
  return page ? `CmdOrCtrl+${page.key}` : null
}

export interface InAppShortcut {
  label: string
  accelerator: string
}

/** The keys that work while a CalmOS window is in front, for the read-only list in Settings. */
export function inAppShortcuts(hidden: readonly View[] = []): { main: InAppShortcut[]; phoneScreen: InAppShortcut[] } {
  return {
    main: [
      ...menuPages(hidden).map((page) => ({ label: page.label, accelerator: `CmdOrCtrl+${page.key}` })),
      { label: 'Settings', accelerator: SETTINGS_ACCELERATOR },
      { label: 'Search the page', accelerator: 'CmdOrCtrl+F' },
    ],
    phoneScreen: [
      { label: 'Save screenshot', accelerator: MIRROR_ACCELERATORS.save },
      { label: 'Copy screenshot', accelerator: MIRROR_ACCELERATORS.copy },
      { label: 'Record video', accelerator: MIRROR_ACCELERATORS.record },
      { label: 'Rotate', accelerator: MIRROR_ACCELERATORS.rotate },
      { label: 'Always on top', accelerator: MIRROR_ACCELERATORS.onTop },
    ],
  }
}

/** The CalmOS website, as the first run links it. */
export const CALMOS_SITE = 'https://calmos.app'

export interface DiagnosticsInput {
  version: string
  os: string
  osVersion: string
  arch: string
  look: string
  phones: { name: string; connected: boolean; path: string | null; unshared?: readonly string[] }[]
  /** The phone everything acts on, by name. */
  focused: string | null
  features: readonly string[]
  keychain?: string
  update: string
  shortcuts: { label: string; accelerator: string; on: boolean; note?: string }[]
}

/**
 * Help > Copy diagnostics: plain lines to paste into a bug report. Names,
 * versions and states only; no keys, addresses or messages.
 */
export function diagnosticsText(d: DiagnosticsInput): string {
  const lines = [
    `CalmOS ${d.version}`,
    `System: ${d.os} ${d.osVersion} (${d.arch})`,
    `Look: ${d.look}`,
    `Updates: ${d.update}`,
    `Phones: ${d.phones.length || 'none paired'}`,
    ...d.phones.map((p) => {
      const state = p.connected ? `connected${p.path ? ` over ${p.path}` : ''}` : 'away'
      const unshared = p.unshared?.length ? `, can't share ${p.unshared.join(', ')}` : ''
      return `  ${p.name}${p.name === d.focused ? ' (in use)' : ''}: ${state}${unshared}`
    }),
    ...(d.features.length ? [`Features: ${d.features.join(', ')}`] : []),
    ...(d.keychain ? [`Login keychain: ${d.keychain}`] : []),
    'Shortcuts:',
    ...d.shortcuts.map((s) => `  ${s.label}: ${s.accelerator ? `${s.accelerator}${s.on ? '' : ' (not working)'}` : 'off'}${s.note ? ` (${s.note})` : ''}`),
  ]
  return `${lines.join('\n')}\n`
}
