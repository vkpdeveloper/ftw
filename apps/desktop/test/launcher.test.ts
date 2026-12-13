import { describe, expect, test } from 'bun:test'
import { readFileSync } from 'node:fs'
import {
  ASSUMED_CAPS,
  DND_REASON,
  frameShows,
  hasMore,
  isLauncherScreen,
  launcherMenuState,
  LAUNCHER_SCREENS,
  moreMenu,
  morePlacement,
  OLD_PILL,
  parseLauncherCaps,
  parseVolume,
  pillButtons,
  pillTip,
  readLauncherMenu,
  volumeShare,
  type LauncherCaps,
} from '../src/shared/launcher'
import type { DeviceStatus, ProfileState } from '../src/shared/protocol'

const ids = (buttons: { id: string }[]) => buttons.map((b) => b.id)
const device: DeviceStatus = { battery: 80, charging: false, ringer: 'normal', dnd: false }
const profiles: ProfileState = {
  id: 'personal',
  name: 'Personal',
  profiles: [
    { id: 'personal', name: 'Personal' },
    { id: 'work', name: 'Work' },
  ],
}
const all: LauncherCaps = { screens: [...LAUNCHER_SCREENS], dndAccess: true }

describe('the phone buttons', () => {
  test('an older phone keeps the old five, with control only', () => {
    expect(ids(pillButtons({ control: true, launcher: false, caps: null, more: true }))).toEqual(['back', 'home', 'recents', 'notifications', 'quick_settings'])
    expect(pillButtons({ control: true, launcher: false, caps: null, more: false }).find((b) => b.id === 'notifications')?.run).toEqual({ kind: 'nav', action: 'notifications' })
    expect(pillButtons({ control: false, launcher: false, caps: null, more: true })).toEqual([])
  })

  test('with launcher the bell and the grid open the home screen pages, not the shade', () => {
    const pill = pillButtons({ control: true, launcher: true, caps: all, more: true })
    expect(ids(pill)).toEqual(['back', 'home', 'recents', 'notifications', 'apps', 'more'])
    expect(pill[3].run).toEqual({ kind: 'open', screen: 'notifications' })
    expect(pill[4].run).toEqual({ kind: 'open', screen: 'apps' })
    expect(pill.some((b) => b.run.kind === 'nav' && (b.run.action === 'notifications' || b.run.action === 'quick_settings'))).toBe(false)
  })

  test('view only shows what needs no control', () => {
    expect(ids(pillButtons({ control: false, launcher: true, caps: all, more: true }))).toEqual(['notifications', 'apps', 'more'])
    expect(ids(pillButtons({ control: false, launcher: true, caps: all, more: false }))).toEqual(['notifications', 'apps'])
  })

  test('a page the profile hides leaves its button out', () => {
    const caps: LauncherCaps = { screens: ['apps', 'search', 'settings'], dndAccess: true }
    expect(ids(pillButtons({ control: true, launcher: true, caps, more: true }))).toEqual(['back', 'home', 'recents', 'apps', 'more'])
  })

  test('until the phone answers every page shows', () => {
    expect(ids(pillButtons({ control: false, launcher: true, caps: null, more: false }))).toEqual(['notifications', 'apps'])
    expect(ASSUMED_CAPS.screens).toEqual([...LAUNCHER_SCREENS])
  })

  test('tooltips say what happens on the phone', () => {
    const pill = pillButtons({ control: true, launcher: true, caps: all, more: true })
    expect(pill.map(pillTip)).toEqual(['Back', 'Home', 'Recent apps', 'Open notifications on the phone', 'Open all apps on the phone', 'More for the phone'])
    expect(OLD_PILL.map(pillTip)).toEqual(['Back', 'Home', 'Recent apps', 'Notifications', 'Quick settings'])
    for (const tip of pill.map(pillTip)) expect(tip).not.toContain('—')
  })
})

describe('the More menu', () => {
  test('an older phone gets none', () => {
    const menu = moreMenu({ launcher: false, caps: null, device, profile: profiles })
    expect(hasMore(menu)).toBe(false)
  })

  test('holds the pages, Do not disturb, the profile and the volume the phone offers', () => {
    const menu = moreMenu({ launcher: true, caps: all, device: { ...device, dnd: true }, profile: profiles })
    expect(menu.screens.map((s) => s.screen)).toEqual(['search', 'tasks', 'settings'])
    expect(menu.dnd).toEqual({ on: true, allowed: true })
    expect(menu.profile?.id).toBe('personal')
    expect(menu.volume).toBe(true)
    expect(hasMore(menu)).toBe(true)
  })

  test('without device there is no Do not disturb or volume, and one profile is no choice', () => {
    const menu = moreMenu({ launcher: true, caps: all, device: null, profile: { ...profiles, profiles: [profiles.profiles[0]] } })
    expect(menu.dnd).toBeNull()
    expect(menu.volume).toBe(false)
    expect(menu.profile).toBeNull()
    expect(hasMore(menu)).toBe(true)
    expect(hasMore(moreMenu({ launcher: true, caps: { screens: ['notifications', 'apps'], dndAccess: true }, device: null, profile: null }))).toBe(false)
  })

  test('Do not disturb without access shows why', () => {
    const menu = moreMenu({ launcher: true, caps: { ...all, dndAccess: false }, device, profile: null })
    expect(menu.dnd).toEqual({ on: false, allowed: false, reason: DND_REASON })
  })

  test('tasks hidden by the profile leave the menu', () => {
    const menu = moreMenu({ launcher: true, caps: { screens: ['notifications', 'apps', 'search', 'settings'], dndAccess: true }, device: null, profile: null })
    expect(menu.screens.map((s) => s.screen)).toEqual(['search', 'settings'])
  })

  test('opens above the pill, right edge at More, inside the window', () => {
    expect(morePlacement({ width: 400, height: 800 }, 740, 300, 236)).toEqual({ x: 64, bottom: 68, width: 236, maxHeight: 724 })
    // Too far left: held at the margin.
    expect(morePlacement({ width: 400, height: 800 }, 740, 100, 236).x).toBe(8)
    // A narrow window narrows it.
    expect(morePlacement({ width: 200, height: 500 }, 440, 190, 236)).toEqual({ x: 8, bottom: 68, width: 184, maxHeight: 424 })
  })
})

describe('the phone replies', () => {
  test('caps keep the pages this computer knows', () => {
    expect(parseLauncherCaps({ screens: ['apps', 'widgets', 'search'], dndAccess: false })).toEqual({ screens: ['apps', 'search'], dndAccess: false })
    expect(parseLauncherCaps({ screens: [] })).toEqual({ screens: [], dndAccess: true })
    expect(parseLauncherCaps({})).toBeNull()
    expect(parseLauncherCaps(null)).toBeNull()
  })

  test('volume', () => {
    expect(parseVolume({ level: 5, min: 0, max: 15 })).toEqual({ level: 5, min: 0, max: 15 })
    expect(parseVolume({ level: 20, max: 15 })).toEqual({ level: 15, min: 0, max: 15 })
    expect(parseVolume({ level: 1, min: 1, max: 1 })).toBeNull()
    expect(parseVolume({ level: 'loud', max: 15 })).toBeNull()
    expect(volumeShare({ level: 5, min: 0, max: 10 })).toBe(0.5)
    expect(volumeShare({ level: 1, min: 1, max: 7 })).toBe(0)
  })

  test('screens are only the known names', () => {
    expect(isLauncherScreen('tasks')).toBe(true)
    expect(isLauncherScreen('dnd_access')).toBe(false)
    expect(isLauncherScreen('quick_settings')).toBe(false)
  })
})

describe('the window menu', () => {
  test('offers what the pill and More offer', () => {
    const pill = pillButtons({ control: false, launcher: true, caps: all, more: true })
    const menu = moreMenu({ launcher: true, caps: all, device, profile: profiles })
    expect(launcherMenuState(pill, menu)).toEqual({
      screens: ['notifications', 'apps', 'search', 'tasks', 'settings'],
      dnd: { on: false, allowed: true },
      profiles: [
        { id: 'personal', name: 'Personal', active: true },
        { id: 'work', name: 'Work', active: false },
      ],
    })
  })

  test('what comes from the page is kept to what the menu shows', () => {
    expect(readLauncherMenu(undefined)).toEqual({ screens: [] })
    expect(readLauncherMenu({ screens: ['apps', 'rm -rf', 3], dnd: { on: 'yes', allowed: true } })).toEqual({ screens: ['apps'], dnd: { on: false, allowed: true } })
    const one = readLauncherMenu({ screens: [], profiles: [{ id: 'a', name: 'A', active: true }] })
    expect(one.profiles).toBeUndefined()
    const many = readLauncherMenu({
      screens: [],
      profiles: [{ id: 'a', name: 'A' }, { id: '', name: 'Empty' }, { id: 'b', name: 'x'.repeat(100), active: true }, 'junk'],
    })
    expect(many.profiles).toEqual([
      { id: 'a', name: 'A', active: false },
      { id: 'b', name: 'x'.repeat(60), active: true },
    ])
  })
})

describe('what the window shows while More is open', () => {
  test('the open menu stays when the pointer seems to leave, so it never flickers', () => {
    const open = { ended: false, moreOpen: true, moreButton: true }
    // The pointer comes and goes while the menu is open: the menu and the buttons under it stay put.
    for (const pointerNear of [true, false, true, false]) {
      expect(frameShows({ ...open, pointerNear })).toEqual({ controls: true, more: true })
    }
  })

  test('without the menu, the controls follow the pointer', () => {
    expect(frameShows({ pointerNear: true, ended: false, moreOpen: false, moreButton: true })).toEqual({ controls: true, more: false })
    expect(frameShows({ pointerNear: false, ended: false, moreOpen: false, moreButton: true })).toEqual({ controls: false, more: false })
    expect(frameShows({ pointerNear: false, ended: true, moreOpen: false, moreButton: false })).toEqual({ controls: true, more: false })
  })

  test('no More button, no menu, even if it was left open', () => {
    expect(frameShows({ pointerNear: false, ended: false, moreOpen: true, moreButton: false })).toEqual({ controls: false, more: false })
  })

  test('the pop-up panels are never part of the window drag area', () => {
    const css = readFileSync(new URL('../src/renderer/windows/mirror.css', import.meta.url), 'utf8')
    const noDrag = css
      .split('}')
      .filter((rule) => /(^|[^-])app-region:\s*no-drag/.test(rule))
      .flatMap((rule) => rule.slice(0, rule.indexOf('{')).replace(/\/\*[\s\S]*?\*\//g, '').split(','))
      .map((sel) => sel.trim())
    expect(noDrag).toContain('.mf-more')
    expect(noDrag).toContain('.mf-diag')
  })

  test('what the screen holds never takes the frame out of the drag area', () => {
    // The silk behind a note is far larger than the screen; with no-drag handed down, the frame stopped dragging.
    const css = readFileSync(new URL('../src/renderer/windows/mirror.css', import.meta.url), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '')
    const reset = css
      .split('}')
      .filter((rule) => /(^|[^-])app-region:\s*initial/.test(rule) && /-webkit-app-region:\s*initial/.test(rule))
      .flatMap((rule) => rule.slice(0, rule.indexOf('{')).split(','))
      .map((sel) => sel.trim())
    expect(reset).toContain('.mf-screen *')
  })
})
