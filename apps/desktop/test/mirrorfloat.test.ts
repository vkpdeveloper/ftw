import { expect, test } from 'bun:test'
import { dropsAfterSettle, mirrorFloat, onAllDesktops } from '../src/main/mirrorfloat'

test('on macOS the phone screen is on every desktop, so tiling window managers leave it floating', () => {
  expect(mirrorFloat('darwin').allDesktops).toBe(true)
})

test('on Windows and Linux it stays on its own desktop, as before', () => {
  expect(mirrorFloat('win32').allDesktops).toBe(false)
  expect(mirrorFloat('linux').allDesktops).toBe(false)
})

test('Always on top keeps it at the floating level everywhere', () => {
  for (const platform of ['darwin', 'win32', 'linux']) expect(mirrorFloat(platform).onTopLevel).toBe('floating')
})

test('on macOS it opens above and settles after 1.5 s, so yabai floats it from the first look', () => {
  const mac = mirrorFloat('darwin')
  expect(mac.opensAbove).toBe(true)
  expect(mac.settleMs).toBe(1500)
})

test('on Windows and Linux it opens at the level Always on top gives it, as before', () => {
  for (const platform of ['win32', 'linux']) {
    expect(mirrorFloat(platform).opensAbove).toBe(false)
    expect(mirrorFloat(platform).settleMs).toBe(0)
  }
})

test('on macOS it drops to the normal level after settling only while Always on top is off', () => {
  const mac = mirrorFloat('darwin')
  expect(dropsAfterSettle(mac, false)).toBe(true)
  expect(dropsAfterSettle(mac, true)).toBe(false)
})

test('on Windows and Linux nothing changes after it opens', () => {
  for (const platform of ['win32', 'linux']) {
    expect(dropsAfterSettle(mirrorFloat(platform), false)).toBe(false)
    expect(dropsAfterSettle(mirrorFloat(platform), true)).toBe(false)
  }
})

test('on macOS Show on all desktops decides, and off keeps it on its own desktop', () => {
  expect(onAllDesktops(mirrorFloat('darwin'), true)).toBe(true)
  expect(onAllDesktops(mirrorFloat('darwin'), false)).toBe(false)
})

test('on Windows and Linux the choice changes nothing', () => {
  for (const platform of ['win32', 'linux']) {
    expect(onAllDesktops(mirrorFloat(platform), true)).toBe(false)
    expect(onAllDesktops(mirrorFloat(platform), false)).toBe(false)
  }
})
