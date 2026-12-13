// The phone screen window: its frame around the mirrored screen, its sizes,
// how it turns, and how sharp a stream it asks the phone for. Pure, so main
// (which sizes the window) and the page (which draws the frame) agree, and
// tests can run it.

import type { ControlNav } from './protocol'

export interface Size {
  width: number
  height: number
}

export interface Rect extends Size {
  x: number
  y: number
}

export type MirrorSize = 'small' | 'medium' | 'large'
export type Turn = 0 | 90 | 180 | 270

export const MIRROR_SIZES: readonly MirrorSize[] = ['small', 'medium', 'large']

/** How much of the work area's height the window takes at each size, held upright. */
export const SIZE_SHARE: Record<MirrorSize, number> = { small: 0.46, medium: 0.68, large: 0.88 }

/** The smallest and largest share a window resized by hand is kept to. */
export const MIN_SHARE = 0.3
export const MAX_SHARE = 0.96

/**
 * Room around the phone, in CSS px. [side] leaves the shadow and the side keys
 * room on the left and right, [top] holds close, the control pill and the
 * menu, [bottom] the phone buttons and the shadow. [bezel] is the phone's own
 * border round the screen, the metal rail and the black glass, as a share of
 * the screen's short side, so the phone keeps its looks at every size; 0
 * shows the screen alone.
 */
export interface Chrome {
  side: number
  top: number
  bottom: number
  bezel: number
}

export const FRAMED: Chrome = { side: 22, top: 46, bottom: 54, bezel: 0.034 }
export const SCREEN_ONLY: Chrome = { side: 22, top: 46, bottom: 54, bezel: 0 }

/** Never smaller than this on its short side, so the phone stays usable. */
export const MIN_SCREEN_SHORT = 140

/** Kept between the window and the edges of the work area. */
export const AREA_MARGIN = 12

export const chromeFor = (framed: boolean): Chrome => (framed ? FRAMED : SCREEN_ONLY)

/** The strips round the phone, width and height together; they keep no aspect ratio. */
export function chromeExtra(chrome: Chrome): Size {
  return { width: 2 * chrome.side, height: chrome.top + chrome.bottom }
}

/** The phone's border round a screen of [screen], in whole CSS px, so the screen sits on whole pixels. */
export function bezelFor(screen: Size, chrome: Chrome): number {
  return Math.round(chrome.bezel * Math.max(0, Math.min(screen.width, screen.height)))
}

/** The phone around a screen of [screen]: the screen and its border. */
export function deviceFor(screen: Size, chrome: Chrome): Size {
  const bezel = bezelFor(screen, chrome)
  return { width: screen.width + 2 * bezel, height: screen.height + 2 * bezel }
}

/** The phone's shape for a screen of [shown]'s shape, for the window's aspect ratio once [chromeExtra] is taken off. */
export function deviceShape(shown: Size, chrome: Chrome): Size {
  const border = 2 * chrome.bezel * Math.min(shown.width, shown.height)
  return { width: shown.width + border, height: shown.height + border }
}

/** The frame as shown after a manual turn: a quarter turn swaps its sides. */
export function turnedSize(frame: Size, turn: Turn): Size {
  return turn === 90 || turn === 270 ? { width: frame.height, height: frame.width } : { width: frame.width, height: frame.height }
}

/** The next manual turn, a quarter clockwise. */
export const nextTurn = (turn: Turn): Turn => (((turn + 90) % 360) as Turn)

export function windowFor(screen: Size, chrome: Chrome): Size {
  const device = deviceFor(screen, chrome)
  const extra = chromeExtra(chrome)
  return { width: Math.round(device.width + extra.width), height: Math.round(device.height + extra.height) }
}

/**
 * Corner radius of the screen, close to a current phone's display, for a
 * screen of [screen]. This is the radius of a round corner; the page draws
 * the corners continuous (see [SQUIRCLE]) with a radius that cuts as deep.
 */
export function screenRadius(screen: Size): number {
  return Math.round(Math.min(screen.width, screen.height) * 0.09)
}

/**
 * The corners are continuous, as on a phone's body and display: a
 * superellipse that eases out of the straight edge instead of a circle that
 * meets it with a kink. This is its CSS corner-shape, superellipse(2), whose
 * curve is |x|^4 + |y|^4 = 1.
 */
export const SQUIRCLE = 2

/**
 * The radius a continuous corner of [shape] needs to cut as deep into the
 * corner as a round one of [round], measured along the diagonal, so the
 * phone keeps its size of corner either way and the border stays even.
 */
export function continuousRadius(round: number, shape = SQUIRCLE): number {
  const n = 2 ** shape
  return (round * (1 - Math.SQRT1_2)) / (1 - 0.5 ** (1 / n))
}

/**
 * The screen size for [share] of the work area. The share sizes the window as
 * if the phone were held upright, so turning it keeps the phone the same size,
 * like turning a phone in the hand; it then shrinks to fit the work area.
 * On a display of [scale] device pixels per CSS px it never grows past what
 * the sharpest stream fills, where it would only get blurry.
 */
export function screenForShare(share: number, shown: Size, area: Size, chrome: Chrome, scale = 1): Size {
  const extra = chromeExtra(chrome)
  const long = Math.max(shown.width, shown.height, 1)
  const short = Math.max(Math.min(shown.width, shown.height), 1)
  const ratio = short / long
  const sharpest = STREAM_MAX / Math.max(0.5, Number.isFinite(scale) ? scale : 1)
  // Upright, the window is the screen's long side, its border top and bottom, and the strips.
  const screenLong = Math.min(Math.max(1, (share * area.height - extra.height) / (1 + 2 * chrome.bezel * ratio)), sharpest)
  const upright = shown.height >= shown.width
  let width = upright ? screenLong * ratio : screenLong
  let height = upright ? screenLong : screenLong * ratio
  const room = { width: area.width - 2 * AREA_MARGIN - extra.width, height: area.height - 2 * AREA_MARGIN - extra.height }
  const border = 2 * chrome.bezel * Math.min(width, height)
  const fit = Math.min(1, room.width / (width + border), room.height / (height + border))
  width *= fit
  height *= fit
  const grow = MIN_SCREEN_SHORT / Math.min(width, height)
  if (grow > 1) {
    width *= grow
    height *= grow
  }
  return { width: Math.round(width), height: Math.round(height) }
}

export function screenForSize(size: MirrorSize, shown: Size, area: Size, chrome: Chrome, scale = 1): Size {
  return screenForShare(SIZE_SHARE[size], shown, area, chrome, scale)
}

/** The share of the work area a window resized by hand to [screen] stands for, as upright. */
export function shareForScreen(screen: Size, area: Size, chrome: Chrome): number {
  const long = Math.max(screen.width, screen.height)
  const share = (long + 2 * bezelFor(screen, chrome) + chromeExtra(chrome).height) / Math.max(1, area.height)
  return Math.min(MAX_SHARE, Math.max(MIN_SHARE, share))
}

/** The largest screen of [shown]'s shape whose phone fits [window] once the strips are taken off. */
export function fitScreen(window: Size, shown: Size, chrome: Chrome): Size {
  const extra = chromeExtra(chrome)
  const roomW = Math.max(1, window.width - extra.width)
  const roomH = Math.max(1, window.height - extra.height)
  const w = Math.max(1, shown.width)
  const h = Math.max(1, shown.height)
  const border = 2 * chrome.bezel * Math.min(w, h)
  let scale = Math.min(roomW / (w + border), roomH / (h + border))
  let screen = { width: 1, height: 1 }
  // The border is rounded to whole pixels, which can take a pixel more than the share does: step down until it fits.
  for (let i = 0; i < 4; i++) {
    screen = { width: Math.max(1, Math.floor(w * scale)), height: Math.max(1, Math.floor(h * scale)) }
    const device = deviceFor(screen, chrome)
    if (device.width <= roomW && device.height <= roomH) break
    scale *= 1 - 1 / Math.max(w * scale, h * scale, 2)
  }
  return screen
}

/** The phone in the window: where it sits, where its screen sits inside it, its border and its corners. */
export interface FrameLayout {
  /** The phone, in the window. */
  device: Rect
  /** The screen, in the phone. */
  screen: Rect
  /** The phone's border round the screen: the metal rail and the black glass. */
  bezel: number
  /** The metal rail, the outer part of [bezel]. */
  rail: number
  /** The screen's corner radius; the phone's is this and [bezel]. */
  radius: number
  landscape: boolean
}

/**
 * The phone laid out in a window of [window] for a screen of [shown]'s shape:
 * centred across, and down in the room between the strips. Clicks on the
 * screen map through [FrameLayout.screen], so this is the one place it is set.
 */
export function frameLayout(window: Size, shown: Size, chrome: Chrome): FrameLayout {
  const screen = fitScreen(window, shown, chrome)
  const bezel = bezelFor(screen, chrome)
  const device = deviceFor(screen, chrome)
  const x = Math.round((window.width - device.width) / 2)
  const y = Math.round(chrome.top + Math.max(0, window.height - chrome.top - chrome.bottom - device.height) / 2)
  return {
    device: { x, y, ...device },
    screen: { x: bezel, y: bezel, ...screen },
    bezel,
    rail: bezel > 0 ? Math.max(2, Math.min(5, Math.round(bezel * 0.38 * 2) / 2)) : 0,
    radius: screenRadius(screen),
    landscape: shown.width > shown.height,
  }
}

/** The window's round buttons: close and options. */
export const CHIP = 28

/** Where the window's own controls sit round the phone, in the window. They show while the pointer is over it. */
export interface ChromeLayout {
  /** Close, where the system puts it: top left on macOS, top right elsewhere. */
  close: Rect
  /** Options, at the other end. */
  options: Rect
  /** Between them: the phone's name, or while controlling, the control pill. */
  title: Rect
  /** The phone's buttons, a bar centred under the phone. */
  nav: Rect
  /** Each button in the bar; the bar has [NAV_PAD] round them and [NAV_GAP] between. */
  navButton: number
}

export const NAV_PAD = 3
export const NAV_GAP = 2

/** The window's controls for the phone of [layout] in a window of [window], with [navCount] phone buttons. */
export function chromeLayout(window: Size, layout: FrameLayout, chrome: Chrome, mac: boolean, navCount = 5): ChromeLayout {
  const { device } = layout
  const top = Math.round((chrome.top - CHIP) / 2)
  const start = device.x
  const end = device.x + device.width - CHIP
  const chip = (x: number): Rect => ({ x, y: top, width: CHIP, height: CHIP })
  const navButton = Math.max(24, Math.min(32, Math.floor((window.width - 24) / navCount) - 4))
  const navWidth = navCount * navButton + (navCount - 1) * NAV_GAP + 2 * NAV_PAD
  const navHeight = navButton + 2 * NAV_PAD
  const below = device.y + device.height
  return {
    close: chip(mac ? start : end),
    options: chip(mac ? end : start),
    title: { x: start + CHIP + 8, y: top, width: Math.max(0, device.width - 2 * CHIP - 16), height: CHIP },
    nav: { x: Math.round((window.width - navWidth) / 2), y: Math.round(below + (chrome.bottom - navHeight) / 2), width: navWidth, height: navHeight },
    navButton,
  }
}

// ---- the phone's own parts --------------------------------------------------
// Placed on the phone as the person sees it: upright, the side keys are on the
// right edge and the camera at the top; turned to landscape the phone turns a
// quarter to the left, so the keys go to the top edge and the camera to the left.

/** What the side keys do on the phone: no power menu, which stays with the person on the phone. */
export type SideKeyAction = Extract<ControlNav, 'volume_up' | 'volume_down' | 'lock'>

export interface SideKey {
  action: SideKeyAction
  label: string
  /** The edge it stands out from. */
  side: 'right' | 'top'
  /** The key, in the phone; it stands [out] px proud of the edge. */
  rect: Rect
  /** How far it stands out of the rail. */
  out: number
  /** The cut in the rail the key sits in, a little longer than the key. */
  cut: Rect
  /** Where a click presses it: the key and some room beyond the edge, as a key is only a few pixels proud of it. */
  hit: Rect
}

/** How far past a key's top a click still presses it. */
export const KEY_REACH = 7

/** Where the keys sit along the edge, as shares of it from the phone's top: a volume rocker in two halves, then power. */
export const KEY_SPANS: readonly { action: SideKeyAction; label: string; from: number; to: number }[] = [
  { action: 'volume_up', label: 'Volume up', from: 0.2, to: 0.265 },
  { action: 'volume_down', label: 'Volume down', from: 0.265, to: 0.33 },
  { action: 'lock', label: 'Lock screen', from: 0.385, to: 0.445 },
]

/** The side keys of a phone of [device] with a border of [bezel]. */
export function sideKeys(device: Size, bezel: number, landscape: boolean): SideKey[] {
  if (bezel <= 0) return []
  const along = landscape ? device.width : device.height
  // Quiet keys: a couple of pixels proud of the rail, as on a phone seen from the front.
  const out = Math.max(2, Math.min(4, Math.round(bezel * 0.26)))
  // The keys stand in the rail: this much of each is under the edge.
  const under = Math.max(1, Math.round(out * 0.5))
  // The rocker's halves meet at a hairline seam.
  const seam = 1
  return KEY_SPANS.map((k) => {
    const start = Math.round(along * k.from) + (k.action === 'volume_down' ? seam : 0)
    const end = Math.round(along * k.to)
    const length = Math.max(4, end - start)
    const cutPad = 1
    const rect: Rect = landscape
      ? { x: start, y: -out, width: length, height: out + under }
      : { x: device.width - under, y: start, width: out + under, height: length }
    const cut: Rect = landscape
      ? { x: start - cutPad, y: 0, width: length + 2 * cutPad, height: 1 }
      : { x: device.width - 1, y: start - cutPad, width: 1, height: length + 2 * cutPad }
    const hit: Rect = landscape
      ? { x: rect.x, y: rect.y - KEY_REACH, width: rect.width, height: rect.height + KEY_REACH }
      : { x: rect.x, y: rect.y, width: rect.width + KEY_REACH, height: rect.height }
    return { action: k.action, label: k.label, side: landscape ? 'top' : 'right', rect, out, cut, hit }
  })
}

/**
 * The antenna bands: hairline breaks across the rail near each end of the
 * long sides, as on a metal phone. In the phone, [rail] wide.
 */
export function antennaBands(device: Size, rail: number, landscape: boolean): Rect[] {
  if (rail <= 0) return []
  const thick = Math.max(1, Math.round(rail * 0.3 * 2) / 2)
  if (landscape) {
    return [0.09, 0.91].flatMap((f) => {
      const x = Math.round(device.width * f)
      return [
        { x, y: 0, width: thick, height: rail },
        { x, y: device.height - rail, width: thick, height: rail },
      ]
    })
  }
  return [0.09, 0.91].flatMap((f) => {
    const y = Math.round(device.height * f)
    return [
      { x: 0, y, width: rail, height: thick },
      { x: device.width - rail, y, width: rail, height: thick },
    ]
  })
}

/** The punch-hole camera, in the screen: centred at the top, or at the left middle turned. */
export function punchHole(screen: Size, landscape: boolean): Rect {
  const short = Math.min(screen.width, screen.height)
  const size = Math.max(6, Math.round(short * 0.034))
  const at = Math.round(short * 0.035)
  return landscape
    ? { x: at, y: Math.round((screen.height - size) / 2), width: size, height: size }
    : { x: Math.round((screen.width - size) / 2), y: at, width: size, height: size }
}

/** The earpiece: a slit in the glass border's outer edge, over the camera. In the phone. */
export function earpiece(device: Size, bezel: number, rail: number, landscape: boolean): Rect | null {
  if (bezel <= 0) return null
  const long = Math.round(Math.min(device.width, device.height) * 0.16)
  const thin = Math.max(1, Math.round(bezel * 0.14 * 2) / 2)
  const at = rail + Math.max(0.5, Math.round((bezel - rail) * 0.25 * 2) / 2)
  return landscape
    ? { x: at, y: Math.round((device.height - long) / 2), width: thin, height: long }
    : { x: Math.round((device.width - long) / 2), y: at, width: long, height: thin }
}

/**
 * The size a window resized by hand is close to, or null: within [tolerance]
 * of a size's screen, measured on the long side, it snaps to that size.
 */
export function nearestSize(screen: Size, sizes: Record<MirrorSize, Size>, tolerance = 0.06): MirrorSize | null {
  const long = Math.max(screen.width, screen.height)
  let best: MirrorSize | null = null
  let bestOff = tolerance
  for (const size of MIRROR_SIZES) {
    const target = Math.max(sizes[size].width, sizes[size].height)
    const off = Math.abs(long - target) / Math.max(1, target)
    if (off <= bestOff) {
      best = size
      bestOff = off
    }
  }
  return best
}

/**
 * Window bounds of [size] around the middle of [old], kept inside [area].
 * Turning or resizing grows the window from its middle, so it stays put.
 */
export function centeredBounds(old: Rect, size: Size, area: Rect): Rect {
  const width = Math.min(size.width, area.width)
  const height = Math.min(size.height, area.height)
  const cx = old.x + old.width / 2
  const cy = old.y + old.height / 2
  const x = Math.min(Math.max(area.x, Math.round(cx - width / 2)), area.x + area.width - width)
  const y = Math.min(Math.max(area.y, Math.round(cy - height / 2)), area.y + area.height - height)
  return { x, y, width: Math.round(width), height: Math.round(height) }
}

/**
 * Where a point on the shown screen (0..1 each way, as the person sees it)
 * is on the phone's frame (0..1), undoing a manual clockwise [turn].
 */
export function unturnPoint(u: number, v: number, turn: Turn): { x: number; y: number } {
  switch (turn) {
    case 90:
      return { x: v, y: 1 - u }
    case 180:
      return { x: 1 - u, y: 1 - v }
    case 270:
      return { x: 1 - v, y: u }
    default:
      return { x: u, y: v }
  }
}

// ---- stream quality --------------------------------------------------------

/** Long side, in pixels, the computer may ask for; the phone also caps it at its own screen. */
export const STREAM_MIN = 480
export const STREAM_MAX = 1920
export const BITRATE_MIN = 800_000
export const BITRATE_MAX = 12_000_000

export interface StreamTarget {
  /** Long side in pixels. */
  maxSize: number
  /** Bits per second. */
  bitrate: number
}

/**
 * The stream that is sharp at [screen] CSS px on a display of [scale] device
 * pixels per CSS px, and no larger: the long side in device pixels, in steps
 * of 16, and a bit rate for that many pixels at 30 frames a second.
 */
export function streamTarget(screen: Size, scale: number): StreamTarget {
  const s = Number.isFinite(scale) && scale > 0 ? scale : 1
  const long = Math.max(screen.width, screen.height, 1)
  const ratio = Math.max(0, Math.min(screen.width, screen.height)) / long
  const maxSize = Math.min(STREAM_MAX, Math.max(STREAM_MIN, Math.ceil((long * s) / 16) * 16))
  const pixels = maxSize * maxSize * ratio
  const bitrate = Math.min(BITRATE_MAX, Math.max(BITRATE_MIN, Math.round((pixels * 3.6) / 100_000) * 100_000))
  return { maxSize, bitrate }
}

/** Where a share over a relayed Tailscale path starts at most, in bits per second. */
export const RELAY_START_BITRATE = 2_000_000
/** ...and at most this share of its ceiling. */
export const RELAY_START_SHARE = 0.6

/**
 * The bit rate a share starts at, under the [ceiling] it asks for. Over a
 * relayed Tailscale path (a DERP server, which often carries only a few
 * Mbit/s) it starts low, at the lower of 60% of the ceiling and 2 Mbit/s,
 * so the first key frames do not queue up behind the relay; the ceiling
 * stays, so the phone's adaptive bit rate climbs back as the link keeps up.
 * Anywhere else, or with no ceiling, it starts at the ceiling: null.
 */
export function startBitrate(ceiling: number | undefined, relayed: boolean): number | null {
  if (!relayed || typeof ceiling !== 'number' || !Number.isFinite(ceiling) || ceiling <= 0) return null
  const start = Math.round(Math.min(ceiling * RELAY_START_SHARE, RELAY_START_BITRATE) / 100_000) * 100_000
  const floor = Math.min(ceiling, BITRATE_MIN)
  const clamped = Math.max(floor, start)
  return clamped < ceiling ? clamped : null
}

/** A new stream is worth asking for only when it differs by [step] or more, so a resize does not ask on every pixel. */
export function worthAsking(current: StreamTarget | null, next: StreamTarget, step = 0.15): boolean {
  if (!current) return true
  return Math.abs(next.maxSize - current.maxSize) / current.maxSize >= step
}

/** The `screen.set` reply: the frame size the phone switches to, or null when it said nothing usable. */
export function parseScreenSet(data: unknown): Size | null {
  if (!data || typeof data !== 'object') return null
  const { width, height } = data as Record<string, unknown>
  if (typeof width !== 'number' || typeof height !== 'number') return null
  if (!Number.isFinite(width) || !Number.isFinite(height) || width <= 0 || height <= 0) return null
  return { width, height }
}

// ---- window choices ---------------------------------------------------------

export interface MirrorPrefs {
  /** Stays above other windows. */
  onTop: boolean
  /** macOS: on every desktop (Space), so it follows from one to the next; off keeps it on the desktop it opened on. */
  allDesktops: boolean
  /** One of the sizes, or custom after a resize by hand that snapped to none. */
  size: MirrorSize | 'custom'
  /** For custom: the share of the work area's height, as for [SIZE_SHARE]. */
  share: number
  /** The phone's frame around the screen; off shows only the rounded screen. */
  framed: boolean
  /** Asks the phone to keep its screen on while this computer controls it. */
  awake: boolean
  /** Plays the phone's sound here, where the phone can send it. */
  sound: boolean
  /** The phone's sound here, 0..1. */
  soundLevel: number
  /** Asks phones that can (mirror.audio.mute) to go quiet while their sound plays here. */
  mutePhone: boolean
  /** Shows how long a click takes to show on the screen (shared/delay.ts). */
  delay: boolean
  /** Test: asks newer phones for their low-latency encoder settings (lowLatency in screen.start and screen.set). */
  lowLatency: boolean
  /** Tests for phones that list mirrorTests (shared/mirrortests.ts): encoder told 60 fps, link threads boosted, easing off when hot. */
  frameRate60: boolean
  threadBoost: boolean
  thermal: boolean
  /** The note that points to the phone's screen share protections switch; off with Don't show again. */
  protectionHint: boolean
}

export const DEFAULT_MIRROR_PREFS: MirrorPrefs = {
  onTop: false,
  allDesktops: true,
  size: 'medium',
  share: SIZE_SHARE.medium,
  framed: true,
  awake: true,
  sound: true,
  soundLevel: 1,
  mutePhone: true,
  delay: false,
  lowLatency: false,
  frameRate60: false,
  threadBoost: false,
  thermal: false,
  protectionHint: true,
}

/** Choices as saved, with anything missing or broken back to its default. */
export function readMirrorPrefs(raw: unknown): MirrorPrefs {
  const r = raw && typeof raw === 'object' ? (raw as Record<string, unknown>) : {}
  const d = DEFAULT_MIRROR_PREFS
  const size = r.size === 'custom' || MIRROR_SIZES.includes(r.size as MirrorSize) ? (r.size as MirrorPrefs['size']) : d.size
  const share = typeof r.share === 'number' && Number.isFinite(r.share) ? Math.min(MAX_SHARE, Math.max(MIN_SHARE, r.share)) : size === 'custom' ? d.share : SIZE_SHARE[size]
  return {
    onTop: typeof r.onTop === 'boolean' ? r.onTop : d.onTop,
    allDesktops: typeof r.allDesktops === 'boolean' ? r.allDesktops : d.allDesktops,
    size,
    share: size === 'custom' ? share : SIZE_SHARE[size],
    framed: typeof r.framed === 'boolean' ? r.framed : d.framed,
    awake: typeof r.awake === 'boolean' ? r.awake : d.awake,
    sound: typeof r.sound === 'boolean' ? r.sound : d.sound,
    soundLevel: typeof r.soundLevel === 'number' && Number.isFinite(r.soundLevel) ? Math.min(1, Math.max(0, r.soundLevel)) : d.soundLevel,
    mutePhone: typeof r.mutePhone === 'boolean' ? r.mutePhone : d.mutePhone,
    delay: typeof r.delay === 'boolean' ? r.delay : d.delay,
    lowLatency: typeof r.lowLatency === 'boolean' ? r.lowLatency : d.lowLatency,
    frameRate60: typeof r.frameRate60 === 'boolean' ? r.frameRate60 : d.frameRate60,
    threadBoost: typeof r.threadBoost === 'boolean' ? r.threadBoost : d.threadBoost,
    thermal: typeof r.thermal === 'boolean' ? r.thermal : d.thermal,
    protectionHint: typeof r.protectionHint === 'boolean' ? r.protectionHint : d.protectionHint,
  }
}

/**
 * What the window says once the phone answered a screen.start that asked for
 * the low-latency encoder: nothing when it runs, or why it does not. Phones
 * without the test mode leave lowLatency out of the reply.
 */
export function lowLatencyNote(asked: boolean, reply: unknown): string | null {
  if (!asked) return null
  const said = reply && typeof reply === 'object' ? (reply as Record<string, unknown>).lowLatency : undefined
  if (typeof said !== 'boolean') return 'This phone has no low-latency encoder yet. Update the app on the phone to try it.'
  return said ? null : "The phone's encoder turned down the low-latency settings, so it uses the usual ones."
}

/** "Phone screen 2026-12-12 at 14.03.22.png": sorts by time, with no characters a file name can't hold. */
export function shotName(at: Date): string {
  const two = (n: number) => String(n).padStart(2, '0')
  return `Phone screen ${at.getFullYear()}-${two(at.getMonth() + 1)}-${two(at.getDate())} at ${two(at.getHours())}.${two(at.getMinutes())}.${two(at.getSeconds())}.png`
}
