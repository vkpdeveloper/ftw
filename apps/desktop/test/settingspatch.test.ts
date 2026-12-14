import { expect, test } from 'bun:test'
import type { Settings } from '../src/shared/bridge'
import { cleanSettingsPatch } from '../src/main/settingspatch'

const defaults: Settings = {
  clipboardSync: true,
  startAtLogin: false,
  notifPictures: true,
  shortcut: 'CommandOrControl+Shift+Space',
  shortcuts: {},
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
  notifHistory: true,
  notifHistoryDays: 90,
  bannerShow: true,
  bannerKeepS: 6,
  bannerCorner: 'top',
  bannerDisplay: 'pointer',
  bannerMuted: {},
  barContacts: true,
  batteryLowBanner: true,
  batteryFullBanner: true,
  saveFolder: '',
  agentsOn: false,
  agents: [],
  unlockWithPhone: false,
  unlockAskFirst: false,
  sudoWithPhone: false,
  adminPromptsWithPhone: false,
  secretsWithPhone: false,
  secretApprover: 'phone',
  sshWithPhone: false,
  headsetAuto: false,
}

test('known keys with the right type are kept', () => {
  const patch = { clipboardSync: false, shortcut: 'Alt+Space', blockedSites: ['x.com'], look: 'liquid' }
  expect(cleanSettingsPatch(patch, defaults)).toEqual(patch as Partial<Settings>)
})

test('the battery banner switches take booleans only', () => {
  expect(cleanSettingsPatch({ batteryLowBanner: false, batteryFullBanner: 'no' }, defaults)).toEqual({ batteryLowBanner: false })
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

test('history Keep for only takes forever, a year, 90 or 30 days', () => {
  expect(cleanSettingsPatch({ notifHistory: false, notifHistoryDays: 90 }, defaults)).toEqual({ notifHistory: false, notifHistoryDays: 90 })
  expect(cleanSettingsPatch({ notifHistoryDays: 7 }, defaults)).toEqual({})
  expect(cleanSettingsPatch({ notifHistoryDays: '30' }, defaults)).toEqual({})
})

test('banner time and corner only take their listed values', () => {
  expect(cleanSettingsPatch({ bannerKeepS: 0, bannerCorner: 'bottom', bannerShow: false }, defaults)).toEqual({ bannerKeepS: 0, bannerCorner: 'bottom', bannerShow: false })
  expect(cleanSettingsPatch({ bannerKeepS: 7, bannerCorner: 'left' }, defaults)).toEqual({})
})

test('banners show on the pointer display or the main display only', () => {
  expect(cleanSettingsPatch({ bannerDisplay: 'main' }, defaults)).toEqual({ bannerDisplay: 'main' })
  expect(cleanSettingsPatch({ bannerDisplay: 'left' }, defaults)).toEqual({})
  expect(cleanSettingsPatch({ bannerDisplay: 2 }, defaults)).toEqual({})
})

test('agents change only through their own actions, never from a settings patch', () => {
  expect(cleanSettingsPatch({ agents: [], agentsOn: true }, defaults)).toEqual({ agentsOn: true })
  expect(cleanSettingsPatch({ agentsOn: 'yes' }, defaults)).toEqual({})
})

test('unlock and sudo with phone turn on only through their own set-up, never from a settings patch', () => {
  expect(cleanSettingsPatch({ unlockWithPhone: true, sudoWithPhone: true, unlockAskFirst: true }, defaults)).toEqual({ unlockAskFirst: true })
})

test('approved secrets and the SSH agent change only through their own set-up, never from a settings patch', () => {
  expect(cleanSettingsPatch({ secretsWithPhone: true, secretApprover: 'touchid', sshWithPhone: true }, defaults)).toEqual({})
})
