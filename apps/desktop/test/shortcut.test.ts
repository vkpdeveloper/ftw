import { expect, test } from 'bun:test'
import { acceleratorFromHotkey, hotkeyFromAccelerator, shortcutKeys, shortcutText } from '../src/renderer/lib/shortcut'

// Bun has no navigator, so TanStack resolves the platform as Linux here.

test('saved accelerators read back as TanStack chords', () => {
  expect(hotkeyFromAccelerator('CommandOrControl+Shift+Space')).toEqual({ mod: true, shift: true, key: 'Space' })
  expect(hotkeyFromAccelerator('Control+Alt+Up')).toEqual({ ctrl: true, alt: true, key: 'ArrowUp' })
})

test('keys show one label each', () => {
  expect(shortcutKeys('CommandOrControl+Shift+Space')).toEqual(['Ctrl', 'Shift', 'Space'])
  expect(shortcutKeys('Super+Alt+K')).toEqual(['Alt', 'Super', 'K'])
})

test('recorded chords save as the accelerator the old recorder wrote', () => {
  expect(acceleratorFromHotkey('Mod+Shift+[Space]')).toBe('CommandOrControl+Shift+Space')
  expect(acceleratorFromHotkey('Mod+Alt+[KeyK]')).toBe('CommandOrControl+Alt+K')
  expect(acceleratorFromHotkey('Meta+[Comma]')).toBe('Super+,')
  expect(acceleratorFromHotkey('Mod+[ArrowUp]')).toBe('CommandOrControl+Up')
  expect(acceleratorFromHotkey('[F5]')).toBe('F5')
})

test('chords that cannot be a system-wide shortcut are refused', () => {
  expect(acceleratorFromHotkey('[KeyK]')).toBeNull()
  expect(acceleratorFromHotkey('Shift+[KeyK]')).toBeNull()
  expect(acceleratorFromHotkey('Mod+[NumpadAdd]')).toBeNull()
})

test('a shortcut reads as one piece of text for tooltips', () => {
  expect(shortcutText('CmdOrCtrl+3')).toBe('Ctrl+3')
  expect(shortcutText('CmdOrCtrl+,')).toBe('Ctrl+,')
})
