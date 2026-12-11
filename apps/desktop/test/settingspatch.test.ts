import { expect, test } from 'bun:test'
import type { Settings } from '../src/shared/bridge'
import { cleanSettingsPatch } from '../src/main/settingspatch'

const defaults: Settings = {
  clipboardSync: true,
  startAtLogin: false,
  notifPictures: true,
  shortcut: 'CommandOrControl+Shift+Space',
  blockedApps: [],
  blockedSites: [],
  extensionToken: 'abc',
  phoneRemote: false,
  nearbyLock: false,
  nearbyGraceS: 30,
  nearbyRange: 'room',
  hideDockInBackground: false,
  shareUsage: true,
  look: 'paper',
  sendToMenus: true,
}

test('known keys with the right type are kept', () => {
  const patch = { clipboardSync: false, shortcut: 'Alt+Space', blockedSites: ['x.com'], look: 'liquid' }
  expect(cleanSettingsPatch(patch, defaults)).toEqual(patch as Partial<Settings>)
})

test('unknown keys, wrong types and values outside a list are dropped', () => {
  const patch = {
    clipboardSync: 'yes',
    startAtLogin: null,
    shortcut: 5,
    blockedApps: ['ok', 3],
    blockedSites: 'x.com',
    extensionToken: ['abc'],
    look: 'neon',
    somethingElse: true,
    shareUsage: false,
  }
  expect(cleanSettingsPatch(patch, defaults)).toEqual({ shareUsage: false })
})

test('a patch that is not an object changes nothing', () => {
  expect(cleanSettingsPatch(null, defaults)).toEqual({})
  expect(cleanSettingsPatch('look', defaults)).toEqual({})
  expect(cleanSettingsPatch([true], defaults)).toEqual({})
})

test('prototype keys never get through', () => {
  const patch = JSON.parse('{"__proto__": {"shareUsage": false}, "constructor": "x", "toString": "y"}')
  const clean = cleanSettingsPatch(patch, defaults)
  expect(Object.keys(clean)).toEqual([])
  expect(({} as Record<string, unknown>).shareUsage).toBeUndefined()
})

test('Nearby range and wait only take their listed values', () => {
  expect(cleanSettingsPatch({ nearbyRange: 'any', nearbyGraceS: 60 }, defaults)).toEqual({ nearbyRange: 'any', nearbyGraceS: 60 })
  expect(cleanSettingsPatch({ nearbyRange: 'far', nearbyGraceS: 1 }, defaults)).toEqual({})
})
