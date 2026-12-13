import { describe, expect, test } from 'bun:test'
import { FEATURES } from '../src/shared/protocol'
import { phoneProtection, PROTECTION_FEATURE, ProtectionHint, wantsHint, type HintInput, type PhoneProtection } from '../src/shared/shareprotection'

const base: HintInput = { phone: 'on', heldOnce: false, closed: false, neverAgain: false }
const input = (patch: Partial<HintInput>): HintInput => ({ ...base, ...patch })

describe('what the phone says', () => {
  test('both sides list mirror.protection', () => {
    expect(FEATURES).toContain(PROTECTION_FEATURE)
  })

  test('on, off and unknown are taken as said', () => {
    expect(phoneProtection('on', true)).toBe('on')
    expect(phoneProtection('off', true)).toBe('off')
    expect(phoneProtection('unknown', true)).toBe('unknown')
  })

  test('a phone that lists it and says nothing has no protection (below Android 15)', () => {
    expect(phoneProtection(undefined, true)).toBe('none')
  })

  test('a phone that does not list it is an older phone', () => {
    expect(phoneProtection(undefined, false)).toBe('old')
  })

  test('anything else said is unknown', () => {
    expect(phoneProtection('maybe', true)).toBe('unknown')
    expect(phoneProtection(1, false)).toBe('unknown')
    expect(phoneProtection(true, true)).toBe('unknown')
  })

  test('a taken-back share that says nothing keeps what was known, and one that says something wins', () => {
    expect(phoneProtection(undefined, false, 'on')).toBe('on')
    expect(phoneProtection(undefined, true, 'none')).toBe('none')
    expect(phoneProtection('off', true, 'on')).toBe('off')
  })
})

describe('whether the note is wanted', () => {
  const phones: PhoneProtection[] = ['on', 'off', 'unknown', 'none', 'old']

  test('protection on: at once, black picture or not', () => {
    expect(wantsHint(input({ phone: 'on' }))).toBe(true)
    expect(wantsHint(input({ phone: 'on', heldOnce: true }))).toBe(true)
  })

  test('unknown or an older phone: only once the kept picture stood in for a black one', () => {
    for (const phone of ['unknown', 'old'] as const) {
      expect(wantsHint(input({ phone }))).toBe(false)
      expect(wantsHint(input({ phone, heldOnce: true }))).toBe(true)
    }
  })

  test('protection off, or none on the phone: never', () => {
    for (const phone of ['off', 'none'] as const) {
      expect(wantsHint(input({ phone }))).toBe(false)
      expect(wantsHint(input({ phone, heldOnce: true }))).toBe(false)
    }
  })

  test('closed or turned off for good: never, whatever the phone says', () => {
    for (const phone of phones) {
      for (const heldOnce of [false, true]) {
        expect(wantsHint(input({ phone, heldOnce, closed: true }))).toBe(false)
        expect(wantsHint(input({ phone, heldOnce, neverAgain: true }))).toBe(false)
      }
    }
  })
})

describe('the note over one share', () => {
  test('it waits while the picture is not up, then shows', () => {
    const hint = new ProtectionHint()
    expect(hint.next(input({ phone: 'on' }), false)).toBe(false)
    expect(hint.next(input({ phone: 'on' }), true)).toBe(true)
    // The same input gives the same answer, so it may run on each render.
    expect(hint.next(input({ phone: 'on' }), true)).toBe(true)
  })

  test('a note over the screen hides it for a while without ending it', () => {
    const hint = new ProtectionHint()
    expect(hint.next(input({ phone: 'on' }), true)).toBe(true)
    expect(hint.next(input({ phone: 'on' }), false)).toBe(false)
    expect(hint.next(input({ phone: 'on' }), true)).toBe(true)
  })

  test('an older phone gets it on the first black picture held', () => {
    const hint = new ProtectionHint()
    expect(hint.next(input({ phone: 'old' }), true)).toBe(false)
    expect(hint.next(input({ phone: 'old', heldOnce: true }), true)).toBe(true)
  })

  test('closed with Got it, it never comes back in the same share', () => {
    const hint = new ProtectionHint()
    expect(hint.next(input({ phone: 'unknown', heldOnce: true }), true)).toBe(true)
    expect(hint.next(input({ phone: 'unknown', heldOnce: true, closed: true }), true)).toBe(false)
    // Even if the closed flag were lost, the share already had its note.
    expect(hint.next(input({ phone: 'unknown', heldOnce: true }), true)).toBe(false)
  })

  test('once shown and then no longer wanted, it is gone for the share', () => {
    const hint = new ProtectionHint()
    expect(hint.next(input({ phone: 'on' }), true)).toBe(true)
    // Taken back after the switch was turned on: off now.
    expect(hint.next(input({ phone: 'off' }), true)).toBe(false)
    expect(hint.next(input({ phone: 'on' }), true)).toBe(false)
  })

  test("Don't show again hides it at once and keeps it hidden", () => {
    const hint = new ProtectionHint()
    expect(hint.next(input({ phone: 'on' }), true)).toBe(true)
    expect(hint.next(input({ phone: 'on', neverAgain: true }), true)).toBe(false)
    hint.reset()
    expect(hint.next(input({ phone: 'on', neverAgain: true }), true)).toBe(false)
  })

  test('never shown for a phone with the protection off, black picture or not', () => {
    const hint = new ProtectionHint()
    expect(hint.next(input({ phone: 'off', heldOnce: true }), true)).toBe(false)
    expect(hint.next(input({ phone: 'none', heldOnce: true }), true)).toBe(false)
  })

  test('a new share may show it again', () => {
    const hint = new ProtectionHint()
    expect(hint.next(input({ phone: 'on' }), true)).toBe(true)
    expect(hint.next(input({ phone: 'on', closed: true }), true)).toBe(false)
    hint.reset()
    expect(hint.next(input({ phone: 'on' }), true)).toBe(true)
  })
})
