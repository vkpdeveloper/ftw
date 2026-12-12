import { describe, expect, test } from 'bun:test'
import { DEFAULT_MIRROR_PREFS, readMirrorPrefs } from '../src/shared/mirrorframe'
import { changedTests, MIRROR_TESTS, startTests, testSwitches } from '../src/shared/mirrortests'
import { FEATURES } from '../src/shared/protocol'

describe('phone screen test switches', () => {
  test('each is off until chosen, and a broken saved value is off', () => {
    expect(testSwitches(DEFAULT_MIRROR_PREFS)).toEqual({ frameRate60: false, threadBoost: false, thermal: false })
    expect(testSwitches(readMirrorPrefs({ frameRate60: 'yes', threadBoost: 1, thermal: null }))).toEqual({ frameRate60: false, threadBoost: false, thermal: false })
    expect(testSwitches(readMirrorPrefs({ thermal: true })).thermal).toBe(true)
  })

  test('screen.start carries only the switches that are on', () => {
    expect(startTests(DEFAULT_MIRROR_PREFS)).toEqual({})
    expect(startTests({ frameRate60: true, threadBoost: false, thermal: true })).toEqual({ frameRate60: true, thermal: true })
  })

  test('screen.set carries only what changed, and nothing when nothing did', () => {
    const asked = testSwitches(DEFAULT_MIRROR_PREFS)
    expect(changedTests(asked, DEFAULT_MIRROR_PREFS)).toBeNull()
    expect(changedTests(asked, { frameRate60: false, threadBoost: true, thermal: false })).toEqual({ threadBoost: true })
    expect(changedTests({ frameRate60: true, threadBoost: true, thermal: false }, { frameRate60: false, threadBoost: true, thermal: false })).toEqual({ frameRate60: false })
  })

  test('each switch has its own menu item, marked as a test, and the phone names them in its hello', () => {
    expect(MIRROR_TESTS.map((t) => t.key)).toEqual(['frameRate60', 'threadBoost', 'thermal'])
    for (const t of MIRROR_TESTS) expect(t.label).toContain('(test)')
    expect(FEATURES).toContain('mirrorTests')
  })
})
