import { detectPlatform, formatForDisplay, parseHotkey, PUNCTUATION_CODE_MAP, type HotkeyChord, type RawHotkeyChord, type RawModifiers } from '@tanstack/react-hotkeys'

// The Ask shortcut is saved as an Electron accelerator, because main registers it
// system-wide with globalShortcut. The renderer records and shows it with TanStack
// Hotkeys. Both directions of that conversion live here and nowhere else.

const MODIFIERS: Record<string, keyof RawModifiers> = {
  CommandOrControl: 'mod',
  CmdOrCtrl: 'mod',
  Command: 'meta',
  Cmd: 'meta',
  Super: 'meta',
  Meta: 'meta',
  Control: 'ctrl',
  Ctrl: 'ctrl',
  Alt: 'alt',
  Option: 'alt',
  Shift: 'shift',
}

/** Electron key names that TanStack spells differently. */
const TO_HOTKEY_KEYS: Record<string, string> = { Up: 'ArrowUp', Down: 'ArrowDown', Left: 'ArrowLeft', Right: 'ArrowRight', Return: 'Enter', Esc: 'Escape', Plus: '+' }

/** Physical key codes Electron accepts under the same name. */
const SAME_NAME = new Set(['Space', 'Tab', 'Enter', 'Escape', 'Backspace', 'Delete', 'Insert', 'Home', 'End', 'PageUp', 'PageDown'])
/** Physical key codes Electron names differently: arrows, and punctuation by its character. */
const RENAMED: Record<string, string> = { ArrowUp: 'Up', ArrowDown: 'Down', ArrowLeft: 'Left', ArrowRight: 'Right', ...PUNCTUATION_CODE_MAP }

export function hotkeyFromAccelerator(accelerator: string): RawHotkeyChord {
  const parts = accelerator.split('+')
  const key = parts.pop() ?? ''
  const modifiers: RawModifiers = {}
  for (const part of parts) {
    const modifier = MODIFIERS[part]
    if (modifier) modifiers[modifier] = true
  }
  return { ...modifiers, key: TO_HOTKEY_KEYS[key] ?? key }
}

/** One label per key, in the order each system writes them: ⇧ ⌘ Space on macOS, Ctrl Shift Space elsewhere. */
export function shortcutKeys(accelerator: string): string[] {
  return formatForDisplay(hotkeyFromAccelerator(accelerator), { parts: true, keyLabels: { Space: 'Space' } })
}

/** A shortcut as one short piece of text for a tooltip or a button: ⌘3 on macOS, Ctrl+3 elsewhere. */
export function shortcutText(accelerator: string): string {
  return shortcutKeys(accelerator).join(detectPlatform() === 'mac' ? '' : '+')
}

/** A physical code, or a logical letter, digit or named key, to Electron's name for it. */
function electronKey(code: string): string | null {
  if (/^[A-Z0-9]$/.test(code)) return code
  if (/^Key[A-Z]$/.test(code)) return code.slice(3)
  if (/^Digit\d$/.test(code)) return code.slice(5)
  if (/^Numpad\d$/.test(code)) return `num${code.slice(6)}`
  if (/^F\d{1,2}$/.test(code)) return code
  if (SAME_NAME.has(code)) return code
  return RENAMED[code] ?? null
}

/**
 * A recorded chord as an Electron accelerator, or null when it can't work as a
 * system-wide shortcut: a key Electron can't name, or no modifier besides Shift
 * (only function keys may stand alone).
 */
export function acceleratorFromHotkey(hotkey: HotkeyChord): string | null {
  const mac = detectPlatform() === 'mac'
  const parsed = parseHotkey(hotkey)
  const key = electronKey(parsed.code ?? parsed.key ?? '')
  if (!key) return null
  const modifiers: string[] = []
  if (mac ? parsed.meta : parsed.ctrl) modifiers.push('CommandOrControl')
  if (mac && parsed.ctrl) modifiers.push('Control')
  if (!mac && parsed.meta) modifiers.push('Super')
  if (parsed.alt) modifiers.push('Alt')
  if (parsed.shift) modifiers.push('Shift')
  if (!modifiers.some((m) => m !== 'Shift') && !/^F\d/.test(key)) return null
  return [...modifiers, key].join('+')
}
