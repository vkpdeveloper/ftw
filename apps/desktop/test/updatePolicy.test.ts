import { describe, expect, test } from 'bun:test'
import { IDLE_BEFORE_INSTALL_S, QUIET_RESTART_MAX_AGE_MS, canInstallNow, isQuietRestart, newerThan, notesUrl, pickMacZip, readyNotice, updatedTo, updateMenuLabel } from '../src/main/updatePolicy'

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

describe('the tray update item', () => {
  test('offers a check when nothing is going on', () => {
    expect(updateMenuLabel({ kind: 'idle' }, null)).toEqual({ label: 'Check for updates', enabled: true, action: 'check' })
    expect(updateMenuLabel(undefined, null).action).toBe('check')
  })

  test('is greyed out while a check or download runs', () => {
    expect(updateMenuLabel({ kind: 'checking' }, null)).toMatchObject({ label: 'Checking for updates…', enabled: false })
    expect(updateMenuLabel({ kind: 'downloading', version: '0.1.30' }, null)).toMatchObject({ label: 'Downloading CalmOS 0.1.30…', enabled: false })
  })

  test('shows a newer download over a version already ready', () => {
    expect(updateMenuLabel({ kind: 'downloading', version: '0.1.31' }, '0.1.30')).toMatchObject({ label: 'Downloading CalmOS 0.1.31…', enabled: false })
  })

  test('restarts into a ready version', () => {
    expect(updateMenuLabel({ kind: 'ready', version: '0.1.30' }, '0.1.30')).toMatchObject({ label: 'Restart to update to 0.1.30', action: 'restart' })
  })
})

describe('telling the person about updates', () => {
  test('one ready notice, true about when it installs', () => {
    expect(readyNotice('0.1.58', true)).toEqual({ title: 'CalmOS 0.1.58 is ready', body: "It installs when you're away from the computer, or click to restart now." })
    expect(readyNotice('0.1.58', false).body).toBe('Click to restart now and install it.')
  })

  test('"Updated to" once, after an update only', () => {
    expect(updatedTo('0.1.57', '0.1.58')).toBe('0.1.58')
    expect(updatedTo('0.1.58', '0.1.58')).toBeNull()
    expect(updatedTo(null, '0.1.58')).toBeNull()
    expect(updatedTo('0.1.59', '0.1.58')).toBeNull()
  })

  test('the notes page sits beside the update feed', () => {
    expect(notesUrl('https://ftw.ordinity.com/desktop/update', '0.1.58')).toBe('https://ftw.ordinity.com/desktop/notes/0.1.58')
  })
})
