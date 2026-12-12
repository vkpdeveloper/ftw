import { describe, expect, test } from 'bun:test'
import { fitWithin, isPng, rawImageType, sampledHash } from '../src/main/clipimage'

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
