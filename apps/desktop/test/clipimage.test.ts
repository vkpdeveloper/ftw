import { describe, expect, test } from 'bun:test'
import { clipLookDue, fitWithin, IDLE_LOOK_MS, IMAGE_RECHECK_MS, imageReadDue, inputSince, isPng, rawImageType, sampledHash } from '../src/main/clipimage'

const raw = (name: string) => `electron application/osclipboard;format="${name}"`

describe('clipboard images', () => {
  test('prefers the stored PNG over other raw formats', () => {
    const types = ['image/png', 'electron application/findtext', raw('NeXT TIFF v4.0 pasteboard type'), raw('Apple PNG pasteboard type')]
    expect(rawImageType(types)).toBe(raw('Apple PNG pasteboard type'))
    expect(rawImageType(['image/png', raw('public.tiff')])).toBe(raw('public.tiff'))
    expect(rawImageType(['image/png', 'text/plain'])).toBeNull()
  })

  test('a changed band in a large image changes the fingerprint', () => {
    const big = new Uint8Array(30 * 1024 * 1024).fill(7)
    const before = sampledHash(big)
    expect(sampledHash(big)).toBe(before)
    // Windows sit about 30 KB apart here, so any 64 KB band crosses one.
    big.fill(9, 12_000_000, 12_065_536)
    expect(sampledHash(big)).not.toBe(before)
    expect(sampledHash(big.subarray(0, big.length - 1))).not.toBe(sampledHash(big))
  })

  test('only images past the long edge are scaled, keeping their shape', () => {
    expect(fitWithin(4096, 100)).toBeNull()
    expect(fitWithin(8192, 2000)).toEqual({ width: 4096, height: 1000 })
    expect(fitWithin(100, 10_000)).toEqual({ width: 41, height: 4096 })
  })
})

test('a PNG is told from a JPEG by its first bytes', () => {
  expect(isPng(new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0, 0]))).toBe(true)
  expect(isPng(new Uint8Array([0xff, 0xd8, 0xff, 0xe0, 0, 0, 0, 0, 0]))).toBe(false)
  expect(isPng(new Uint8Array([0x89, 0x50, 0x4e]))).toBe(false)
})

describe('when the clipboard is looked at', () => {
  const t0 = 1_000_000

  test('every tick while someone is at the keys', () => {
    // Input a moment ago, looked a second ago.
    expect(clipLookDue(t0, 0, t0 - 1000)).toBe(true)
    // A key press just before the last look may have copied after it: looked at once more.
    expect(clipLookDue(t0, 2, t0 - 1000)).toBe(true)
  })

  test('only now and then with nobody at the keys', () => {
    // Idle for a minute, looked a second ago: skipped.
    expect(clipLookDue(t0, 60, t0 - 1000)).toBe(false)
    // Idle since well before the last look: skipped too.
    expect(clipLookDue(t0, 5, t0 - 1000)).toBe(false)
    // ...until IDLE_LOOK_MS have gone by.
    expect(clipLookDue(t0, 600, t0 - IDLE_LOOK_MS)).toBe(true)
    // A computer that cannot say how long it has been idle (0) is always looked at.
    expect(clipLookDue(t0, 0, t0 - 1)).toBe(true)
  })

  test('input since is measured from the last input, not the tick', () => {
    expect(inputSince(t0, 3, t0 - 1000)).toBe(false)
    expect(inputSince(t0, 1, t0 - 1000)).toBe(true)
    expect(inputSince(t0, 0, t0)).toBe(true)
  })
})

describe('when image bytes are read', () => {
  const t0 = 1_000_000
  const base = { signalsChanged: false, hasImage: true, now: t0, idleS: 0, lastReadAt: t0 - 1000 }

  test('when the formats or text changed', () => {
    expect(imageReadDue({ ...base, signalsChanged: true })).toBe(true)
    expect(imageReadDue({ ...base, signalsChanged: true, hasImage: false, idleS: 900 })).toBe(true)
  })

  test('not every tick for an image that stays', () => {
    expect(imageReadDue(base)).toBe(false)
    expect(imageReadDue({ ...base, hasImage: false, lastReadAt: t0 - 60_000 })).toBe(false)
  })

  test('again for the same formats only after a while with input since', () => {
    // A second screenshot keeps the first one's formats: read again once the person has been at the keys.
    expect(imageReadDue({ ...base, lastReadAt: t0 - IMAGE_RECHECK_MS })).toBe(true)
    // Nobody at the keys since the last read: no copy, so no read.
    expect(imageReadDue({ ...base, idleS: 60, lastReadAt: t0 - IMAGE_RECHECK_MS })).toBe(false)
  })

  test('with nobody at the keys, once per idle look, for an image another app replaced', () => {
    expect(imageReadDue({ ...base, idleS: 600, lastReadAt: t0 - IDLE_LOOK_MS + 1 })).toBe(false)
    expect(imageReadDue({ ...base, idleS: 600, lastReadAt: t0 - IDLE_LOOK_MS })).toBe(true)
  })
})
