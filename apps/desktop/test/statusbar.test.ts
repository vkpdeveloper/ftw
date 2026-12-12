import { describe, expect, test } from 'bun:test'
import { punchHole } from '../src/shared/mirrorframe'
import {
  appIconRoom,
  BLANK_AFTER,
  batteryShown,
  BlankStrip,
  notifApps,
  readStrip,
  SAMPLE_WIDTH,
  statusBarLayout,
  statusIcons,
  statusTime,
  stripBlank,
  stripSample,
  untilNextMinute,
  type StripReading,
} from '../src/shared/statusbar'

const W = SAMPLE_WIDTH
const H = 18

/** A strip filled with one colour. */
function strip(r: number, g = r, b = r, w = W, h = H): Uint8ClampedArray {
  const data = new Uint8ClampedArray(w * h * 4)
  for (let i = 0; i < w * h; i++) data.set([r, g, b, 255], i * 4)
  return data
}

function paint(data: Uint8ClampedArray, x: number, y: number, w: number, h: number, v = 255, width = W) {
  for (let yy = y; yy < y + h; yy++) for (let xx = x; xx < x + w; xx++) data.set([v, v, v, 255], (yy * width + xx) * 4)
}

/** A real dark bar: "12:34" drawn as strokes on the left, icons and a battery on the right. */
function realBar(): Uint8ClampedArray {
  const data = strip(0)
  // Four digits and a colon, each a few 1 or 2 px strokes, about 8 px tall.
  for (const x of [14, 22, 34, 42]) {
    paint(data, x, 5, 5, 1)
    paint(data, x, 9, 5, 1)
    paint(data, x, 13, 5, 1)
    paint(data, x + 4, 5, 1, 8)
  }
  paint(data, 30, 7, 1, 1)
  paint(data, 30, 11, 1, 1)
  // Wi-Fi and battery on the right.
  paint(data, 190, 6, 8, 2)
  paint(data, 192, 9, 4, 2)
  paint(data, 206, 6, 18, 7)
  return data
}

describe('readStrip', () => {
  test('a real status bar with a clock and icons is not blank', () => {
    const reading = readStrip(realBar(), W, H)
    expect(reading.dark).toBe(true)
    expect(stripBlank(reading, false)).toBe(false)
    expect(stripBlank(reading, true)).toBe(false)
  })

  test('the clock alone is enough to keep the bar real', () => {
    const data = strip(0)
    paint(data, 14, 5, 5, 1)
    paint(data, 18, 5, 1, 8)
    paint(data, 22, 5, 5, 1)
    paint(data, 22, 9, 5, 1)
    paint(data, 22, 13, 5, 1)
    expect(stripBlank(readStrip(data, W, H), false)).toBe(false)
  })

  test('solid black is blank', () => {
    const reading = readStrip(strip(0), W, H)
    expect(reading).toEqual({ level: 0, dark: true, ink: 0 })
    expect(stripBlank(reading, false)).toBe(true)
  })

  test('a plain dark grey app bar is blank', () => {
    // #202124 and #303030, dark app bars.
    expect(stripBlank(readStrip(strip(0x20, 0x21, 0x24), W, H), false)).toBe(true)
    expect(stripBlank(readStrip(strip(0x30), W, H), false)).toBe(true)
  })

  test('a dark grey bar with white icons is not blank', () => {
    const data = strip(0x30)
    paint(data, 206, 6, 18, 7)
    paint(data, 14, 5, 20, 2)
    expect(stripBlank(readStrip(data, W, H), false)).toBe(false)
  })

  test('a light strip is never blank', () => {
    const reading = readStrip(strip(245), W, H)
    expect(reading.dark).toBe(false)
    expect(stripBlank(reading, true)).toBe(false)
  })

  test('a coloured bar counts by its brightness', () => {
    // A deep red app bar is dark; a bright one is not.
    expect(readStrip(strip(90, 10, 10), W, H).dark).toBe(true)
    expect(readStrip(strip(230, 60, 60), W, H).dark).toBe(false)
  })

  test('noise from the video and a few stray pixels still read as blank', () => {
    const data = strip(0)
    // Low noise everywhere, as compression leaves it.
    let seed = 7
    const rand = () => {
      seed = (seed * 1103515245 + 12345) & 0x7fffffff
      return seed / 0x7fffffff
    }
    for (let i = 0; i < W * H; i++) {
      const v = Math.round(rand() * 20)
      data.set([v, v, v, 255], i * 4)
    }
    // Ten bright specks.
    for (let k = 0; k < 10; k++) paint(data, Math.floor(rand() * W), Math.floor(rand() * H), 1, 1, 255)
    const reading = readStrip(data, W, H)
    expect(reading.ink).toBeGreaterThan(0)
    expect(stripBlank(reading, false)).toBe(true)
  })

  test('an empty read is not blank', () => {
    expect(stripBlank(readStrip(new Uint8ClampedArray(0), 0, 0), false)).toBe(false)
  })
})

describe('BlankStrip', () => {
  const blank: StripReading = { level: 0, dark: true, ink: 0 }
  const noisy: StripReading = { level: 0, dark: true, ink: 0.005 }
  const real: StripReading = { level: 0, dark: true, ink: 0.04 }
  const faint: StripReading = { level: 0, dark: true, ink: 0.012 }
  const light: StripReading = { level: 240, dark: false, ink: 0 }

  test('turns blank only after a few blank readings in a row', () => {
    const s = new BlankStrip()
    for (let i = 1; i < BLANK_AFTER; i++) expect(s.push(blank)).toBe(false)
    expect(s.push(blank)).toBe(true)
  })

  test('a real bar between blank readings starts the count again', () => {
    const s = new BlankStrip()
    s.push(blank)
    s.push(blank)
    s.push(real)
    s.push(blank)
    expect(s.blank).toBe(false)
  })

  test('once blank, a little noise keeps it blank', () => {
    const s = new BlankStrip()
    for (let i = 0; i < BLANK_AFTER; i++) s.push(blank)
    for (let i = 0; i < 5; i++) expect(s.push(noisy)).toBe(true)
  })

  test('noise alone does not start it', () => {
    const s = new BlankStrip()
    for (let i = 0; i < 6; i++) expect(s.push(noisy)).toBe(false)
  })

  test('a real bar coming back ends it at once', () => {
    const s = new BlankStrip()
    for (let i = 0; i < BLANK_AFTER; i++) s.push(blank)
    expect(s.push(real)).toBe(false)
    for (let i = 0; i < BLANK_AFTER; i++) s.push(blank)
    expect(s.push(light)).toBe(false)
  })

  test('faint ink ends it only when it stays', () => {
    const s = new BlankStrip()
    for (let i = 0; i < BLANK_AFTER; i++) s.push(blank)
    expect(s.push(faint)).toBe(true)
    expect(s.push(faint)).toBe(false)
  })

  test('reset starts over', () => {
    const s = new BlankStrip()
    for (let i = 0; i < BLANK_AFTER; i++) s.push(blank)
    s.reset()
    expect(s.blank).toBe(false)
    expect(s.push(blank)).toBe(false)
  })
})

describe('stripSample', () => {
  test('reads the top strip, shrunk to the sample width', () => {
    const { height, sample } = stripSample({ width: 864, height: 1920 })
    expect(height).toBe(65)
    expect(sample.width).toBe(SAMPLE_WIDTH)
    expect(sample.height).toBe(18)
  })

  test('a small frame is read as it is', () => {
    const { height, sample } = stripSample({ width: 200, height: 444 })
    expect(height).toBe(15)
    expect(sample).toEqual({ width: 200, height: 15 })
  })
})

describe('statusBarLayout', () => {
  const screen = { width: 400, height: 889 }

  test('a centred hole splits the bar round it', () => {
    const hole = punchHole(screen, false)
    const l = statusBarLayout(screen, hole)
    expect(l.height).toBe(30)
    expect(l.left.x).toBeGreaterThan(0)
    expect(l.left.x + l.left.width).toBeLessThan(hole.x)
    expect(l.right.x).toBeGreaterThan(hole.x + hole.width)
    expect(l.right.x + l.right.width).toBeLessThan(screen.width)
    // Level with the camera, and inside the bar.
    expect(l.mid).toBe(Math.round(hole.y + hole.height / 2))
    expect(l.mid + l.icon / 2).toBeLessThanOrEqual(l.height)
  })

  test('a hole on the left pushes the left side past it', () => {
    const hole = { x: 20, y: 12, width: 14, height: 14 }
    const l = statusBarLayout(screen, hole)
    expect(l.left.x).toBeGreaterThan(hole.x + hole.width)
    expect(l.right.x + l.right.width).toBe(screen.width - Math.round(400 * 0.062))
  })

  test('a hole on the right keeps the right side clear of it', () => {
    const hole = { x: 360, y: 12, width: 14, height: 14 }
    const l = statusBarLayout(screen, hole)
    expect(l.right.x + l.right.width).toBeLessThan(hole.x)
    expect(l.left.x).toBe(Math.round(400 * 0.062))
  })

  test('with no hole, or one below the bar, the sides meet in the middle', () => {
    const none = statusBarLayout(screen, null)
    const low = statusBarLayout(screen, { x: 193, y: 200, width: 14, height: 14 })
    expect(low).toEqual(none)
    expect(none.left.x + none.left.width).toBeLessThan(200)
    expect(none.right.x).toBeGreaterThan(200)
    expect(none.mid).toBe(15)
  })

  test('scales with the screen', () => {
    const small = statusBarLayout({ width: 200, height: 444 }, punchHole({ width: 200, height: 444 }, false))
    const big = statusBarLayout({ width: 600, height: 1333 }, punchHole({ width: 600, height: 1333 }, false))
    expect(big.height).toBeGreaterThan(small.height * 2.5)
    expect(big.font).toBeGreaterThan(small.font * 2)
    expect(big.icon).toBeGreaterThan(small.icon * 2)
  })
})

describe('statusTime', () => {
  test('24-hour has two digit hours', () => {
    expect(statusTime(new Date(2026, 11, 12, 9, 5), true)).toBe('09:05')
    expect(statusTime(new Date(2026, 11, 12, 21, 41), true)).toBe('21:41')
    expect(statusTime(new Date(2026, 11, 12, 0, 0), true)).toBe('00:00')
  })

  test('12-hour drops the zero and AM or PM', () => {
    expect(statusTime(new Date(2026, 11, 12, 9, 5), false)).toBe('9:05')
    expect(statusTime(new Date(2026, 11, 12, 21, 41), false)).toBe('9:41')
    expect(statusTime(new Date(2026, 11, 12, 0, 7), false)).toBe('12:07')
    expect(statusTime(new Date(2026, 11, 12, 12, 30), false)).toBe('12:30')
  })

  test('ticks at the next minute', () => {
    expect(untilNextMinute(new Date(2026, 11, 12, 9, 5, 45, 500))).toBe(14_500)
    expect(untilNextMinute(new Date(2026, 11, 12, 9, 5, 0, 0))).toBe(60_000)
  })
})

describe('batteryShown', () => {
  test('whole percent, kept to 0..100', () => {
    expect(batteryShown({ battery: 84.6, charging: false })).toEqual({ level: 85, charging: false, low: false })
    expect(batteryShown({ battery: 140, charging: true }).level).toBe(100)
    expect(batteryShown({ battery: -3, charging: false }).level).toBe(0)
    expect(batteryShown({ battery: Number.NaN, charging: false }).level).toBe(0)
  })

  test('low at 15% and under, unless charging', () => {
    expect(batteryShown({ battery: 15, charging: false }).low).toBe(true)
    expect(batteryShown({ battery: 16, charging: false }).low).toBe(false)
    expect(batteryShown({ battery: 5, charging: true }).low).toBe(false)
  })
})

describe('statusIcons', () => {
  test('in the phone order, only what is on', () => {
    expect(statusIcons({ dnd: true, ringer: 'vibrate' }, 'lan')).toEqual(['dnd', 'vibrate', 'wifi'])
    expect(statusIcons({ dnd: false, ringer: 'silent' }, null)).toEqual(['silent'])
    expect(statusIcons({ dnd: false, ringer: 'normal' }, 'usb')).toEqual([])
  })

  test('Wi-Fi only over the same Wi-Fi', () => {
    expect(statusIcons(null, 'lan')).toEqual(['wifi'])
    expect(statusIcons(null, 'tailscale')).toEqual([])
    expect(statusIcons(null, 'usb')).toEqual([])
  })
})

describe('notifApps', () => {
  const n = (pkg: string, silent = false) => ({ pkg, silent })

  test('one icon per app, newest first, no silent ones', () => {
    expect(notifApps([n('a'), n('b'), n('a'), n('c', true), n('d')])).toEqual({ pkgs: ['a', 'b', 'd'], more: false })
  })

  test('at most four, then a dot', () => {
    expect(notifApps(['a', 'b', 'c', 'd', 'e'].map((p) => n(p)))).toEqual({ pkgs: ['a', 'b', 'c', 'd'], more: true })
    expect(notifApps(['a', 'b', 'c', 'd'].map((p) => n(p)))).toEqual({ pkgs: ['a', 'b', 'c', 'd'], more: false })
  })

  test('fewer when there is less room', () => {
    expect(notifApps(['a', 'b', 'c'].map((p) => n(p)), 1)).toEqual({ pkgs: ['a'], more: true })
    expect(notifApps(['a'].map((p) => n(p)), 0)).toEqual({ pkgs: [], more: true })
    expect(notifApps([])).toEqual({ pkgs: [], more: false })
  })

  test('room beside the clock grows with the screen', () => {
    const at = (w: number) => {
      const screen = { width: w, height: Math.round(w * 2.22) }
      return appIconRoom(statusBarLayout(screen, punchHole(screen, false)), '12:34')
    }
    expect(at(400)).toBeGreaterThanOrEqual(2)
    expect(at(400)).toBeLessThanOrEqual(at(800))
  })
})
