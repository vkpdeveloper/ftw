import { expect, test } from 'bun:test'
import { escapeRbsp, lowDelayAnnexB, lowDelaySps, unescapeRbsp } from '../src/shared/lowdelay'

const bytes = (hex: string) => Uint8Array.from(Buffer.from(hex.replace(/\s/g, ''), 'hex'))
const hex = (a: Uint8Array | null) => (a ? Buffer.from(a).toString('hex') : null)

// 720x1600, Baseline, one reference frame, no VUI: how many Android encoders send it.
const NO_VUI = bytes('6742c01fda02d03264')
// The same with a VUI that says no frame is reordered and one is buffered (checked with ffmpeg's trace_headers).
const NO_VUI_FIXED = bytes('6742c01fda02d0326806d0402150')
// A Qualcomm 1280x720 SPS whose VUI already says no frame is reordered.
const ALREADY_LOW_DELAY = bytes('6742801fda014016e806d0a135')
const PPS = bytes('68ce3c80')
const IDR = bytes('65888400ffee')

const annexB = (...nals: Uint8Array[]) => {
  const out: number[] = []
  for (const n of nals) out.push(0, 0, 0, 1, ...n)
  return Uint8Array.from(out)
}

test('an SPS with no VUI gets one that says no frame waits to be reordered', () => {
  expect(hex(lowDelaySps(NO_VUI))).toBe(hex(NO_VUI_FIXED))
})

test('an SPS that already says so is left as it is', () => {
  expect(lowDelaySps(NO_VUI_FIXED)).toBeNull()
  expect(lowDelaySps(ALREADY_LOW_DELAY)).toBeNull()
})

test('an SPS that says frames may be reordered is believed and left alone', () => {
  // NO_VUI_FIXED with max_num_reorder_frames 2 and max_dec_frame_buffering 2.
  expect(lowDelaySps(bytes('6742c01fda02d0326806d04020dc'))).toBeNull()
  expect(lowDelayAnnexB(annexB(bytes('6742c01fda02d0326806d04020dc'), PPS, IDR))).toEqual(annexB(bytes('6742c01fda02d0326806d04020dc'), PPS, IDR))
})

test('an SPS that says 0 but buffers more than its reference frames gets its buffer cut down', () => {
  // NO_VUI_FIXED with max_dec_frame_buffering 4.
  expect(hex(lowDelaySps(bytes('6742c01fda02d0326806d040212c')))).toBe(hex(NO_VUI_FIXED))
})

test('only Baseline is touched: other profiles may reorder B frames', () => {
  const main = NO_VUI.slice()
  main[1] = 77
  expect(lowDelaySps(main)).toBeNull()
  const high = NO_VUI.slice()
  high[1] = 100
  expect(lowDelaySps(high)).toBeNull()
})

test('anything that is not an SPS, or does not read cleanly, is left alone', () => {
  expect(lowDelaySps(PPS)).toBeNull()
  expect(lowDelaySps(bytes('6742'))).toBeNull()
  // Cut short in the middle of the sizes.
  expect(lowDelaySps(NO_VUI.subarray(0, 6))).toBeNull()
  // Extra bits after the last field: an extension this does not know.
  expect(lowDelaySps(bytes('6742c01fda02d03265ff'))).toBeNull()
})

test('trailing zero bytes after the SPS do not stop the rewrite', () => {
  expect(hex(lowDelaySps(Uint8Array.from([...NO_VUI, 0, 0])))).toBe(hex(NO_VUI_FIXED))
})

test('emulation prevention bytes come out and go back in', () => {
  const rbsp = Uint8Array.from([0x42, 0, 0, 0, 0, 0, 1, 0, 0, 2, 0, 0, 3, 0x80])
  const escaped = escapeRbsp(rbsp)
  expect(Array.from(escaped)).toEqual([0x42, 0, 0, 3, 0, 0, 3, 0, 1, 0, 0, 3, 2, 0, 0, 3, 3, 0x80])
  expect(Array.from(unescapeRbsp(escaped))).toEqual(Array.from(rbsp))
})

test('a config and key frame unit gets its SPS rewritten and keeps the rest byte for byte', () => {
  const unit = annexB(NO_VUI, PPS, IDR)
  const out = lowDelayAnnexB(unit)
  expect(hex(out)).toBe(hex(annexB(NO_VUI_FIXED, PPS, IDR)))
})

test('a 3-byte start code works too', () => {
  const unit = Uint8Array.from([0, 0, 1, ...NO_VUI, 0, 0, 1, ...PPS, 0, 0, 0, 1, ...IDR])
  expect(hex(lowDelayAnnexB(unit))).toBe(hex(Uint8Array.from([0, 0, 1, ...NO_VUI_FIXED, 0, 0, 1, ...PPS, 0, 0, 0, 1, ...IDR])))
})

test('a unit with nothing to change comes back as the same array, unscanned past the first slice', () => {
  const delta = annexB(bytes('418a0011'), NO_VUI)
  expect(lowDelayAnnexB(delta)).toBe(delta)
  const done = annexB(ALREADY_LOW_DELAY, PPS, IDR)
  expect(lowDelayAnnexB(done)).toBe(done)
  const empty = new Uint8Array(0)
  expect(lowDelayAnnexB(empty)).toBe(empty)
})
