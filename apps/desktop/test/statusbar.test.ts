import { describe, expect, test } from 'bun:test'
import { punchHole } from '../src/shared/mirrorframe'
import { FEATURES } from '../src/shared/protocol'
import {
  appIconRoom,
  BLANK_AFTER,
  barBattery,
  barClock,
  barIcons,
  barLook,
  batteryShown,
  BlankStrip,
  clockText,
  DARK_LOOK,
  EarlyBars,
  inkFor,
  luminance,
  MAX_BAR_SHARE,
  nextLook,
  notifApps,
  parsePhoneBar,
  phoneApps,
  phoneHourMinute,
  readStrip,
  readTop,
  SAMPLE_WIDTH,
  sameLook,
  signalLevel,
  STATUS_BAR_SHARE,
  statusBarLayout,
  statusIcons,
  statusTime,
  stripBlank,
  stripSample,
  TOP_SHARE,
  topSample,
  untilNextMinute,
  wedgePath,
  type PhoneBar,
  type Rgb,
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

// ---- the bar's colour ----------------------------------------------------------

/** The top of a picture, [rows] rows of [W]: a black strip of [strip] rows, then [below] for each pixel under it. */
function top(rows: number, strip: number, below: (x: number, y: number) => Rgb): Uint8ClampedArray {
  const data = new Uint8ClampedArray(W * rows * 4)
  for (let y = 0; y < rows; y++) {
    for (let x = 0; x < W; x++) data.set(y < strip ? [0, 0, 0, 255] : [...below(x, y), 255], (y * W + x) * 4)
  }
  return data
}

describe('topSample', () => {
  test('reads deeper than the strip, at the same scale', () => {
    const t = topSample({ width: 864, height: 1920 })
    expect(t.height).toBe(Math.round(864 * TOP_SHARE))
    expect(t.sample.width).toBe(SAMPLE_WIDTH)
    expect(t.sample.height).toBe(38)
    expect(t.stripRows).toBe(stripSample({ width: 864, height: 1920 }).sample.height)
    expect(t.stripRows).toBeLessThan(t.sample.height)
  })
})

describe('readTop and barLook', () => {
  const ROWS = 38
  const STRIP = 18

  test('a white app bar under the strip: the bar goes white with dark ink, as tall as the strip', () => {
    const read = readTop(top(ROWS, 20, () => [255, 255, 255]), W, ROWS, STRIP)
    expect(read.uniform).toBe(true)
    expect(read.color).toEqual([255, 255, 255])
    expect(read.edge).toBeCloseTo(20 / ROWS, 5)
    const look = barLook(read)
    expect(look).toMatchObject({ background: 'rgb(255, 255, 255)', ink: 'dark', scrim: false })
    expect(look.share).toBeCloseTo((20 / ROWS) * TOP_SHARE, 3)
  })

  test('a coloured app bar keeps its colour, and the ink follows its brightness', () => {
    const blue = barLook(readTop(top(ROWS, STRIP, () => [25, 103, 210]), W, ROWS, STRIP))
    expect(blue).toMatchObject({ background: 'rgb(25, 103, 210)', ink: 'light', scrim: false })
    const yellow = barLook(readTop(top(ROWS, STRIP, () => [255, 235, 59]), W, ROWS, STRIP))
    expect(yellow).toMatchObject({ background: 'rgb(255, 235, 59)', ink: 'dark' })
  })

  test('text on the app bar does not change its colour', () => {
    const read = readTop(
      top(ROWS, STRIP, (x, y) => (y > 24 && y < 30 && x > 20 && x < 60 ? [30, 30, 30] : [240, 240, 240])),
      W,
      ROWS,
      STRIP,
    )
    expect(read.color).toEqual([240, 240, 240])
    expect(read.uniform).toBe(true)
  })

  test('a picture under the strip gets a dark scrim with light ink', () => {
    let seed = 3
    const rand = () => {
      seed = (seed * 1103515245 + 12345) & 0x7fffffff
      return Math.floor((seed / 0x7fffffff) * 255)
    }
    const read = readTop(top(ROWS, STRIP, () => [rand(), rand(), rand()]), W, ROWS, STRIP)
    expect(read.uniform).toBe(false)
    const look = barLook(read)
    expect(look.scrim).toBe(true)
    expect(look.ink).toBe('light')
  })

  test('a dark app with no edge stays black, at the usual height', () => {
    const read = readTop(top(ROWS, ROWS, () => [0, 0, 0]), W, ROWS, STRIP)
    expect(read.edge).toBeNull()
    expect(barLook(read)).toEqual(DARK_LOOK)
  })

  test('video noise in the black does not read as an edge', () => {
    const read = readTop(top(ROWS, STRIP, (x, y) => [(x * 7 + y) % 9, (x * 3) % 7, 4]), W, ROWS, STRIP)
    expect(read.edge).toBeNull()
  })

  test('an edge far down is the app, not the bar: the bar keeps the strip colour and height', () => {
    const read = readTop(top(ROWS, 35, () => [250, 250, 250]), W, ROWS, STRIP)
    expect((read.edge ?? 0) * TOP_SHARE).toBeGreaterThan(MAX_BAR_SHARE)
    expect(barLook(read)).toMatchObject({ background: 'rgb(0, 0, 0)', ink: 'light', share: STATUS_BAR_SHARE })
  })

  test('an empty read is a plain dark bar', () => {
    expect(barLook(readTop(new Uint8ClampedArray(0), 0, 0, 0))).toEqual(DARK_LOOK)
  })

  test('looks that differ only by a hair count as the same', () => {
    expect(sameLook(DARK_LOOK, { ...DARK_LOOK, share: DARK_LOOK.share + 0.001 })).toBe(true)
    expect(sameLook(DARK_LOOK, { ...DARK_LOOK, ink: 'dark' })).toBe(false)
  })
  test('a new reading is set only when it differs from the look the bar has now', () => {
    const white = barLook(readTop(top(ROWS, 20, () => [255, 255, 255]), W, ROWS, STRIP))
    const black = readTop(top(ROWS, ROWS, () => [0, 0, 0]), W, ROWS, STRIP)
    // The bar is white and the app turns black: the dark look is set.
    expect(nextLook(white, black)).toEqual(DARK_LOOK)
    // Against a fresh default instead, the same reading looks unchanged and the white bar would stay.
    expect(nextLook(DARK_LOOK, black)).toBeNull()
    expect(nextLook(white, readTop(top(ROWS, 20, () => [255, 255, 255]), W, ROWS, STRIP))).toBeNull()
  })
})

describe('inkFor', () => {
  test('dark ink on light colours, light ink on dark ones', () => {
    expect(inkFor([255, 255, 255])).toBe('dark')
    expect(inkFor([245, 245, 245])).toBe('dark')
    expect(inkFor([0, 0, 0])).toBe('light')
    expect(inkFor([33, 150, 243])).toBe('light')
    expect(luminance([255, 255, 255])).toBeCloseTo(1, 5)
    expect(luminance([0, 0, 0])).toBe(0)
  })

  test('near the turn, the ink stays as it was', () => {
    // About 0.5 luminance.
    const mid: Rgb = [188, 188, 188]
    expect(luminance(mid)).toBeGreaterThan(0.44)
    expect(luminance(mid)).toBeLessThan(0.56)
    expect(inkFor(mid, 'light')).toBe('light')
    expect(inkFor(mid, 'dark')).toBe('dark')
  })
})

describe('the phone status bar message', () => {
  test('both sides list mirror.statusBar', () => {
    expect(FEATURES).toContain('mirror.statusBar')
  })

  test('keeps known fields of the right type and drops the rest', () => {
    const bar = parsePhoneBar({
      h24: true,
      zone: 'Asia/Kolkata',
      offset: 330,
      battery: 87.4,
      charging: 'yes',
      ringer: 'vibrate',
      wifi: true,
      wifiLevel: 7,
      cell: -2,
      cellType: '5G',
      data: false,
      apps: ['com.whatsapp', 42, 'bad pkg!'],
      icons: { 'com.whatsapp': 'iVBORw0KGgo=', 'x y': 'abc', 'com.b': '<svg>' },
      extra: 1,
    })
    expect(bar).toEqual({
      h24: true,
      zone: 'Asia/Kolkata',
      offset: 330,
      battery: 87,
      ringer: 'vibrate',
      wifi: true,
      wifiLevel: 4,
      cell: 0,
      cellType: '5G',
      data: false,
      apps: ['com.whatsapp'],
      icons: { 'com.whatsapp': 'iVBORw0KGgo=' },
    })
    expect(parsePhoneBar(null)).toBeNull()
    expect(parsePhoneBar('x')).toBeNull()
  })

  test('icons sent before are kept, as each comes once', () => {
    const first = parsePhoneBar({ apps: ['a.b'], icons: { 'a.b': 'AAAA' } })
    const second = parsePhoneBar({ apps: ['c.d', 'a.b'], icons: { 'c.d': 'BBBB' } }, first)
    expect(second?.icons).toEqual({ 'c.d': 'BBBB', 'a.b': 'AAAA' })
    expect(phoneApps(second as PhoneBar)).toEqual({ pkgs: ['c.d', 'a.b'], more: false })
  })

  test('every icon is kept for the whole share, however many apps sent one', () => {
    let bar: PhoneBar | null = null
    for (let i = 0; i < 60; i++) bar = parsePhoneBar({ apps: [`app.n${i}`], icons: { [`app.n${i}`]: 'AAAA' } }, bar)
    expect(Object.keys(bar?.icons ?? {})).toHaveLength(60)
    // The first app's icon came once, long ago, and still shows when it posts again.
    const again = parsePhoneBar({ apps: ['app.n0'] }, bar)
    expect(phoneApps(again as PhoneBar)).toEqual({ pkgs: ['app.n0'], more: false })
  })

  test('only apps whose icon came, as many as fit', () => {
    const bar: PhoneBar = { apps: ['a', 'b', 'c'], icons: { a: 'A', c: 'C' } }
    expect(phoneApps(bar)).toEqual({ pkgs: ['a', 'c'], more: false })
    expect(phoneApps(bar, 1)).toEqual({ pkgs: ['a'], more: true })
  })

  test('signal levels are whole numbers 0..4', () => {
    expect(signalLevel(2.6)).toBe(3)
    expect(signalLevel(9)).toBe(4)
    expect(signalLevel(-1)).toBe(0)
    expect(signalLevel('3')).toBeNull()
    expect(signalLevel(Number.NaN)).toBeNull()
  })
})

describe('the phone clock', () => {
  // 03:41 UTC is 09:11 in India.
  const at = new Date(Date.UTC(2026, 11, 12, 3, 41, 20))

  test('the phone time in its zone, in its format', () => {
    expect(phoneHourMinute(at, 'Asia/Kolkata')).toEqual({ h: 9, m: 11 })
    expect(barClock(at, { h24: true, zone: 'Asia/Kolkata' }, false)).toBe('09:11')
    expect(barClock(at, { h24: false, zone: 'Asia/Kolkata' }, true)).toBe('9:11')
    expect(barClock(new Date(Date.UTC(2026, 11, 12, 15, 5)), { h24: false, zone: 'Asia/Kolkata' }, true)).toBe('8:35')
  })

  test('an unknown zone falls back to the offset', () => {
    expect(phoneHourMinute(at, 'Nowhere/Atlantis', 330)).toEqual({ h: 9, m: 11 })
    expect(phoneHourMinute(at, undefined, -300)).toEqual({ h: 22, m: 41 })
  })

  test('with nothing from the phone, the computer clock in its format', () => {
    expect(barClock(at, null, true)).toBe(statusTime(at, true))
    expect(barClock(at, {}, false)).toBe(statusTime(at, false))
  })

  test('the clock text', () => {
    expect(clockText(0, 5, false)).toBe('12:05')
    expect(clockText(13, 0, true)).toBe('13:00')
  })
})

describe('barIcons', () => {
  test('in Android order: alarm, Bluetooth, VPN, Do not disturb, ringer, Wi-Fi, mobile', () => {
    const bar: PhoneBar = { alarm: true, bluetooth: true, btConnected: true, vpn: true, dnd: true, ringer: 'silent', wifi: true, wifiLevel: 2, cell: 3, cellType: 'LTE', data: false }
    expect(barIcons(bar, null, null)).toEqual([
      { kind: 'alarm' },
      { kind: 'bluetooth', connected: true },
      { kind: 'vpn' },
      { kind: 'dnd' },
      { kind: 'silent' },
      { kind: 'wifi', level: 2 },
      { kind: 'cell', level: 3, noSim: false },
    ])
  })

  test('the network name shows only while mobile data is in use', () => {
    expect(barIcons({ cell: 4, cellType: '5G', data: true }, null, null)).toEqual([{ kind: 'cell', level: 4, noSim: false, label: '5G' }])
  })

  test('airplane mode takes the place of the signal; no SIM shows a crossed one', () => {
    expect(barIcons({ airplane: true, cell: 3, wifi: true }, null, null).map((i) => i.kind)).toEqual(['wifi', 'airplane'])
    expect(barIcons({ noSim: true }, null, null)).toEqual([{ kind: 'cell', level: 0, noSim: true }])
  })

  test('Do not disturb and the ringer from device.status when the phone bar leaves them out', () => {
    expect(barIcons({}, { dnd: true, ringer: 'vibrate' }, 'lan').map((i) => i.kind)).toEqual(['dnd', 'vibrate'])
  })

  test('without the phone bar, as before', () => {
    expect(barIcons(null, { dnd: true, ringer: 'vibrate' }, 'lan')).toEqual([{ kind: 'dnd' }, { kind: 'vibrate' }, { kind: 'wifi', level: 4 }])
    expect(barIcons(null, null, 'usb')).toEqual([])
  })

  test('the battery from the phone bar first, else device.status', () => {
    expect(barBattery({ battery: 42, charging: true }, { battery: 90, charging: false })).toEqual({ level: 42, charging: true, low: false })
    expect(barBattery({}, { battery: 10, charging: false })).toEqual({ level: 10, charging: false, low: true })
    expect(barBattery(null, null)).toBeNull()
  })
})

describe('glyphs', () => {
  test('the Wi-Fi wedge opens upward from its point', () => {
    expect(wedgePath(12, 20, 0)).toBe('')
    const d = wedgePath(12, 20, 10)
    expect(d.startsWith('M12 20L4.93 12.93A10 10 0 0 1 19.07 12.93Z')).toBe(true)
  })

  test('a taller strip makes a taller bar', () => {
    const screen = { width: 400, height: 889 }
    expect(statusBarLayout(screen, null, 0.1).height).toBe(40)
    expect(statusBarLayout(screen, null).height).toBe(30)
  })
})

describe('EarlyBars', () => {
  test('a bar that comes before the share is taken shows once it is, icons and all', () => {
    const early = new EarlyBars<string>()
    early.wait('phone')
    expect(early.keep('phone', { battery: 50, apps: ['a.b'], icons: { 'a.b': 'AAAA' } })).toBe(true)
    expect(early.keep('phone', { battery: 51, apps: ['c.d', 'a.b'], icons: { 'c.d': 'BBBB' } })).toBe(true)
    const bar = early.take('phone')
    expect(bar?.battery).toBe(51)
    expect(bar?.icons).toEqual({ 'c.d': 'BBBB', 'a.b': 'AAAA' })
    // Taken once only.
    expect(early.take('phone')).toBeNull()
    early.done('phone')
    expect(early.keep('phone', { battery: 52 })).toBe(false)
  })

  test('bars from a session with no share request waiting are not kept', () => {
    const early = new EarlyBars<string>()
    expect(early.keep('other', { battery: 50 })).toBe(false)
    early.wait('phone')
    expect(early.keep('other', { battery: 50 })).toBe(false)
    expect(early.take('other')).toBeNull()
    expect(early.take('phone')).toBeNull()
  })

  test('a share that fails drops what came early', () => {
    const early = new EarlyBars<string>()
    early.wait('phone')
    early.keep('phone', { battery: 50, icons: { 'a.b': 'AAAA' } })
    early.done('phone')
    expect(early.take('phone')).toBeNull()
    // A later request starts clean.
    early.wait('phone')
    expect(early.take('phone')).toBeNull()
  })

  test('each session keeps its own, so one share never gets another phone\'s bar', () => {
    const early = new EarlyBars<string>()
    early.wait('a')
    early.wait('b')
    early.keep('a', { battery: 10 })
    early.keep('b', { battery: 90 })
    expect(early.take('a')?.battery).toBe(10)
    early.done('a')
    expect(early.take('b')?.battery).toBe(90)
  })

  test('a bar is kept while any of two requests to one session still waits', () => {
    const early = new EarlyBars<string>()
    early.wait('phone')
    early.wait('phone')
    early.keep('phone', { battery: 40 })
    early.done('phone')
    expect(early.take('phone')?.battery).toBe(40)
  })

  test('a message that is not an object keeps what came before', () => {
    const early = new EarlyBars<string>()
    early.wait('phone')
    early.keep('phone', { battery: 40 })
    early.keep('phone', 'junk')
    expect(early.take('phone')?.battery).toBe(40)
  })
})
