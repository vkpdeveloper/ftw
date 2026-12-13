import { describe, expect, test } from 'bun:test'
import {
  canTextBack,
  hiddenViews,
  landOn,
  nextUnshared,
  outcomeOf,
  parseUnsharedKey,
  toProbe,
  unsharedKey,
  unsharedNote,
  type Unshared,
} from '../src/shared/buildshares'

const PLAY: Unshared[] = ['texts', 'calllog', 'phonefiles']

describe('what a phone build shares', () => {
  test('only an unsupported answer means the build leaves it out', () => {
    expect(outcomeOf('unsupported')).toBe('unsupported')
    // Switched off or not allowed on a full build: it has the feature.
    expect(outcomeOf('denied')).toBe('shared')
    expect(outcomeOf(null)).toBe('shared')
    // No answer worth keeping.
    expect(outcomeOf('failed')).toBe('unknown')
    expect(outcomeOf('busy')).toBe('unknown')
  })

  test('hello settles what it lists; the rest is asked about', () => {
    expect(toProbe(['notifications', 'sms', 'mms', 'calls'])).toEqual({ listed: ['texts'], missing: ['calllog', 'phonefiles'] })
    expect(toProbe([])).toEqual({ listed: [], missing: PLAY })
  })

  test('learning adds, clears, and keeps the order', () => {
    let now = nextUnshared(undefined, 'phonefiles', 'unsupported')
    now = nextUnshared(now, 'texts', 'unsupported')
    expect(now).toEqual(['texts', 'phonefiles'])
    expect(nextUnshared(now, 'texts', 'unknown')).toBe(now)
    expect(nextUnshared(now, 'texts', 'unsupported')).toBe(now)
    // An updated phone that lists texts again, or answers denied, has them.
    expect(nextUnshared(now, 'texts', 'shared')).toEqual(['phonefiles'])
  })

  test('the Play build hides Messages and Files, and Text back', () => {
    expect(hiddenViews(PLAY)).toEqual(['messages', 'files'])
    expect(hiddenViews(['calllog'])).toEqual([])
    expect(hiddenViews(undefined)).toEqual([])
    expect(canTextBack(PLAY)).toBe(false)
    expect(canTextBack(['phonefiles'])).toBe(true)
    expect(canTextBack(undefined)).toBe(true)
  })

  test('a hidden page lands on Home, others stay', () => {
    expect(landOn('messages', PLAY)).toBe('home')
    expect(landOn('files', PLAY)).toBe('home')
    expect(landOn('calls', PLAY)).toBe('calls')
    expect(landOn('messages', [])).toBe('messages')
  })

  test('one line under the phone names what is missing', () => {
    expect(unsharedNote(PLAY)).toBe("This build of CalmOS doesn't share texts, call history or phone files.")
    expect(unsharedNote(['phonefiles', 'texts'])).toBe("This build of CalmOS doesn't share texts or phone files.")
    expect(unsharedNote(['calllog'])).toBe("This build of CalmOS doesn't share call history.")
    expect(unsharedNote([])).toBeNull()
    expect(unsharedNote(undefined)).toBeNull()
  })

  test('the key round-trips and drops what it does not know', () => {
    expect(parseUnsharedKey(unsharedKey(PLAY))).toEqual(PLAY)
    expect(parseUnsharedKey('')).toEqual([])
    expect(parseUnsharedKey('texts,sms')).toEqual(['texts'])
  })
})
