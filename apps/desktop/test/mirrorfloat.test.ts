import { expect, test } from 'bun:test'
import { mirrorFloat } from '../src/main/mirrorfloat'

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
