import { describe, expect, test } from 'bun:test'
import { blackSample } from '../src/shared/blackframe'
import { cropPixels, READ_EVERY, readArea, sampleLayout } from '../src/shared/mirrorsample'
import { BLANK_AFTER, topSample } from '../src/shared/statusbar'

const PHONE = { width: 1080, height: 2400 }

/** RGBA pixels [width] by [height], each pixel's red its x and green its y. */
function grid(width: number, height: number): Uint8ClampedArray {
  const data = new Uint8ClampedArray(width * height * 4)
  for (let y = 0; y < height; y++) for (let x = 0; x < width; x++) data.set([x, y, 7, 255], (y * width + x) * 4)
  return data
}

describe('sampleLayout', () => {
  test('puts the top strip above the whole picture, each at the size its check reads', () => {
    const l = sampleLayout(PHONE)
    const top = topSample(PHONE)
    const whole = blackSample(PHONE)
    expect(l.top).toEqual({ x: 0, y: 0, width: top.sample.width, height: top.sample.height, from: top.height, stripRows: top.stripRows })
    expect(l.whole).toEqual({ x: 0, y: top.sample.height, width: whole.width, height: whole.height })
    expect(l.size).toEqual({ width: Math.max(whole.width, top.sample.width), height: top.sample.height + whole.height })
  })

  test('stays small enough that one read is cheap', () => {
    const l = sampleLayout({ width: 1440, height: 3200 })
    expect(l.size.width * l.size.height).toBeLessThan(80000)
    const wide = sampleLayout({ width: 3200, height: 1440 })
    expect(wide.size.width * wide.size.height).toBeLessThan(80000)
  })

  test('the parts never overlap', () => {
    for (const frame of [PHONE, { width: 2400, height: 1080 }, { width: 100, height: 200 }, { width: 1, height: 1 }]) {
      const l = sampleLayout(frame)
      expect(l.whole.y).toBeGreaterThanOrEqual(l.top.y + l.top.height)
      expect(l.whole.y + l.whole.height).toBeLessThanOrEqual(l.size.height)
    }
  })
})

describe('readArea', () => {
  test('reads everything with the top, only the whole picture without', () => {
    const l = sampleLayout(PHONE)
    expect(readArea(l, true)).toEqual({ x: 0, y: 0, ...l.size })
    expect(readArea(l, false)).toEqual(l.whole)
  })
})

describe('cropPixels', () => {
  test('takes a box out of a read, packed row after row', () => {
    const area = { x: 0, y: 0, width: 10, height: 6 }
    const out = cropPixels(grid(10, 6), area, { x: 2, y: 3, width: 3, height: 2 })
    expect(out.length).toBe(3 * 2 * 4)
    expect([...out.slice(0, 4)]).toEqual([2, 3, 7, 255])
    expect([...out.slice(8, 12)]).toEqual([4, 3, 7, 255])
    expect([...out.slice(12, 16)]).toEqual([2, 4, 7, 255])
  })

  test('a read that starts lower in the canvas is offset', () => {
    const area = { x: 0, y: 4, width: 5, height: 3 }
    const out = cropPixels(grid(5, 3), area, { x: 0, y: 5, width: 2, height: 1 })
    // Row 5 of the canvas is row 1 of the read.
    expect([...out.slice(0, 4)]).toEqual([0, 1, 7, 255])
  })

  test('parts outside the read come back empty', () => {
    const area = { x: 0, y: 0, width: 4, height: 2 }
    const out = cropPixels(grid(4, 2), area, { x: 2, y: 1, width: 4, height: 3 })
    expect([...out.slice(0, 4)]).toEqual([2, 1, 7, 255])
    expect([...out.slice(8, 12)]).toEqual([0, 0, 0, 0])
    expect([...out.slice(16, 20)]).toEqual([0, 0, 0, 0])
  })

  test('takes plain arrays too', () => {
    const out = cropPixels(Array.from(grid(3, 1)), { x: 0, y: 0, width: 3, height: 1 }, { x: 1, y: 0, width: 1, height: 1 })
    expect([...out]).toEqual([1, 0, 7, 255])
  })
})

describe('read rate', () => {
  test('reads at most twice a second', () => {
    expect(READ_EVERY).toBeGreaterThanOrEqual(500)
  })

  test('the drawn bar still comes in within about a second', () => {
    expect(BLANK_AFTER * READ_EVERY).toBeLessThanOrEqual(1000)
  })
})
