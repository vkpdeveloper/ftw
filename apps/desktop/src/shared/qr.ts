// A small QR code encoder (ISO/IEC 18004, model 2), byte mode only. It draws
// the pairing link as an SVG path, so it imports nothing.

export type QrEcc = 'L' | 'M' | 'Q' | 'H'

const ECC_ORDER: Record<QrEcc, number> = { L: 0, M: 1, Q: 2, H: 3 }
/** The two format bits for each level, in L M Q H order. */
const FORMAT_BITS = [1, 0, 3, 2]

/** Error correction codewords per block, by level then version 1–40. */
const ECC_PER_BLOCK = [
  [7, 10, 15, 20, 26, 18, 20, 24, 30, 18, 20, 24, 26, 30, 22, 24, 28, 30, 28, 28, 28, 28, 30, 30, 26, 28, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30],
  [10, 16, 26, 18, 24, 16, 18, 22, 22, 26, 30, 22, 22, 24, 24, 28, 28, 26, 26, 26, 26, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28],
  [13, 22, 18, 26, 18, 24, 18, 22, 20, 24, 28, 26, 24, 20, 30, 24, 28, 28, 26, 30, 28, 30, 30, 30, 30, 28, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30],
  [17, 28, 22, 16, 22, 28, 26, 26, 24, 28, 24, 28, 22, 24, 24, 30, 28, 28, 26, 28, 30, 24, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30],
]

/** Error correction blocks, by level then version 1–40. */
const BLOCKS = [
  [1, 1, 1, 1, 1, 2, 2, 2, 2, 4, 4, 4, 4, 4, 6, 6, 6, 6, 7, 8, 8, 9, 9, 10, 12, 12, 12, 13, 14, 15, 16, 17, 18, 19, 19, 20, 21, 22, 24, 25],
  [1, 1, 1, 2, 2, 4, 4, 4, 5, 5, 5, 8, 9, 9, 10, 10, 11, 13, 14, 16, 17, 17, 18, 20, 21, 23, 25, 26, 28, 29, 31, 33, 35, 37, 38, 40, 43, 45, 47, 49],
  [1, 1, 2, 2, 4, 4, 6, 6, 8, 8, 8, 10, 12, 16, 12, 17, 16, 18, 21, 20, 23, 23, 25, 27, 29, 34, 34, 35, 38, 40, 43, 45, 48, 51, 53, 56, 59, 62, 65, 68],
  [1, 1, 2, 4, 4, 4, 5, 6, 8, 8, 11, 11, 16, 16, 18, 16, 19, 21, 25, 25, 25, 34, 30, 32, 35, 37, 40, 42, 45, 48, 51, 54, 57, 60, 63, 66, 70, 74, 77, 81],
]

const MASKS: ((x: number, y: number) => boolean)[] = [
  (x, y) => (x + y) % 2 === 0,
  (_, y) => y % 2 === 0,
  (x) => x % 3 === 0,
  (x, y) => (x + y) % 3 === 0,
  (x, y) => (Math.floor(x / 3) + Math.floor(y / 2)) % 2 === 0,
  (x, y) => ((x * y) % 2) + ((x * y) % 3) === 0,
  (x, y) => (((x * y) % 2) + ((x * y) % 3)) % 2 === 0,
  (x, y) => (((x + y) % 2) + ((x * y) % 3)) % 2 === 0,
]

/** Modules left for data and error correction once the function patterns are drawn. */
function rawModules(version: number): number {
  let n = (16 * version + 128) * version + 64
  if (version >= 2) {
    const align = Math.floor(version / 7) + 2
    n -= (25 * align - 10) * align - 55
    if (version >= 7) n -= 36
  }
  return n
}

function dataCodewords(version: number, ecc: number): number {
  return Math.floor(rawModules(version) / 8) - ECC_PER_BLOCK[ecc][version - 1] * BLOCKS[ecc][version - 1]
}

function alignmentCenters(version: number): number[] {
  if (version === 1) return []
  const count = Math.floor(version / 7) + 2
  const step = version === 32 ? 26 : Math.ceil((version * 4 + 4) / (count * 2 - 2)) * 2
  const out = [6]
  for (let pos = version * 4 + 10; out.length < count; pos -= step) out.splice(1, 0, pos)
  return out
}

/** Multiply in GF(256) with the QR polynomial x^8 + x^4 + x^3 + x^2 + 1. */
function gfMul(x: number, y: number): number {
  let z = 0
  for (let i = 7; i >= 0; i--) {
    z = (z << 1) ^ ((z >>> 7) * 0x11d)
    z ^= ((y >>> i) & 1) * x
  }
  return z
}

function rsDivisor(degree: number): number[] {
  const out = new Array<number>(degree).fill(0)
  out[degree - 1] = 1
  let root = 1
  for (let i = 0; i < degree; i++) {
    for (let j = 0; j < degree; j++) {
      out[j] = gfMul(out[j], root)
      if (j + 1 < degree) out[j] ^= out[j + 1]
    }
    root = gfMul(root, 2)
  }
  return out
}

function rsRemainder(data: number[], divisor: number[]): number[] {
  const out = divisor.map(() => 0)
  for (const byte of data) {
    const factor = byte ^ (out.shift() as number)
    out.push(0)
    divisor.forEach((coef, i) => (out[i] ^= gfMul(coef, factor)))
  }
  return out
}

/** Splits the data into blocks, adds each block's error correction and interleaves them. */
function interleave(data: number[], version: number, ecc: number): number[] {
  const blocks = BLOCKS[ecc][version - 1]
  const eccLen = ECC_PER_BLOCK[ecc][version - 1]
  const raw = Math.floor(rawModules(version) / 8)
  const short = blocks - (raw % blocks)
  const shortLen = Math.floor(raw / blocks)
  const divisor = rsDivisor(eccLen)
  const all: number[][] = []
  for (let i = 0, k = 0; i < blocks; i++) {
    const part = data.slice(k, k + shortLen - eccLen + (i < short ? 0 : 1))
    k += part.length
    const check = rsRemainder(part, divisor)
    if (i < short) part.push(0)
    all.push(part.concat(check))
  }
  const out: number[] = []
  for (let i = 0; i < all[0].length; i++) {
    all.forEach((block, j) => {
      if (i !== shortLen - eccLen || j >= short) out.push(block[i])
    })
  }
  return out
}

function utf8(text: string): number[] {
  return Array.from(new TextEncoder().encode(text))
}

/** Encodes text as a QR code in byte mode. Rows of modules, true is dark, no quiet zone. */
export function qrMatrix(text: string, ecc: QrEcc = 'M'): boolean[][] {
  const level = ECC_ORDER[ecc]
  const bytes = utf8(text)
  let version = 1
  for (; version <= 40; version++) {
    if (4 + (version < 10 ? 8 : 16) + bytes.length * 8 <= dataCodewords(version, level) * 8) break
  }
  if (version > 40) throw new Error('Text is too long for a QR code')

  // Data bits: mode, length, bytes, terminator, then padding to capacity.
  const bits: number[] = []
  const put = (value: number, len: number) => {
    for (let i = len - 1; i >= 0; i--) bits.push((value >>> i) & 1)
  }
  const capacity = dataCodewords(version, level) * 8
  put(4, 4)
  put(bytes.length, version < 10 ? 8 : 16)
  for (const b of bytes) put(b, 8)
  put(0, Math.min(4, capacity - bits.length))
  put(0, (8 - (bits.length % 8)) % 8)
  for (let pad = 0xec; bits.length < capacity; pad ^= 0xec ^ 0x11) put(pad, 8)
  const data: number[] = []
  for (let i = 0; i < bits.length; i += 8) data.push(bits.slice(i, i + 8).reduce((acc, b) => (acc << 1) | b, 0))
  const codewords = interleave(data, version, level)

  const size = version * 4 + 17
  const grid = Array.from({ length: size }, () => new Array<boolean>(size).fill(false))
  const fixed = Array.from({ length: size }, () => new Array<boolean>(size).fill(false))
  const set = (x: number, y: number, dark: boolean) => {
    grid[y][x] = dark
    fixed[y][x] = true
  }

  for (let i = 0; i < size; i++) {
    set(6, i, i % 2 === 0)
    set(i, 6, i % 2 === 0)
  }
  for (const [cx, cy] of [[3, 3], [size - 4, 3], [3, size - 4]]) {
    for (let dy = -4; dy <= 4; dy++) {
      for (let dx = -4; dx <= 4; dx++) {
        const dist = Math.max(Math.abs(dx), Math.abs(dy))
        const x = cx + dx
        const y = cy + dy
        if (x >= 0 && x < size && y >= 0 && y < size) set(x, y, dist !== 2 && dist !== 4)
      }
    }
  }
  const centers = alignmentCenters(version)
  const last = centers.length - 1
  centers.forEach((cx, i) =>
    centers.forEach((cy, j) => {
      if ((i === 0 && j === 0) || (i === 0 && j === last) || (i === last && j === 0)) return
      for (let dy = -2; dy <= 2; dy++) for (let dx = -2; dx <= 2; dx++) set(cx + dx, cy + dy, Math.max(Math.abs(dx), Math.abs(dy)) !== 1)
    }),
  )

  const drawFormat = (mask: number) => {
    const value = (FORMAT_BITS[level] << 3) | mask
    let rem = value
    for (let i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >>> 9) * 0x537)
    const f = ((value << 10) | rem) ^ 0x5412
    const bit = (i: number) => ((f >>> i) & 1) === 1
    for (let i = 0; i <= 5; i++) set(8, i, bit(i))
    set(8, 7, bit(6))
    set(8, 8, bit(7))
    set(7, 8, bit(8))
    for (let i = 9; i < 15; i++) set(14 - i, 8, bit(i))
    for (let i = 0; i < 8; i++) set(size - 1 - i, 8, bit(i))
    for (let i = 8; i < 15; i++) set(8, size - 15 + i, bit(i))
    set(8, size - 8, true)
  }
  drawFormat(0)

  if (version >= 7) {
    let rem = version
    for (let i = 0; i < 12; i++) rem = (rem << 1) ^ ((rem >>> 11) * 0x1f25)
    const v = (version << 12) | rem
    for (let i = 0; i < 18; i++) {
      const dark = ((v >>> i) & 1) === 1
      const a = size - 11 + (i % 3)
      const b = Math.floor(i / 3)
      set(a, b, dark)
      set(b, a, dark)
    }
  }

  // Codewords zigzag up and down two columns at a time from the right, skipping the timing column.
  let n = 0
  for (let right = size - 1; right >= 1; right -= 2) {
    if (right === 6) right = 5
    const upward = ((right + 1) & 2) === 0
    for (let vert = 0; vert < size; vert++) {
      const y = upward ? size - 1 - vert : vert
      for (let j = 0; j < 2; j++) {
        const x = right - j
        if (fixed[y][x] || n >= codewords.length * 8) continue
        grid[y][x] = ((codewords[n >>> 3] >>> (7 - (n & 7))) & 1) === 1
        n++
      }
    }
  }

  const masked = (mask: number) => {
    const test = MASKS[mask]
    for (let y = 0; y < size; y++) for (let x = 0; x < size; x++) if (!fixed[y][x] && test(x, y)) grid[y][x] = !grid[y][x]
    drawFormat(mask)
  }
  let best = 0
  let bestScore = Infinity
  for (let mask = 0; mask < 8; mask++) {
    masked(mask)
    const score = penalty(grid)
    if (score < bestScore) {
      best = mask
      bestScore = score
    }
    masked(mask) // xor again to undo
  }
  masked(best)
  return grid
}

/** The ISO/IEC 18004 mask penalty: runs, 2x2 blocks, finder-like patterns, dark balance. */
function penalty(grid: boolean[][]): number {
  const size = grid.length
  let score = 0
  const line = (at: (i: number) => boolean) => {
    // run lengths, newest first; the quiet zone counts as light on both ends
    const history = [0, 0, 0, 0, 0, 0, 0]
    const push = (run: number) => {
      if (history[0] === 0) run += size
      history.pop()
      history.unshift(run)
    }
    const finders = () => {
      const [h0, n, h2, h3, h4, h5, h6] = history
      const core = n > 0 && h2 === n && h3 === n * 3 && h4 === n && h5 === n
      return (core && h0 >= n * 4 && h6 >= n ? 1 : 0) + (core && h6 >= n * 4 && h0 >= n ? 1 : 0)
    }
    let color = false
    let run = 0
    for (let i = 0; i < size; i++) {
      if (at(i) === color) {
        run++
        if (run === 5) score += 3
        else if (run > 5) score++
      } else {
        push(run)
        if (!color) score += finders() * 40
        color = at(i)
        run = 1
      }
    }
    if (color) {
      push(run)
      run = 0
    }
    push(run + size)
    score += finders() * 40
  }
  for (let y = 0; y < size; y++) line((x) => grid[y][x])
  for (let x = 0; x < size; x++) line((y) => grid[y][x])

  let dark = 0
  for (let y = 0; y < size; y++) {
    for (let x = 0; x < size; x++) {
      if (grid[y][x]) dark++
      if (x < size - 1 && y < size - 1) {
        const c = grid[y][x]
        if (c === grid[y][x + 1] && c === grid[y + 1][x] && c === grid[y + 1][x + 1]) score += 3
      }
    }
  }
  const total = size * size
  score += (Math.ceil(Math.abs(dark * 20 - total * 10) / total) - 1) * 10
  return score
}

/** An SVG path of the dark modules, one rect per horizontal run, offset by the quiet zone. */
export function qrPath(matrix: boolean[][], quiet = 4): { size: number; d: string } {
  let d = ''
  matrix.forEach((row, y) => {
    for (let x = 0; x < row.length; x++) {
      if (!row[x]) continue
      let len = 1
      while (row[x + len]) len++
      d += `M${x + quiet} ${y + quiet}h${len}v1h-${len}z`
      x += len - 1
    }
  })
  return { size: matrix.length + quiet * 2, d }
}
