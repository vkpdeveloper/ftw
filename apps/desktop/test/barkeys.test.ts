import { describe, expect, test } from 'bun:test'
import { BarMirror, cleanBarFile } from '../src/main/barmirror'
import { cleanBarAction } from '../src/main/barrun'
import { cleanBarKeys, keyable, keyPress, MAX_BAR_KEYS, withBarKey, withoutBarKey, type BarKey } from '../src/shared/barkeys'
import { findHolder, parseSkhd, systemShortcuts, type ClashInputs } from '../src/main/hotkeys'
import { refusal } from '../src/shared/shortcuts'

const RING: BarKey = { id: 'cmd:ring', title: 'Ring my phone', accelerator: 'CommandOrControl+Alt+R', action: { do: 'ring', on: true } }
const ALARM: BarKey = { id: 'cmd:alarm', title: 'Set an alarm', accelerator: 'CommandOrControl+Alt+A', fill: 'alarm ' }

describe('keys given to bar rows', () => {
  test('only rows kept by id can have one, not rows made from the typed text', () => {
    expect(keyable('cmd:ring')).toBe(true)
    expect(keyable('contact:12')).toBe(true)
    expect(keyable('q:text:1:2222:0')).toBe(false)
    expect(keyable('q:ponshi')).toBe(false)
  })

  test('read back from disk with only what they may hold; one per row, capped', () => {
    const raw = [
      { ...RING, extra: 1 },
      { ...RING, accelerator: 'CommandOrControl+Alt+X' },
      ALARM,
      { id: 'q:text:1', title: 'Text', accelerator: 'Alt+T', action: { do: 'sms', address: '1', body: 'hi' } },
      { id: 'cmd:bad', title: 'Bad', accelerator: 'Alt+B', action: { do: 'nope' } },
      { id: 'cmd:none', title: '', accelerator: 'Alt+N', action: { do: 'ring', on: true } },
      'junk',
    ]
    expect(cleanBarKeys(raw, cleanBarAction)).toEqual([RING, ALARM])
    expect(cleanBarKeys('junk', cleanBarAction)).toEqual([])
    const many = Array.from({ length: MAX_BAR_KEYS + 5 }, (_, i) => ({ ...RING, id: `app:${i}` }))
    expect(cleanBarKeys(many, cleanBarAction)).toHaveLength(MAX_BAR_KEYS)
  })

  test('a new key for a row replaces its old one in place; others are added last, up to the cap', () => {
    const list = withBarKey([RING], ALARM)!
    expect(list.map((k) => k.id)).toEqual(['cmd:ring', 'cmd:alarm'])
    const changed = withBarKey(list, { ...RING, accelerator: 'F6' })!
    expect(changed.map((k) => [k.id, k.accelerator])).toEqual([
      ['cmd:ring', 'F6'],
      ['cmd:alarm', 'CommandOrControl+Alt+A'],
    ])
    const full = Array.from({ length: MAX_BAR_KEYS }, (_, i) => ({ ...RING, id: `app:${i}` }))
    expect(withBarKey(full, ALARM)).toBeNull()
    expect(withBarKey(full, { ...full[3], accelerator: 'F7' })).toHaveLength(MAX_BAR_KEYS)
    expect(withoutBarKey(list, 'cmd:ring')).toEqual([ALARM])
  })

  test('a key runs the row as it is now, else as it was; a row that types opens the bar', () => {
    expect(keyPress(RING, { action: { do: 'ring', on: false } })).toEqual({ run: { do: 'ring', on: false } })
    expect(keyPress(RING, null)).toEqual({ run: { do: 'ring', on: true } })
    expect(keyPress(ALARM, { action: null, fill: 'alarm ', local: 'fill' })).toEqual({ open: 'alarm ' })
    expect(keyPress(ALARM, null)).toEqual({ open: 'alarm ' })
  })

  test('kept in bar.json beside the memory, and cleared on their own', () => {
    expect(cleanBarFile({ keys: [RING, { nope: 1 }] }).keys).toEqual([RING])
    let saves = 0
    const store = new BarMirror('darwin', { keys: [RING] }, { live: () => null, rates: () => null, send: () => {}, save: () => void saves++ }, 5)
    expect(store.keys).toEqual([RING])
    expect(store.data().keys).toEqual({ 'cmd:ring': 'CommandOrControl+Alt+R' })
    store.setKeys([])
    expect(store.saved.keys).toEqual([])
    expect(saves).toBe(1)
  })
})

describe('clashes for keys from the bar', () => {
  const inputs = (over: Partial<ClashInputs> = {}): ClashInputs => ({
    os: 'darwin',
    own: { ask: 'CommandOrControl+Shift+Space', showScreen: 'CommandOrControl+Control+Alt+P' },
    bar: [RING, ALARM],
    system: systemShortcuts(null),
    skhd: [{ path: '~/.config/skhd/skhdrc', bindings: parseSkhd('alt - h : x\n') }],
    ...over,
  })

  test("an action can't take a row's key, and says whose it is", () => {
    const holder = findHolder('findPhone', 'Command+Alt+R', inputs())
    expect(holder).toEqual({ kind: 'bar', title: 'Ring my phone' })
    expect(refusal(holder!, 'darwin')).toBe('Ring my phone from the bar already uses this')
  })

  test("a row can't take an action's key, another row's, the system's or skhd's; its own is fine", () => {
    expect(findHolder({ bar: 'app:x' }, 'CommandOrControl+Shift+Space', inputs())).toEqual({ kind: 'calmos', id: 'ask' })
    expect(findHolder({ bar: 'app:x' }, 'CommandOrControl+Alt+A', inputs())).toEqual({ kind: 'bar', title: 'Set an alarm' })
    expect(findHolder({ bar: 'cmd:alarm' }, 'CommandOrControl+Alt+A', inputs())).toBeNull()
    expect(findHolder({ bar: 'app:x' }, 'Command+Space', inputs())).toEqual({ kind: 'system', name: 'Spotlight search' })
    expect(findHolder({ bar: 'app:x' }, 'Option+H', inputs())).toEqual({ kind: 'skhd', path: '~/.config/skhd/skhdrc', line: 1 })
    expect(findHolder({ bar: 'app:x' }, 'Shift+R', inputs())).toEqual({ kind: 'unsafe' })
    expect(findHolder({ bar: 'app:x' }, 'CommandOrControl+Alt+Y', inputs())).toBeNull()
  })

  test('the same on Windows and Linux, where CommandOrControl is Control', () => {
    for (const os of ['win32', 'linux'] as const) {
      expect(findHolder({ bar: 'app:x' }, 'Ctrl+Alt+R', inputs({ os, system: [], skhd: [] }))).toEqual({ kind: 'bar', title: 'Ring my phone' })
    }
  })
})
