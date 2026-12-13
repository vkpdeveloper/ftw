import { describe, expect, test } from 'bun:test'
import {
  antennaBands,
  bezelFor,
  centeredBounds,
  chromeExtra,
  chromeFor,
  DEFAULT_MIRROR_PREFS,
  deviceFor,
  deviceShape,
  CHIP,
  chromeLayout,
  continuousRadius,
  earpiece,
  fitScreen,
  frameLayout,
  FRAMED,
  KEY_REACH,
  MAX_SHARE,
  MIN_SCREEN_SHORT,
  MIN_SHARE,
  nearestSize,
  nextTurn,
  parseScreenSet,
  punchHole,
  NAV_GAP,
  NAV_PAD,
  readMirrorPrefs,
  lowLatencyNote,
  screenRadius,
  SCREEN_ONLY,
  SQUIRCLE,
  shotName,
  screenForShare,
  screenForSize,
  shareForScreen,
  sideKeys,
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

  test('screen only has no border and the same strips', () => {
    expect(chromeFor(false)).toEqual(SCREEN_ONLY)
    expect(SCREEN_ONLY.bezel).toBe(0)
    expect(chromeExtra(FRAMED)).toEqual(chromeExtra(SCREEN_ONLY))
    expect(deviceFor(phone, SCREEN_ONLY)).toEqual(phone)
  })

  test("the phone's border grows with the phone, in whole pixels", () => {
    const small = bezelFor({ width: 140, height: 311 }, FRAMED)
    const large = bezelFor({ width: 500, height: 1111 }, FRAMED)
    expect(small).toBeGreaterThanOrEqual(5)
    expect(large).toBeGreaterThan(small * 3)
    expect(Number.isInteger(small) && Number.isInteger(large)).toBe(true)
    // The border is the same all round, so a turned phone has the same one.
    expect(bezelFor({ width: 1111, height: 500 }, FRAMED)).toBe(large)
  })

  test('the window keeps the phone shape, border and all', () => {
    for (const size of ['small', 'medium', 'large'] as MirrorSize[]) {
      const screen = screenForSize(size, phone, desk, FRAMED)
      const device = deviceFor(screen, FRAMED)
      const shape = deviceShape(phone, FRAMED)
      expect(device.width / device.height).toBeCloseTo(shape.width / shape.height, 2)
    }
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

  test('any window gives a screen whose phone fills it on one side and fits on both', () => {
    for (const shown of [phone, { width: 1280, height: 576 }]) {
      for (let w = 200; w <= 1400; w += 97) {
        for (let h = 260; h <= 1400; h += 113) {
          const window = { width: w, height: h }
          const screen = fitScreen(window, shown, FRAMED)
          const used = windowFor(screen, FRAMED)
          expect(used.width).toBeLessThanOrEqual(w)
          expect(used.height).toBeLessThanOrEqual(h)
          expect(Math.min(w - used.width, h - used.height)).toBeLessThanOrEqual(3)
        }
      }
    }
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

describe('the phone in the window', () => {
  const window = { width: 320, height: 640 }

  test('the phone sits between the strips with its screen inside its border', () => {
    const layout = frameLayout(window, phone, FRAMED)
    const { device, screen, bezel } = layout
    expect(device.x).toBeGreaterThanOrEqual(FRAMED.side - 1)
    expect(device.x + device.width).toBeLessThanOrEqual(window.width - FRAMED.side + 1)
    expect(device.y).toBeGreaterThanOrEqual(FRAMED.top)
    expect(device.y + device.height).toBeLessThanOrEqual(window.height - FRAMED.bottom)
    expect(screen.x).toBe(bezel)
    expect(screen.y).toBe(bezel)
    expect(screen.width + 2 * bezel).toBe(device.width)
    expect(screen.height + 2 * bezel).toBe(device.height)
    expect(screen.width / screen.height).toBeCloseTo(phone.width / phone.height, 2)
    // Whole pixels, so the picture is sharp and clicks land where they look.
    for (const v of [device.x, device.y, screen.x, screen.y, screen.width, screen.height]) expect(Number.isInteger(v)).toBe(true)
    expect(layout.rail).toBeGreaterThan(0)
    expect(layout.rail).toBeLessThan(bezel)
    expect(layout.landscape).toBe(false)
  })

  test('screen only puts the screen where the phone was, with no border', () => {
    const layout = frameLayout(window, phone, SCREEN_ONLY)
    expect(layout.bezel).toBe(0)
    expect(layout.rail).toBe(0)
    expect(layout.screen).toEqual({ x: 0, y: 0, width: layout.device.width, height: layout.device.height })
    expect(sideKeys(layout.device, layout.bezel, false)).toEqual([])
  })

  test('upright, the keys stand out of the right edge: volume up, volume down, then lock', () => {
    const { device, bezel, rail } = frameLayout(window, phone, FRAMED)
    const keys = sideKeys(device, bezel, false)
    expect(keys.map((k) => k.action)).toEqual(['volume_up', 'volume_down', 'lock'])
    for (const k of keys) {
      expect(k.side).toBe('right')
      expect(k.rect.x + k.rect.width).toBe(device.width + k.out)
      // Only the rail holds the key; it never covers the glass or the screen.
      expect(device.width - k.rect.x).toBeLessThanOrEqual(rail)
      // Room for it, and for clicking it, in the strip beside the phone.
      expect(k.out).toBeLessThan(FRAMED.side)
      expect(k.hit.x).toBe(k.rect.x)
      expect(k.hit.y).toBe(k.rect.y)
      expect(k.hit.height).toBe(k.rect.height)
      expect(k.hit.x + k.hit.width).toBe(k.rect.x + k.rect.width + KEY_REACH)
      expect(k.hit.x + k.hit.width - device.width).toBeLessThanOrEqual(FRAMED.side)
    }
    for (let i = 1; i < keys.length; i++) expect(keys[i].rect.y).toBeGreaterThanOrEqual(keys[i - 1].rect.y + keys[i - 1].rect.height)
    // The rocker's halves meet; power stands apart.
    expect(keys[1].rect.y - (keys[0].rect.y + keys[0].rect.height)).toBeLessThanOrEqual(1)
    expect(keys[2].rect.y - (keys[1].rect.y + keys[1].rect.height)).toBeGreaterThan(10)
  })

  test('turned to landscape, the keys go to the top edge with the phone, volume up first', () => {
    const shown = { width: 1280, height: 576 }
    const layout = frameLayout({ width: 640, height: 400 }, shown, FRAMED)
    expect(layout.landscape).toBe(true)
    const keys = sideKeys(layout.device, layout.bezel, true)
    expect(keys.map((k) => k.action)).toEqual(['volume_up', 'volume_down', 'lock'])
    for (const k of keys) {
      expect(k.side).toBe('top')
      expect(k.rect.y).toBe(-k.out)
      expect(k.rect.y + k.rect.height).toBeLessThanOrEqual(layout.rail)
      expect(k.out).toBeLessThan(FRAMED.top / 3)
      expect(k.hit.y).toBe(k.rect.y - KEY_REACH)
      expect(k.hit.y + k.hit.height).toBe(k.rect.y + k.rect.height)
      expect(k.hit.x).toBe(k.rect.x)
      expect(k.hit.width).toBe(k.rect.width)
    }
    for (let i = 1; i < keys.length; i++) expect(keys[i].rect.x).toBeGreaterThan(keys[i - 1].rect.x)
    // The same spot along the phone as upright, from the phone's top, which is now on the left.
    const upright = frameLayout({ width: 400, height: 640 }, phone, FRAMED)
    const share = (r: number, along: number) => r / along
    expect(share(keys[2].rect.x, layout.device.width)).toBeCloseTo(share(sideKeys(upright.device, upright.bezel, false)[2].rect.y, upright.device.height), 2)
  })

  test('keys grow with the phone and stay crisp at every size', () => {
    let last = 0
    for (const size of ['small', 'medium', 'large'] as MirrorSize[]) {
      const screen = screenForSize(size, phone, desk, FRAMED)
      const device = deviceFor(screen, FRAMED)
      const keys = sideKeys(device, bezelFor(screen, FRAMED), false)
      expect(keys[0].rect.height).toBeGreaterThan(last)
      last = keys[0].rect.height
      for (const k of keys) for (const v of [k.rect.x, k.rect.y, k.rect.width, k.rect.height]) expect(Number.isInteger(v)).toBe(true)
    }
  })

  test('antenna bands cross the rail near the ends of the long sides', () => {
    const { device, rail } = frameLayout(window, phone, FRAMED)
    const bands = antennaBands(device, rail, false)
    expect(bands).toHaveLength(4)
    for (const b of bands) {
      expect(b.width).toBe(rail)
      expect(b.x === 0 || b.x + b.width === device.width).toBe(true)
    }
    const turned = antennaBands({ width: device.height, height: device.width }, rail, true)
    for (const b of turned) expect(b.y === 0 || b.y + b.height === device.width).toBe(true)
  })

  test('the camera and the earpiece sit at the top upright and on the left turned', () => {
    const { device, screen, bezel, rail } = frameLayout(window, phone, FRAMED)
    const hole = punchHole(screen, false)
    expect(Math.abs(hole.x + hole.width / 2 - screen.width / 2)).toBeLessThanOrEqual(1)
    expect(hole.y).toBeLessThan(screen.height * 0.05)
    const slit = earpiece(device, bezel, rail, false)
    expect(slit).not.toBeNull()
    if (!slit) return
    expect(slit.y).toBeGreaterThanOrEqual(rail)
    expect(slit.y + slit.height).toBeLessThanOrEqual(bezel)
    expect(Math.abs(slit.x + slit.width / 2 - device.width / 2)).toBeLessThanOrEqual(1)
    const turnedScreen = { width: screen.height, height: screen.width }
    const turnedHole = punchHole(turnedScreen, true)
    expect(turnedHole.x).toBeLessThan(turnedScreen.width * 0.05)
    expect(Math.abs(turnedHole.y + turnedHole.height / 2 - turnedScreen.height / 2)).toBeLessThanOrEqual(1)
    const turnedSlit = earpiece({ width: device.height, height: device.width }, bezel, rail, true)
    expect(turnedSlit?.x).toBeGreaterThanOrEqual(rail)
    expect(earpiece(device, 0, 0, false)).toBeNull()
  })

  test('the border is thin and even, and the rail is the thinner part of it', () => {
    for (const size of ['small', 'medium', 'large'] as MirrorSize[]) {
      const screen = screenForSize(size, phone, desk, FRAMED)
      const layout = frameLayout(windowFor(screen, FRAMED), phone, FRAMED)
      // A current phone's border is a few per cent of its width.
      expect(layout.bezel / layout.screen.width).toBeLessThan(0.045)
      expect(layout.rail).toBeLessThan(layout.bezel / 2)
      expect(layout.rail).toBeGreaterThanOrEqual(2)
    }
  })

  test('keys and antenna bands are quiet: a few pixels proud, a hairline across', () => {
    const { device, bezel, rail } = frameLayout({ width: 400, height: 860 }, phone, FRAMED)
    for (const k of sideKeys(device, bezel, false)) expect(k.out).toBeLessThanOrEqual(4)
    for (const b of antennaBands(device, rail, false)) expect(b.height).toBeLessThanOrEqual(1.5)
  })
})

describe('continuous corners', () => {
  test('a continuous corner cuts as deep as the round one it stands for', () => {
    const round = 20
    const r = continuousRadius(round)
    const n = 2 ** SQUIRCLE
    // Along the diagonal from the corner, to where each curve crosses it.
    const roundDepth = round * (1 - Math.SQRT1_2) * Math.SQRT2
    const continuousDepth = r * (1 - 0.5 ** (1 / n)) * Math.SQRT2
    expect(continuousDepth).toBeCloseTo(roundDepth, 9)
    expect(r / round).toBeCloseTo(1.84, 2)
  })

  test('a round corner is its own continuous radius', () => {
    expect(continuousRadius(12, 1)).toBeCloseTo(12, 9)
  })

  test("the phone's corner is the screen's and the border, so the border stays even round it", () => {
    const layout = frameLayout({ width: 320, height: 680 }, phone, FRAMED)
    expect(layout.radius).toBe(screenRadius(layout.screen))
    // Scaling both by the same factor keeps the gap between them the border's width along the diagonal too.
    const k = continuousRadius(1)
    const outer = continuousRadius(layout.radius + layout.bezel)
    const inner = continuousRadius(layout.radius)
    expect(outer - inner).toBeCloseTo(k * layout.bezel, 9)
  })
})

describe("the window's own controls", () => {
  const window = { width: 320, height: 680 }
  const layout = frameLayout(window, phone, FRAMED)

  test('close sits where the system puts it, options at the other end, both over the phone', () => {
    const mac = chromeLayout(window, layout, FRAMED, true)
    const other = chromeLayout(window, layout, FRAMED, false)
    expect(mac.close.x).toBe(layout.device.x)
    expect(mac.options.x + CHIP).toBe(layout.device.x + layout.device.width)
    expect(other.close).toEqual(mac.options)
    expect(other.options).toEqual(mac.close)
    for (const r of [mac.close, mac.options, mac.title]) {
      expect(r.y).toBeGreaterThanOrEqual(0)
      expect(r.y + r.height).toBeLessThanOrEqual(layout.device.y)
    }
  })

  test('the name sits between close and options without touching them', () => {
    const ui = chromeLayout(window, layout, FRAMED, true)
    expect(ui.title.x).toBeGreaterThan(ui.close.x + ui.close.width)
    expect(ui.title.x + ui.title.width).toBeLessThan(ui.options.x)
    expect(Math.abs(ui.title.x + ui.title.width / 2 - (layout.device.x + layout.device.width / 2))).toBeLessThanOrEqual(1)
  })

  test('the phone buttons sit centred under the phone, inside the window', () => {
    const ui = chromeLayout(window, layout, FRAMED, true, 5)
    expect(ui.nav.width).toBe(5 * ui.navButton + 4 * NAV_GAP + 2 * NAV_PAD)
    expect(ui.nav.y).toBeGreaterThan(layout.device.y + layout.device.height)
    expect(ui.nav.y + ui.nav.height).toBeLessThanOrEqual(window.height)
    expect(Math.abs(ui.nav.x + ui.nav.width / 2 - window.width / 2)).toBeLessThanOrEqual(1)
    // A narrow window still fits the bar.
    const narrow = { width: 170, height: 420 }
    const small = chromeLayout(narrow, frameLayout(narrow, phone, FRAMED), FRAMED, false, 5)
    expect(small.nav.x).toBeGreaterThanOrEqual(0)
    expect(small.nav.x + small.nav.width).toBeLessThanOrEqual(narrow.width)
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
    expect(
      readMirrorPrefs({ onTop: true, allDesktops: false, size: 'large', share: 0.4, framed: false, awake: false, sound: false, soundLevel: 0.5, mutePhone: false, delay: true, lowLatency: true, frameRate60: true, threadBoost: false, thermal: true, protectionHint: false }),
    ).toEqual({
      onTop: true,
      allDesktops: false,
      size: 'large',
      share: SIZE_SHARE.large,
      framed: false,
      awake: false,
      sound: false,
      soundLevel: 0.5,
      mutePhone: false,
      delay: true,
      lowLatency: true,
      frameRate60: true,
      threadBoost: false,
      thermal: true,
      protectionHint: false,
    })
  })

  test('the window is on every desktop until turned off', () => {
    expect(DEFAULT_MIRROR_PREFS.allDesktops).toBe(true)
    expect(readMirrorPrefs({}).allDesktops).toBe(true)
    expect(readMirrorPrefs({ allDesktops: false }).allDesktops).toBe(false)
    expect(readMirrorPrefs({ allDesktops: 'no' }).allDesktops).toBe(true)
  })

  test('the screen share protections note shows until turned off', () => {
    expect(readMirrorPrefs({}).protectionHint).toBe(true)
    expect(readMirrorPrefs({ protectionHint: false }).protectionHint).toBe(false)
    expect(readMirrorPrefs({ protectionHint: 'no' }).protectionHint).toBe(true)
  })

  test('the phone sound is on at full level until chosen, and its level stays within 0..1', () => {
    expect(readMirrorPrefs({ onTop: true })).toMatchObject({ sound: true, soundLevel: 1 })
    expect(readMirrorPrefs({ soundLevel: 3 }).soundLevel).toBe(1)
    expect(readMirrorPrefs({ soundLevel: -1 }).soundLevel).toBe(0)
    expect(readMirrorPrefs({ sound: 'no', soundLevel: 'loud' })).toMatchObject({ sound: true, soundLevel: 1 })
  })

  test('the phone goes quiet while its sound plays here until turned off', () => {
    expect(DEFAULT_MIRROR_PREFS.mutePhone).toBe(true)
    expect(readMirrorPrefs({}).mutePhone).toBe(true)
    expect(readMirrorPrefs({ mutePhone: false }).mutePhone).toBe(false)
    expect(readMirrorPrefs({ mutePhone: 'no' }).mutePhone).toBe(true)
  })

  test('the low-latency encoder test is off unless chosen', () => {
    expect(DEFAULT_MIRROR_PREFS.lowLatency).toBe(false)
    expect(readMirrorPrefs({ awake: false }).lowLatency).toBe(false)
    expect(readMirrorPrefs({ lowLatency: 'yes' }).lowLatency).toBe(false)
  })

  test('a custom share is kept within limits; broken values fall back', () => {
    expect(readMirrorPrefs({ size: 'custom', share: 5 }).share).toBe(MAX_SHARE)
    expect(readMirrorPrefs({ size: 'custom', share: 'big' }).share).toBe(DEFAULT_MIRROR_PREFS.share)
    expect(readMirrorPrefs({ size: 'huge', onTop: 'yes', delay: 'on' })).toEqual(DEFAULT_MIRROR_PREFS)
  })

  test('the delay readout is off until chosen', () => {
    expect(DEFAULT_MIRROR_PREFS.delay).toBe(false)
  })
})

describe('low-latency encoder test', () => {
  test('nothing to say when it was not asked for', () => {
    expect(lowLatencyNote(false, { stream: 2 })).toBeNull()
    expect(lowLatencyNote(false, { lowLatency: false })).toBeNull()
  })

  test('nothing to say when the phone runs it', () => {
    expect(lowLatencyNote(true, { stream: 2, lowLatency: true })).toBeNull()
  })

  test('an older phone, which leaves it out of the reply, is told apart from an encoder that turned it down', () => {
    expect(lowLatencyNote(true, { stream: 2 })).toContain('Update the app')
    expect(lowLatencyNote(true, null)).toContain('Update the app')
    expect(lowLatencyNote(true, { lowLatency: false })).toContain('usual ones')
  })
})

describe('screenshots', () => {
  test('a screenshot is named by its time, with no characters a file name cannot hold', () => {
    const name = shotName(new Date(2026, 11, 2, 9, 5, 7))
    expect(name).toBe('Phone screen 2026-12-02 at 09.05.07.png')
    expect(name).not.toMatch(/[\\/:*?"<>|]/)
  })
})
