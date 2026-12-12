import { expect, test } from 'bun:test'
import { AccessUnitAssembler, KeyFrameAsker, packAccessUnit, FLAG_KEY, MAX_ACCESS_UNIT, parameterSets, sameBytes } from '../src/shared/video'

test('an access unit that never ends is dropped once it passes the cap', () => {
  const assembler = new AccessUnitAssembler()
  const chunks = packAccessUnit(new Uint8Array(MAX_ACCESS_UNIT + 200_000), FLAG_KEY, 1)
  const full = chunks.slice(0, -1) // every full chunk, never the short one that ends it
  for (const chunk of full) expect(assembler.push(chunk)).toHaveLength(0)
  // The held unit is gone: the next unit comes out on its own.
  const out = assembler.push(packAccessUnit(new Uint8Array([1, 2, 3]), 0, 2)[0])
  expect(out).toHaveLength(1)
  expect(out[0].ptsUs).toBe(2)
  expect(Array.from(out[0].data)).toEqual([1, 2, 3])
})

test('an access unit just under the cap still comes through whole', () => {
  const assembler = new AccessUnitAssembler()
  const size = MAX_ACCESS_UNIT - 1000
  const out = packAccessUnit(new Uint8Array(size), FLAG_KEY, 7).flatMap((chunk) => assembler.push(chunk))
  expect(out).toHaveLength(1)
  expect(out[0].data.length).toBe(size)
  expect(out[0].key).toBe(true)
})

test('new parameter sets after the phone turns or changes size are told apart from a repeat', () => {
  const sps = (w: number) => new Uint8Array([0, 0, 0, 1, 0x67, 0x42, 0xc0, 0x1f, w, 0, 0, 0, 1, 0x68, 0xce, 0x3c, 0x80])
  const before = parameterSets(sps(0x40))!
  expect(sameBytes(before, parameterSets(sps(0x40))!)).toBe(true)
  expect(sameBytes(before, parameterSets(sps(0x50))!)).toBe(false)
  expect(sameBytes(before, before.subarray(0, 4))).toBe(false)
})

test('a decoder waiting for a key frame asks at once, then at most once a second', () => {
  let now = 5_000
  let asked = 0
  const keys = new KeyFrameAsker(() => asked++, 1000, () => now)
  keys.ask()
  keys.ask()
  expect(asked).toBe(1)
  now += 999
  keys.ask()
  expect(asked).toBe(1)
  now += 1
  keys.ask()
  expect(asked).toBe(2)
})

