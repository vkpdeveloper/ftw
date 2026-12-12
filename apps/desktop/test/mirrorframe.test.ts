import { describe, expect, test } from 'bun:test'
import {
  centeredBounds,
  chromeExtra,
  chromeFor,
  DEFAULT_MIRROR_PREFS,
  fitScreen,
  FRAMED,
  MAX_SHARE,
  MIN_SCREEN_SHORT,
  MIN_SHARE,
  nearestSize,
  nextTurn,
  parseScreenSet,
  readMirrorPrefs,
  SCREEN_ONLY,
  shotName,
  screenForShare,
  screenForSize,
  shareForScreen,
  SIZE_SHARE,
  STREAM_MAX,
  STREAM_MIN,
  streamTarget,
  turnedSize,
  unturnPoint,
  windowFor,
  worthAsking,
  type MirrorSize,
  type Size,
} from '../src/shared/mirrorframe'

const phone = { width: 576, height: 1280 }
const laptop = { width: 1470, height: 920 }
const desk = { width: 2560, height: 1400 }

describe('mirror window sizes', () => {
  test('each size takes its share of the work area, held upright', () => {
    for (const size of ['small', 'medium', 'large'] as MirrorSize[]) {
      const screen = screenForSize(size, phone, desk, FRAMED)
      const window = windowFor(screen, FRAMED)
      expect(Math.abs(window.height - SIZE_SHARE[size] * desk.height)).toBeLessThanOrEqual(2)
      expect(screen.width / screen.height).toBeCloseTo(phone.width / phone.height, 2)
    }
  })

  test('small, medium and large grow in that order and large fits the work area', () => {
    const [s, m, l] = (['small', 'medium', 'large'] as MirrorSize[]).map((size) => screenForSize(size, phone, laptop, FRAMED))
    expect(s.height).toBeLessThan(m.height)
    expect(m.height).toBeLessThan(l.height)
    const window = windowFor(l, FRAMED)
    expect(window.height).toBeLessThanOrEqual(laptop.height)
    expect(window.width).toBeLessThanOrEqual(laptop.width)
  })

  test('sizes follow the display: a taller work area gives a bigger phone', () => {
    expect(screenForSize('medium', phone, desk, FRAMED).height).toBeGreaterThan(screenForSize('medium', phone, laptop, FRAMED).height)
  })

  test('a turned phone keeps its size, like turning it in the hand', () => {
    const upright = screenForSize('medium', phone, desk, FRAMED)
    const turned = screenForSize('medium', { width: phone.height, height: phone.width }, desk, FRAMED)
    expect(turned.width).toBe(upright.height)
    expect(turned.height).toBe(upright.width)
  })

  test('a turned phone too wide for the work area shrinks to fit it', () => {
    const narrow = { width: 900, height: 1400 }
    const screen = screenForSize('large', { width: 1280, height: 576 }, narrow, FRAMED)
    const window = windowFor(screen, FRAMED)
    expect(window.width).toBeLessThanOrEqual(narrow.width)
    expect(screen.width / screen.height).toBeCloseTo(1280 / 576, 1)
  })

  test('never smaller than a usable phone, even on a tiny screen', () => {
    const screen = screenForSize('small', phone, { width: 800, height: 300 }, FRAMED)
    expect(Math.min(screen.width, screen.height)).toBeGreaterThanOrEqual(MIN_SCREEN_SHORT)
  })

  test('on a dense display a size never outgrows the sharpest stream', () => {
    const tall = { width: 2560, height: 2000 }
    const screen = screenForSize('large', phone, tall, FRAMED, 2)
    expect(screen.height).toBeLessThanOrEqual(STREAM_MAX / 2)
    expect(screenForSize('large', phone, tall, FRAMED, 1).height).toBeGreaterThan(screen.height)
  })

  test('screen only has no bezel and the same strips', () => {
    expect(chromeFor(false)).toEqual(SCREEN_ONLY)
    expect(SCREEN_ONLY.bezel).toBe(0)
    expect(chromeExtra(FRAMED).width - chromeExtra(SCREEN_ONLY).width).toBe(2 * FRAMED.bezel)
  })
})

describe('resizing by hand', () => {
  const sizes = (area: Size) =>
    ({
      small: screenForSize('small', phone, area, FRAMED),
      medium: screenForSize('medium', phone, area, FRAMED),
      large: screenForSize('large', phone, area, FRAMED),
    }) as Record<MirrorSize, Size>

  test('the screen keeps the phone shape inside any window', () => {
    const screen = fitScreen({ width: 500, height: 700 }, phone, FRAMED)
    expect(screen.width / screen.height).toBeCloseTo(phone.width / phone.height, 2)
    const window = windowFor(screen, FRAMED)
    expect(window.width).toBeLessThanOrEqual(500)
    expect(window.height).toBeLessThanOrEqual(700)
  })

  test('a window close to a size snaps to it', () => {
    const medium = sizes(laptop).medium
    const near = { width: Math.round(medium.width * 1.03), height: Math.round(medium.height * 1.03) }
    expect(nearestSize(near, sizes(laptop))).toBe('medium')
  })

  test('a window between sizes stays custom, and its share is kept for next time', () => {
    const all = sizes(laptop)
    const between = { width: Math.round((all.medium.width + all.large.width) / 2), height: Math.round((all.medium.height + all.large.height) / 2) }
    expect(nearestSize(between, all)).toBeNull()
    const share = shareForScreen(between, laptop, FRAMED)
    expect(share).toBeGreaterThan(SIZE_SHARE.medium)
    expect(share).toBeLessThan(SIZE_SHARE.large)
    const again = screenForShare(share, phone, laptop, FRAMED)
    expect(Math.abs(again.height - between.height)).toBeLessThanOrEqual(2)
  })

  test('a custom share stays within its limits', () => {
    expect(shareForScreen({ width: 10, height: 20 }, laptop, FRAMED)).toBe(MIN_SHARE)
    expect(shareForScreen({ width: 5000, height: 9000 }, laptop, FRAMED)).toBe(MAX_SHARE)
  })

  test('a window grows from its middle and stays inside the work area', () => {
    const area = { x: 0, y: 25, width: 1470, height: 920 }
    expect(centeredBounds({ x: 500, y: 200, width: 300, height: 600 }, { width: 400, height: 700 }, area)).toEqual({ x: 450, y: 150, width: 400, height: 700 })
    const edge = centeredBounds({ x: 1300, y: 30, width: 300, height: 600 }, { width: 700, height: 400 }, area)
    expect(edge.x + edge.width).toBeLessThanOrEqual(area.x + area.width)
    expect(edge.y).toBeGreaterThanOrEqual(area.y)
  })
})

describe('turning', () => {
  test('a quarter turn swaps the sides, a half turn does not', () => {
    expect(turnedSize(phone, 90)).toEqual({ width: 1280, height: 576 })
    expect(turnedSize(phone, 180)).toEqual(phone)
    expect(turnedSize(phone, 270)).toEqual({ width: 1280, height: 576 })
  })

  test('turns go round clockwise', () => {
    expect(nextTurn(0)).toBe(90)
    expect(nextTurn(90)).toBe(180)
    expect(nextTurn(270)).toBe(0)
  })

  test('a point on the turned screen lands where it looks on the phone', () => {
    // The phone's top left corner, as each turn shows it.
    expect(unturnPoint(0, 0, 0)).toEqual({ x: 0, y: 0 })
    expect(unturnPoint(1, 0, 90)).toEqual({ x: 0, y: 0 })
    expect(unturnPoint(1, 1, 180)).toEqual({ x: 0, y: 0 })
    expect(unturnPoint(0, 1, 270)).toEqual({ x: 0, y: 0 })
    // A point a quarter down the phone's left edge, turned clockwise, sits near the top right.
    expect(unturnPoint(0.75, 0, 90)).toEqual({ x: 0, y: 0.25 })
  })

  test('turning there and back maps every point to itself', () => {
    for (const turn of [0, 90, 180, 270] as const) {
      const p = unturnPoint(0.2, 0.7, turn)
      const back = turn === 0 ? p : unturnPoint(p.x, p.y, ((360 - turn) % 360) as 0 | 90 | 180 | 270)
      expect(back.x).toBeCloseTo(0.2, 6)
      expect(back.y).toBeCloseTo(0.7, 6)
    }
  })
})

describe('stream quality', () => {
  test('the stream matches the window in device pixels', () => {
    const target = streamTarget({ width: 300, height: 667 }, 2)
    expect(target.maxSize).toBe(1344)
    expect(target.maxSize % 16).toBe(0)
  })

  test('a small window on a plain display asks for a small stream', () => {
    const small = streamTarget({ width: 180, height: 400 }, 1)
    const large = streamTarget({ width: 400, height: 890 }, 2)
    expect(small.maxSize).toBe(STREAM_MIN)
    expect(small.bitrate).toBeLessThan(large.bitrate)
  })

  test('the stream and bit rate stay within their caps', () => {
    const huge = streamTarget({ width: 2000, height: 4000 }, 3)
    expect(huge.maxSize).toBe(STREAM_MAX)
    expect(huge.bitrate).toBe(6_600_000)
    expect(streamTarget({ width: 4000, height: 4000 }, 1).bitrate).toBe(12_000_000)
    expect(streamTarget({ width: 10, height: 20 }, 1).bitrate).toBe(800_000)
    expect(streamTarget({ width: 300, height: 600 }, Number.NaN).maxSize).toBe(608)
  })

  test('a landscape window asks for the same long side as an upright one', () => {
    expect(streamTarget({ width: 667, height: 300 }, 2)).toEqual(streamTarget({ width: 300, height: 667 }, 2))
  })

  test('only a real change is worth a new stream', () => {
    const now = { maxSize: 1280, bitrate: 4_000_000 }
    expect(worthAsking(null, now)).toBe(true)
    expect(worthAsking(now, { maxSize: 1344, bitrate: 4_400_000 })).toBe(false)
    expect(worthAsking(now, { maxSize: 960, bitrate: 2_000_000 })).toBe(true)
    expect(worthAsking(now, { maxSize: 1920, bitrate: 8_000_000 })).toBe(true)
  })

  test('the screen.set reply is read only when it makes sense', () => {
    expect(parseScreenSet({ width: 576, height: 1280, awake: true })).toEqual({ width: 576, height: 1280 })
    expect(parseScreenSet({ width: 0, height: 1280 })).toBeNull()
    expect(parseScreenSet({ width: '576', height: 1280 })).toBeNull()
    expect(parseScreenSet(null)).toBeNull()
    expect(parseScreenSet({})).toBeNull()
  })
})

describe('saved window choices', () => {
  test('nothing saved gives the defaults', () => {
    expect(readMirrorPrefs(undefined)).toEqual(DEFAULT_MIRROR_PREFS)
    expect(readMirrorPrefs('junk')).toEqual(DEFAULT_MIRROR_PREFS)
  })

  test('saved choices come back, and a named size uses its own share', () => {
    expect(readMirrorPrefs({ onTop: true, size: 'large', share: 0.4, framed: false, awake: false })).toEqual({
      onTop: true,
      size: 'large',
      share: SIZE_SHARE.large,
      framed: false,
      awake: false,
    })
  })

  test('a custom share is kept within limits; broken values fall back', () => {
    expect(readMirrorPrefs({ size: 'custom', share: 5 }).share).toBe(MAX_SHARE)
    expect(readMirrorPrefs({ size: 'custom', share: 'big' }).share).toBe(DEFAULT_MIRROR_PREFS.share)
    expect(readMirrorPrefs({ size: 'huge', onTop: 'yes' })).toEqual(DEFAULT_MIRROR_PREFS)
  })
})

describe('screenshots', () => {
  test('a screenshot is named by its time, with no characters a file name cannot hold', () => {
    const name = shotName(new Date(2026, 11, 2, 9, 5, 7))
    expect(name).toBe('Phone screen 2026-12-02 at 09.05.07.png')
    expect(name).not.toMatch(/[\\/:*?"<>|]/)
  })
})
