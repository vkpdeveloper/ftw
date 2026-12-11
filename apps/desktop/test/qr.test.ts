import { describe, expect, test } from 'bun:test'
import { qrMatrix, qrPath } from '../src/shared/qr'

// Expected symbols come from segno 1.6.6 (byte mode, boost_error off, with its
// padding patched to the spec's: it adds a 0x00 codeword when the bits are
// already byte-aligned) and the mask that scores lowest under an independent
// Python penalty scorer.

/** FNV-1a over the modules, row by row, one byte per module. */
function fnv(matrix: boolean[][]): string {
  let h = 0x811c9dc5
  for (const row of matrix) {
    for (const dark of row) h = Math.imul(h ^ (dark ? 1 : 0), 0x01000193) >>> 0
  }
  return h.toString(16).padStart(8, '0')
}

const PAIR_URI =
  'calmos://pair?v=1&k=Qm9vdHN0cmFwLWtleS1mb3ItcGFpcmluZy10ZXN0LTA&s=c2Vzc2lvbi1zZWNyZXQtMQ&n=Vaibhav%27s%20MacBook%20Pro&p=macos'

describe('qrMatrix', () => {
  test('a short ASCII string matches the reference module for module', () => {
    const rows = qrMatrix('Hello, world!').map((row) =>
      parseInt(row.map((dark) => (dark ? '1' : '0')).join(''), 2).toString(16).padStart(6, '0'),
    )
    expect(rows).toEqual([
      '1fc17f', '104a41', '17575d', '17505d', '17595d', '105e41', '1fd57f', '001400', '17ce7c', '03319d', '025dce',
      '0ca7ac', '1bd161', '0010f8', '1fcde6', '1055ae', '175bd3', '175438', '175f64', '10459c', '1fda52',
    ])
  })

  test('a pairing link matches the reference at every level', () => {
    const cases = [
      ['L', 41, '6449003f'],
      ['M', 49, 'c38c29d5'],
      ['Q', 53, 'c7cf9613'],
      ['H', 61, 'a6326ed9'],
    ] as const
    for (const [ecc, size, hash] of cases) {
      const matrix = qrMatrix(PAIR_URI, ecc)
      expect(matrix.length).toBe(size)
      expect(matrix.every((row) => row.length === size)).toBe(true)
      expect(fnv(matrix)).toBe(hash)
    }
  })

  test('non-ASCII text is encoded as UTF-8', () => {
    const matrix = qrMatrix('Héllo wörld — 日本語 ✓ 🚀')
    expect(matrix.length).toBe(29)
    expect(fnv(matrix)).toBe('ca5b254f')
  })

  test('version 7 and up carries version information', () => {
    const text = Array.from({ length: 200 }, (_, i) => String.fromCharCode(33 + ((i * 7) % 94))).join('')
    const matrix = qrMatrix(text, 'Q')
    expect(matrix.length).toBe(65) // version 12
    expect(fnv(matrix)).toBe('153ed6ab')
  })

  test('the largest byte payload fits and one more byte throws', () => {
    expect(qrMatrix('a'.repeat(2331), 'M').length).toBe(177)
    expect(() => qrMatrix('a'.repeat(2332), 'M')).toThrow('too long')
    expect(() => qrMatrix('日'.repeat(778), 'M')).toThrow('too long')
    expect(qrMatrix('a'.repeat(2953), 'L').length).toBe(177)
    expect(() => qrMatrix('a'.repeat(2954), 'L')).toThrow('too long')
  })
})

describe('qrPath', () => {
  test('adds the quiet zone and covers exactly the dark modules', () => {
    const matrix = qrMatrix('Hello, world!')
    const { size, d } = qrPath(matrix)
    expect(size).toBe(29)
    expect(d.startsWith('M4 4h7v1h-7z')).toBe(true)
    const covered = [...d.matchAll(/h(\d+)v1/g)].reduce((sum, m) => sum + Number(m[1]), 0)
    expect(covered).toBe(matrix.flat().filter(Boolean).length)
    expect(qrPath(matrix, 0).size).toBe(21)
    expect(qrPath(matrix, 0).d.startsWith('M0 0h7v1h-7z')).toBe(true)
  })
})
