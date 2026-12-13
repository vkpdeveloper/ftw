// The phone screen window's menu and keys: its shortcuts, the hidden
// Advanced submenu, and the Keyboard and mouse card. Pure, so main (which
// builds the menu) and the page (which takes the keys) agree, and tests can
// run it.

import type { MirrorPrefs } from './mirrorframe'
import { MIRROR_TESTS } from './mirrortests'

/** What a window shortcut does; Record video's Cmd or Ctrl+Shift+R is the recorder's own (recording.tsx). */
export type MirrorShortcut = 'save' | 'copy' | 'rotate' | 'onTop'

/** The shortcuts as Electron accelerators, for the menu to show beside each item. */
export const MIRROR_ACCELERATORS: Record<MirrorShortcut | 'record', string> = {
  save: 'CmdOrCtrl+S',
  copy: 'CmdOrCtrl+Shift+C',
  record: 'CmdOrCtrl+Shift+R',
  rotate: 'CmdOrCtrl+R',
  onTop: 'CmdOrCtrl+Shift+T',
}

export interface KeyLike {
  key: string
  metaKey: boolean
  ctrlKey: boolean
  shiftKey: boolean
  altKey: boolean
}

/**
 * The window's own shortcut a key press is, or null. Command on a Mac, Ctrl
 * elsewhere; none of these go to the phone while it is controlled, as the
 * phone takes Command or Ctrl only with A, C, X, V, Z and Y, and C and Y only
 * without Shift (renderer/lib/typing.ts).
 */
export function mirrorShortcut(e: KeyLike, mac: boolean): MirrorShortcut | null {
  const command = mac ? e.metaKey && !e.ctrlKey : e.ctrlKey && !e.metaKey
  if (!command || e.altKey) return null
  switch (e.key.toLowerCase()) {
    case 's':
      return e.shiftKey ? null : 'save'
    case 'c':
      return e.shiftKey ? 'copy' : null
    case 'r':
      return e.shiftKey ? null : 'rotate'
    case 't':
      return e.shiftKey ? 'onTop' : null
  }
  return null
}

/** Option on a Mac, Shift elsewhere, held while the menu opens: it shows Advanced. */
export function advancedHeld(e: Pick<KeyLike, 'altKey' | 'shiftKey'>, mac: boolean): boolean {
  return mac ? e.altKey : e.shiftKey
}

/** The modifier [advancedHeld] reads, as a key name, to follow it between key presses. */
export const advancedKey = (mac: boolean) => (mac ? 'Alt' : 'Shift')

type AdvancedPrefs = Pick<MirrorPrefs, 'delay' | 'lowLatency' | (typeof MIRROR_TESTS)[number]['key']>

/**
 * Advanced (Show delay, Copy delay stats and the test switches) shows when
 * [held], and also while any of it is on, so what was turned on there can
 * always be turned off again.
 */
export function showsAdvanced(held: boolean, prefs: AdvancedPrefs): boolean {
  return held || prefs.delay || prefs.lowLatency || MIRROR_TESTS.some(({ key }) => prefs[key])
}

export interface KeyHelpRow {
  keys: string
  does: string
}

export interface KeyHelpSection {
  title: string
  rows: KeyHelpRow[]
}

/** A shortcut as the system writes it: ⌘⇧C on a Mac, Ctrl+Shift+C elsewhere. */
export function shortcutLabel(key: string, mac: boolean, shift = false): string {
  return mac ? `⌘${shift ? '⇧' : ''}${key}` : `Ctrl+${shift ? 'Shift+' : ''}${key}`
}

/**
 * What the Keyboard and mouse card lists: the window's shortcuts, then what
 * the keyboard and mouse do on the phone while it is controlled. [pinch]:
 * the phone takes a pinch (it lists `pinch`).
 */
export function keyboardHelp(mac: boolean, pinch: boolean): KeyHelpSection[] {
  const k = (key: string, shift = false) => shortcutLabel(key, mac, shift)
  const option = mac ? 'Option' : 'Alt'
  return [
    {
      title: 'This window',
      rows: [
        { keys: k('S'), does: 'Save screenshot' },
        { keys: k('C', true), does: 'Copy screenshot' },
        { keys: k('R', true), does: 'Record video, again to stop' },
        { keys: k('R'), does: 'Rotate' },
        { keys: k('T', true), does: 'Always on top' },
        { keys: 'Right click around the phone', does: 'Options' },
        { keys: `${mac ? 'Option' : 'Shift'} while opening Options`, does: 'Advanced options' },
      ],
    },
    {
      title: 'While you control the phone',
      rows: [
        { keys: 'Click', does: 'Tap' },
        { keys: 'Drag', does: 'Swipe' },
        { keys: 'Scroll', does: 'Scroll' },
        ...(pinch ? [{ keys: `Pinch, or ${option} and drag`, does: 'Zoom' }] : []),
        { keys: 'Right click', does: 'Back' },
        { keys: 'Middle click', does: 'Home' },
        { keys: 'Escape', does: 'Back' },
        { keys: 'Type', does: 'Types on the phone' },
        { keys: `${k('A')}, ${k('C')}, ${k('X')}`, does: 'Select all, copy, cut on the phone' },
        { keys: k('V'), does: "Paste this computer's text" },
        { keys: `${k('Z')}, ${k('Z', true)}`, does: 'Undo, redo' },
        { keys: 'F6', does: "The window's buttons; Escape goes back" },
      ],
    },
  ]
}
