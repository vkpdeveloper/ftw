import { describe, expect, test } from 'bun:test'
import { BLACK_LEVEL, BLACK_SAMPLE_LONG, blackSample, CLEAR_PICTURE, FrameHold, HOLD_MAX_MS, isBlack, KEEP_EVERY } from '../src/shared/blackframe'

/** RGBA pixels [width] by [height], all of [rgb], with [spots] set to other colours. */
function pixels(width: number, height: number, rgb: [number, number, number], spots: { x: number; y: number; rgb: [number, number, number] }[] = []): Uint8ClampedArray {
  const data = new Uint8ClampedArray(width * height * 4)
  for (let i = 0; i < width * height; i++) data.set([...rgb, 255], i * 4)
  for (const spot of spots) data.set([...spot.rgb, 255], (spot.y * width + spot.x) * 4)
  return data
}

const PHONE = { width: 1080, height: 2400 }

describe('blackSample', () => {
  test('reads the whole frame, smaller, in its own shape', () => {
    const s = blackSample(PHONE)
    expect(s.height).toBe(BLACK_SAMPLE_LONG)
    expect(s.width).toBe(Math.round((1080 * BLACK_SAMPLE_LONG) / 2400))
    const wide = blackSample({ width: 2400, height: 1080 })
    expect(wide).toEqual({ width: s.height, height: s.width })
  })

  test('a small frame is read as it is', () => {
    expect(blackSample({ width: 100, height: 200 })).toEqual({ width: 100, height: 200 })
  })

  test('never reads an empty copy', () => {
    expect(blackSample({ width: 0, height: 0 })).toEqual({ width: 1, height: 1 })
    expect(blackSample({ width: 1, height: 5000 }).width).toBe(1)
  })

  test('stays small enough to read a few times a second', () => {
    const s = blackSample({ width: 1440, height: 3200 })
    expect(s.width * s.height).toBeLessThan(40000)
  })
})

describe('isBlack', () => {
  test('a picture of all black is black', () => {
    expect(isBlack(pixels(20, 40, [0, 0, 0]), 20, 40)).toBe(true)
  })

  test('the faint noise of a compressed black still counts as black', () => {
    const data = pixels(20, 40, [2, 3, 1], [{ x: 4, y: 7, rgb: [BLACK_LEVEL, BLACK_LEVEL, BLACK_LEVEL] }])
    expect(isBlack(data, 20, 40)).toBe(true)
  })

  test('one pixel with anything in it is enough to show', () => {
    expect(isBlack(pixels(20, 40, [0, 0, 0], [{ x: 19, y: 39, rgb: [BLACK_LEVEL + 1, 0, 0] }]), 20, 40)).toBe(false)
    expect(isBlack(pixels(20, 40, [0, 0, 0], [{ x: 0, y: 0, rgb: [0, 0, 40] }]), 20, 40)).toBe(false)
    expect(isBlack(pixels(20, 40, [0, 0, 0], [{ x: 10, y: 20, rgb: [0, 30, 0] }]), 20, 40)).toBe(false)
  })

  test('a dark screen with thin text, shrunk and smoothed, is not black', () => {
    // A 2 px white stroke in a 9 px cell averages to about 57.
    expect(isBlack(pixels(20, 40, [0, 0, 0], [{ x: 5, y: 5, rgb: [57, 57, 57] }]), 20, 40)).toBe(false)
  })

  test('a dark grey app is not black', () => {
    expect(isBlack(pixels(20, 40, [18, 18, 18]), 20, 40)).toBe(false)
  })

  test('alpha does not count', () => {
    const data = pixels(4, 4, [0, 0, 0])
    for (let i = 3; i < data.length; i += 4) data[i] = 0
    expect(isBlack(data, 4, 4)).toBe(true)
  })

  test('nothing to read is not black', () => {
    expect(isBlack(new Uint8ClampedArray(0), 0, 0)).toBe(false)
    expect(isBlack(new Uint8ClampedArray(0), 10, 10)).toBe(false)
  })

  test('reads no further than the data goes', () => {
    expect(isBlack(pixels(2, 2, [0, 0, 0]), 10, 10)).toBe(true)
  })
})

describe('FrameHold', () => {
  test('keeps the first good picture at once, then about once a second', () => {
    const h = new FrameHold()
    expect(h.push(false, PHONE, 0)).toEqual({ keep: true, hold: false })
    expect(h.push(false, PHONE, 250)).toEqual({ keep: false, hold: false })
    expect(h.push(false, PHONE, KEEP_EVERY - 1)).toEqual({ keep: false, hold: false })
    expect(h.push(false, PHONE, KEEP_EVERY)).toEqual({ keep: true, hold: false })
    expect(h.push(false, PHONE, KEEP_EVERY + 250)).toEqual({ keep: false, hold: false })
  })

  test('shows the kept picture while the picture is black, and stops at the first good reading', () => {
    const h = new FrameHold()
    h.push(false, PHONE, 0)
    expect(h.push(true, PHONE, 250)).toEqual({ keep: false, hold: true })
    expect(h.push(true, PHONE, 5000)).toEqual({ keep: false, hold: true })
    expect(h.push(false, PHONE, 5250).hold).toBe(false)
  })

  test('never keeps a black picture', () => {
    const h = new FrameHold()
    h.push(false, PHONE, 0)
    for (let at = 250; at < 10000; at += 250) expect(h.push(true, PHONE, at).keep).toBe(false)
  })

  test('the first good reading after black is kept if the last copy is old enough', () => {
    const h = new FrameHold()
    h.push(false, PHONE, 0)
    h.push(true, PHONE, 250)
    expect(h.push(false, PHONE, 500).keep).toBe(false)
    h.push(true, PHONE, 750)
    expect(h.push(false, PHONE, 3000).keep).toBe(true)
  })

  test('holds for at most the cap, then shows what the phone sends', () => {
    const h = new FrameHold()
    h.push(false, PHONE, 0)
    const start = 250
    expect(h.push(true, PHONE, start).hold).toBe(true)
    expect(h.push(true, PHONE, start + HOLD_MAX_MS - 1).hold).toBe(true)
    expect(h.push(true, PHONE, start + HOLD_MAX_MS).hold).toBe(false)
    expect(h.push(true, PHONE, start + HOLD_MAX_MS + 60000).hold).toBe(false)
  })

  test('a new black spell after a good picture gets a fresh cap', () => {
    const h = new FrameHold()
    h.push(false, PHONE, 0)
    h.push(true, PHONE, 250)
    expect(h.push(true, PHONE, 250 + HOLD_MAX_MS).hold).toBe(false)
    h.push(false, PHONE, 20000)
    expect(h.push(true, PHONE, 20250).hold).toBe(true)
    expect(h.push(true, PHONE, 20250 + HOLD_MAX_MS - 1).hold).toBe(true)
  })

  test('nothing to hold before the first good picture', () => {
    const h = new FrameHold()
    expect(h.push(true, PHONE, 0)).toEqual({ keep: false, hold: false })
    expect(h.push(true, PHONE, 1000)).toEqual({ keep: false, hold: false })
    // The first good picture after that is kept, and a black one after it held.
    expect(h.push(false, PHONE, 2000).keep).toBe(true)
    expect(h.push(true, PHONE, 2250).hold).toBe(true)
  })

  test('a black picture of a new size is not covered by one of the old size', () => {
    const h = new FrameHold()
    h.push(false, PHONE, 0)
    const turned = { width: PHONE.height, height: PHONE.width }
    expect(h.push(true, turned, 250).hold).toBe(false)
    // Back at the old size, the old copy is gone too.
    expect(h.push(true, PHONE, 500).hold).toBe(false)
  })

  test('a change of size while holding lets go at once', () => {
    const h = new FrameHold()
    h.push(false, PHONE, 0)
    expect(h.push(true, PHONE, 250).hold).toBe(true)
    expect(h.push(true, { width: 720, height: 1600 }, 500).hold).toBe(false)
  })

  test('a good picture of a new size is kept at once', () => {
    const h = new FrameHold()
    h.push(false, PHONE, 0)
    expect(h.push(false, { width: 720, height: 1600 }, 250).keep).toBe(true)
    expect(h.push(true, { width: 720, height: 1600 }, 500).hold).toBe(true)
  })

  test('a copy that could not be made is not shown', () => {
    const h = new FrameHold()
    h.push(false, PHONE, 0)
    h.drop()
    expect(h.push(true, PHONE, 250).hold).toBe(false)
  })

  test('reset forgets the kept picture and the black spell', () => {
    const h = new FrameHold()
    h.push(false, PHONE, 0)
    h.push(true, PHONE, 250)
    h.reset()
    expect(h.push(true, PHONE, 500).hold).toBe(false)
    expect(h.push(false, PHONE, 750).keep).toBe(true)
  })

  test('the window starts with a clear picture', () => {
    expect(CLEAR_PICTURE).toEqual({ black: false, held: false })
  })
})

describe('FrameHold with unchanged frames', () => {
  test('a still screen is copied once, not again every second', () => {
    const h = new FrameHold()
    expect(h.push(false, PHONE, 0, true).keep).toBe(true)
    for (let at = 500; at <= 10000; at += 500) expect(h.push(false, PHONE, at, false).keep).toBe(false)
  })

  test('a new frame is copied once the last copy is old enough', () => {
    const h = new FrameHold()
    h.push(false, PHONE, 0, true)
    expect(h.push(false, PHONE, 500, true).keep).toBe(false)
    // No newer frame since, but the one at 500 was never copied: copy it now.
    expect(h.push(false, PHONE, KEEP_EVERY, false).keep).toBe(true)
    expect(h.push(false, PHONE, 2 * KEEP_EVERY, false).keep).toBe(false)
  })

  test('the first picture, and one of a new size, are kept even when read before', () => {
    const h = new FrameHold()
    expect(h.push(false, PHONE, 0, false).keep).toBe(true)
    expect(h.push(false, { width: 720, height: 1600 }, 500, false).keep).toBe(true)
  })

  test('unchanged black frames still end the hold at the cap', () => {
    const h = new FrameHold()
    h.push(false, PHONE, 0, true)
    expect(h.push(true, PHONE, 500, true).hold).toBe(true)
    expect(h.push(true, PHONE, 500 + HOLD_MAX_MS - 1, false).hold).toBe(true)
    expect(h.push(true, PHONE, 500 + HOLD_MAX_MS, false).hold).toBe(false)
  })
})
