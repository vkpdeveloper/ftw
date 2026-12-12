import { describe, expect, test } from 'bun:test'
import { IDLE_BEFORE_INSTALL_S, QUIET_RESTART_MAX_AGE_MS, canInstallNow, isQuietRestart, newerThan, pickMacZip } from '../src/main/updatePolicy'

describe('when a ready update installs by itself', () => {
  test('waits while the computer is in use', () => {
    expect(canInstallNow({ idleSeconds: 30, locked: false, busy: false })).toBe(false)
  })

  test('installs once the computer has been idle a while, or the screen is locked', () => {
    expect(canInstallNow({ idleSeconds: IDLE_BEFORE_INSTALL_S, locked: false, busy: false })).toBe(true)
    expect(canInstallNow({ idleSeconds: 0, locked: true, busy: false })).toBe(true)
  })

  test('never cuts off a transfer, the phone screen, a call or the camera', () => {
    expect(canInstallNow({ idleSeconds: 3600, locked: true, busy: true })).toBe(false)
  })
})

describe('quiet restart after an update', () => {
  const now = 1_800_000_000_000
  test('a fresh mark brings CalmOS back in the background', () => {
    expect(isQuietRestart(now - 20_000, now)).toBe(true)
  })

  test('a missing, broken, stale or future mark opens CalmOS as usual', () => {
    expect(isQuietRestart(null, now)).toBe(false)
    expect(isQuietRestart(Number.NaN, now)).toBe(false)
    expect(isQuietRestart(now - QUIET_RESTART_MAX_AGE_MS - 1, now)).toBe(false)
    expect(isQuietRestart(now + 60_000, now)).toBe(false)
  })
})

describe('the macOS zip for this Mac', () => {
  const arm = { url: 'CalmOS-0.1.18-arm64.zip' }
  const intel = { url: 'CalmOS-0.1.18-x64.zip' }
  const blockmap = { url: 'CalmOS-0.1.18-arm64.zip.blockmap' }

  test('Apple Silicon takes the arm64 zip', () => {
    expect(pickMacZip([blockmap, intel, arm], 'arm64', false)).toBe(arm)
  })

  test('an Intel copy under Rosetta on Apple Silicon takes the arm64 zip', () => {
    expect(pickMacZip([arm], 'x64', true)).toBe(arm)
  })

  test('an Intel Mac never gets an Apple Silicon build it cannot open', () => {
    expect(pickMacZip([arm], 'x64', false)).toBeUndefined()
    expect(pickMacZip([arm, intel], 'x64', false)).toBe(intel)
  })
})

describe('version order', () => {
  test('compares each part as a number', () => {
    expect(newerThan('0.1.18', '0.1.9')).toBe(true)
    expect(newerThan('0.1.9', '0.1.18')).toBe(false)
    expect(newerThan('0.2.0', '0.2.0')).toBe(false)
    expect(newerThan('1.0.0', '0.99.99')).toBe(true)
  })
})
