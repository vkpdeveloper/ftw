// What the main window's dock shows, kept pure so the dock and tests agree:
// the nine pages in the View menu's order and keys, and the words of each
// tooltip, which is where a page's name shows.

import { menuPages, SETTINGS_ACCELERATOR } from './appmenu'
import type { View } from './bridge'

/** Pages that work before any phone is paired. */
export const WITHOUT_PHONE: ReadonlySet<View> = new Set<View>(['home', 'time', 'settings'])

export interface DockItem {
  view: View
  label: string
  accelerator: string
  /** Dimmed: it needs a phone and none is paired. A click opens pairing on Home. */
  off: boolean
}

/**
 * The dock's main pill: the pages in View menu order with their Cmd 1 to 9
 * keys, without Assistant (it opens from the Ask pill's menu and Cmd 0) and
 * without [hidden] pages, the ones the phone's build can't fill. Settings is
 * a round button of its own ([SETTINGS_ITEM]).
 */
export function dockItems(hidden: readonly View[], paired: boolean): DockItem[] {
  return menuPages(hidden)
    .filter((page) => page.view !== 'chats')
    .map((page) => ({ view: page.view, label: page.label, accelerator: `CmdOrCtrl+${page.key}`, off: !paired && !WITHOUT_PHONE.has(page.view) }))
}

export const SETTINGS_ITEM: DockItem = { view: 'settings', label: 'Settings', accelerator: SETTINGS_ACCELERATOR, off: false }

/** What a dimmed page says, to the eye and to screen readers. */
export const offLabel = (label: string) => `${label}: pair a phone to use`

/** The tooltip: "Messages ⌘3", with [keys] writing the shortcut for this system; why it is dimmed while it is. */
export function dockTip(item: DockItem, keys: (accelerator: string) => string): string {
  return item.off ? offLabel(item.label) : `${item.label} ${keys(item.accelerator)}`
}
