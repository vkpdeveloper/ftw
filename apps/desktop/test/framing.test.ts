import { expect, test } from 'bun:test'
import { randomBytes } from 'node:crypto'
import { encodeFrame, FrameReader } from '../src/core/framing'
import { CipherState } from '../src/core/noise'

/** A deterministic run of read sizes, from 1 byte up past a whole frame. */
function* sizes(seed: number): Generator<number> {
  let x = seed
  const picks = [1, 1, 2, 3, 7, 100, 4096, 60_000, 65_536, 70_000]
  for (;;) {
    x = (x * 1103515245 + 12345) % 2 ** 31
    yield picks[x % picks.length]
  }
}

test('frames come out whole and in order however TCP splits or merges the reads', () => {
  const messages = [Buffer.alloc(0), Buffer.from('a'), randomBytes(65_535), randomBytes(60_021), randomBytes(1), randomBytes(2), randomBytes(300), Buffer.alloc(0), randomBytes(40_000)]
  const wire = Buffer.concat(messages.map(encodeFrame))
  for (let seed = 1; seed <= 40; seed++) {
    const reader = new FrameReader()
    const out: Buffer[] = []
    const take = sizes(seed)
    for (let at = 0; at < wire.length; ) {
      const n = take.next().value as number
      // Each read in its own buffer, as a socket gives them.
      out.push(...reader.push(Buffer.from(wire.subarray(at, at + n))))
      at += n
    }
    expect(out.length).toBe(messages.length)
    out.forEach((frame, i) => expect(frame.equals(messages[i])).toBe(true))
  }
})

test('a header split one byte at a time across reads still reads right', () => {
  const reader = new FrameReader()
  const wire = encodeFrame(Buffer.alloc(513, 9))
  const out: Buffer[] = []
  out.push(...reader.push(wire.subarray(0, 1)))
  out.push(...reader.push(Buffer.alloc(0)))
  out.push(...reader.push(wire.subarray(1, 2)))
  out.push(...reader.push(wire.subarray(2, 3)))
  out.push(...reader.push(wire.subarray(3)))
  expect(out).toHaveLength(1)
  expect(out[0].equals(Buffer.alloc(513, 9))).toBe(true)
})

test('a highly fragmented frame leaves the next frame intact', () => {
  const reader = new FrameReader()
  const body = Buffer.alloc(30_000, 7)
  const wire = encodeFrame(body)
  const early: Buffer[] = []
  for (let i = 0; i < wire.length - 1; i++) early.push(...reader.push(wire.subarray(i, i + 1)))
  expect(early).toEqual([])
  const frames = reader.push(Buffer.concat([wire.subarray(-1), encodeFrame(Buffer.from('next'))]))
  expect(frames.map((frame) => frame.length)).toEqual([body.length, 4])
  expect(frames[0].equals(body)).toBe(true)
  expect(frames[1].toString()).toBe('next')
})

test('encrypted frames read through the reader decrypt in order, and a flipped byte is still refused', () => {
  const key = randomBytes(32)
  const tx = new CipherState(key)
  const rx = new CipherState(key)
  const plain = [randomBytes(60_005), Buffer.from('hello'), randomBytes(17)]
  const wire = Buffer.concat(plain.map((p) => tx.encryptFrame(p)))
  const reader = new FrameReader()
  const frames = [...reader.push(wire.subarray(0, 40_000)), ...reader.push(wire.subarray(40_000))]
  expect(frames.map((f) => rx.decryptWithAd(Buffer.alloc(0), f).equals(plain[frames.indexOf(f)]))).toEqual([true, true, true])
  const bad = Buffer.from(tx.encryptFrame(Buffer.from('later')).subarray(2))
  bad[0] ^= 1
  expect(() => rx.decryptWithAd(Buffer.alloc(0), bad)).toThrow()
})
