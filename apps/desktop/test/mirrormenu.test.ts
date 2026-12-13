import { describe, expect, test } from 'bun:test'
import { DEFAULT_MIRROR_PREFS } from '../src/shared/mirrorframe'
import { advancedHeld, keyboardHelp, mirrorShortcut, shortcutLabel, showsAdvanced, type KeyLike } from '../src/shared/mirrormenu'
import { typingKey } from '../src/renderer/lib/typing'

const press = (key: string, mods: Partial<KeyLike> = {}): KeyLike => ({ key, metaKey: false, ctrlKey: false, shiftKey: false, altKey: false, ...mods })

describe('window shortcuts', () => {
  test('Command on a Mac', () => {
    expect(mirrorShortcut(press('s', { metaKey: true }), true)).toBe('save')
    expect(mirrorShortcut(press('C', { metaKey: true, shiftKey: true }), true)).toBe('copy')
    expect(mirrorShortcut(press('r', { metaKey: true }), true)).toBe('rotate')
    expect(mirrorShortcut(press('T', { metaKey: true, shiftKey: true }), true)).toBe('onTop')
  })

  test('Ctrl elsewhere', () => {
    expect(mirrorShortcut(press('s', { ctrlKey: true }), false)).toBe('save')
    expect(mirrorShortcut(press('C', { ctrlKey: true, shiftKey: true }), false)).toBe('copy')
    expect(mirrorShortcut(press('r', { ctrlKey: true }), false)).toBe('rotate')
    expect(mirrorShortcut(press('T', { ctrlKey: true, shiftKey: true }), false)).toBe('onTop')
    expect(mirrorShortcut(press('s', { metaKey: true }), false)).toBeNull()
  })

  test('the phone keeps its own shortcuts and plain keys', () => {
    expect(mirrorShortcut(press('c', { metaKey: true }), true)).toBeNull()
    expect(mirrorShortcut(press('s'), true)).toBeNull()
    expect(mirrorShortcut(press('s', { metaKey: true, altKey: true }), true)).toBeNull()
    expect(mirrorShortcut(press('R', { metaKey: true, shiftKey: true }), true)).toBeNull()
  })

  test('none of them is sent to a controlled phone', () => {
    for (const mac of [true, false]) {
      const mod = mac ? { metaKey: true } : { ctrlKey: true }
      for (const e of [press('s', mod), press('C', { ...mod, shiftKey: true }), press('r', mod), press('T', { ...mod, shiftKey: true })]) {
        expect(mirrorShortcut(e, mac)).not.toBeNull()
        expect(typingKey(e, mac)).toBeNull()
      }
    }
  })
})

describe('Advanced', () => {
  test('Option on a Mac and Shift elsewhere reveal it', () => {
    expect(advancedHeld({ altKey: true, shiftKey: false }, true)).toBe(true)
    expect(advancedHeld({ altKey: false, shiftKey: true }, true)).toBe(false)
    expect(advancedHeld({ altKey: false, shiftKey: true }, false)).toBe(true)
    expect(advancedHeld({ altKey: true, shiftKey: false }, false)).toBe(false)
  })

  test('hidden by default, and shown while anything in it is on', () => {
    expect(showsAdvanced(false, DEFAULT_MIRROR_PREFS)).toBe(false)
    expect(showsAdvanced(true, DEFAULT_MIRROR_PREFS)).toBe(true)
    expect(showsAdvanced(false, { ...DEFAULT_MIRROR_PREFS, delay: true })).toBe(true)
    expect(showsAdvanced(false, { ...DEFAULT_MIRROR_PREFS, lowLatency: true })).toBe(true)
    expect(showsAdvanced(false, { ...DEFAULT_MIRROR_PREFS, thermal: true })).toBe(true)
  })
})

describe('the keyboard and mouse card', () => {
  test('writes shortcuts the way each system does', () => {
    expect(shortcutLabel('S', true)).toBe('⌘S')
    expect(shortcutLabel('C', true, true)).toBe('⌘⇧C')
    expect(shortcutLabel('C', false, true)).toBe('Ctrl+Shift+C')
  })

  test('lists the window keys and what control does, with pinch only where the phone takes it', () => {
    const [window, control] = keyboardHelp(true, false)
    expect(window.rows.map((r) => r.keys)).toContain('⌘S')
    expect(window.rows.map((r) => r.keys)).toContain('⌘⇧T')
    expect(control.rows).toContainEqual({ keys: 'Right click', does: 'Back' })
    expect(control.rows).toContainEqual({ keys: 'Escape', does: 'Back' })
    expect(control.rows.some((r) => r.keys === 'F6')).toBe(true)
    expect(control.rows.some((r) => r.does === 'Zoom')).toBe(false)
    expect(keyboardHelp(false, true)[1].rows).toContainEqual({ keys: 'Pinch, or Alt and drag', does: 'Zoom' })
  })

  test('the words are plain, with no dashes', () => {
    for (const section of keyboardHelp(true, true)) {
      for (const row of section.rows) {
        expect(row.does).not.toMatch(/[–—]/)
        expect(row.does[0]).toBe(row.does[0].toUpperCase())
      }
    }
  })
})
