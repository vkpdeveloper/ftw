// The phone screen window: its frame around the mirrored screen, its sizes,
// how it turns, and how sharp a stream it asks the phone for. Pure, so main
// (which sizes the window) and the page (which draws the frame) agree, and
// tests can run it.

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
 * Room around the screen, in CSS px. [side] leaves the shadow room on the left
 * and right, [top] holds close, the control pill and the menu, [bottom] the
 * phone buttons. [bezel] is the phone's own edge: a metal band and the black
 * glass border, the same all round.
 */
export interface Chrome {
  side: number
  top: number
  bottom: number
  bezel: number
}

export const FRAMED: Chrome = { side: 18, top: 46, bottom: 54, bezel: 10 }
export const SCREEN_ONLY: Chrome = { side: 18, top: 46, bottom: 54, bezel: 0 }

/** The metal band inside [Chrome.bezel]; the rest is the black glass border. */
export const BAND = 2

/** Never smaller than this on its short side, so the phone stays usable. */
export const MIN_SCREEN_SHORT = 140

/** Kept between the window and the edges of the work area. */
export const AREA_MARGIN = 12

export const chromeFor = (framed: boolean): Chrome => (framed ? FRAMED : SCREEN_ONLY)

/** The chrome's width and height together, which keep no aspect ratio. */
export function chromeExtra(chrome: Chrome): Size {
  return { width: 2 * chrome.side + 2 * chrome.bezel, height: chrome.top + chrome.bottom + 2 * chrome.bezel }
}

/** The frame as shown after a manual turn: a quarter turn swaps its sides. */
export function turnedSize(frame: Size, turn: Turn): Size {
  return turn === 90 || turn === 270 ? { width: frame.height, height: frame.width } : { width: frame.width, height: frame.height }
}

/** The next manual turn, a quarter clockwise. */
export const nextTurn = (turn: Turn): Turn => (((turn + 90) % 360) as Turn)

export function windowFor(screen: Size, chrome: Chrome): Size {
  const extra = chromeExtra(chrome)
  return { width: Math.round(screen.width + extra.width), height: Math.round(screen.height + extra.height) }
}

/** Corner radius of the screen, close to a current phone's display, for a screen of [screen]. */
export function screenRadius(screen: Size): number {
  return Math.round(Math.min(screen.width, screen.height) * 0.085)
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
  const screenLong = Math.min(Math.max(1, share * area.height - extra.height), sharpest)
  const upright = shown.height >= shown.width
  let width = upright ? screenLong * ratio : screenLong
  let height = upright ? screenLong : screenLong * ratio
  const room = { width: area.width - 2 * AREA_MARGIN - extra.width, height: area.height - 2 * AREA_MARGIN - extra.height }
  const fit = Math.min(1, room.width / width, room.height / height)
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
  const share = (long + chromeExtra(chrome).height) / Math.max(1, area.height)
  return Math.min(MAX_SHARE, Math.max(MIN_SHARE, share))
}

/** The largest screen of [shown]'s shape inside [window] once the chrome is taken off. */
export function fitScreen(window: Size, shown: Size, chrome: Chrome): Size {
  const extra = chromeExtra(chrome)
  const roomW = Math.max(1, window.width - extra.width)
  const roomH = Math.max(1, window.height - extra.height)
  const scale = Math.min(roomW / Math.max(1, shown.width), roomH / Math.max(1, shown.height))
  return { width: Math.max(1, Math.floor(shown.width * scale)), height: Math.max(1, Math.floor(shown.height * scale)) }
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
  /** One of the sizes, or custom after a resize by hand that snapped to none. */
  size: MirrorSize | 'custom'
  /** For custom: the share of the work area's height, as for [SIZE_SHARE]. */
  share: number
  /** The phone's frame around the screen; off shows only the rounded screen. */
  framed: boolean
  /** Asks the phone to keep its screen on while this computer controls it. */
  awake: boolean
}

export const DEFAULT_MIRROR_PREFS: MirrorPrefs = { onTop: false, size: 'medium', share: SIZE_SHARE.medium, framed: true, awake: true }

/** Choices as saved, with anything missing or broken back to its default. */
export function readMirrorPrefs(raw: unknown): MirrorPrefs {
  const r = raw && typeof raw === 'object' ? (raw as Record<string, unknown>) : {}
  const d = DEFAULT_MIRROR_PREFS
  const size = r.size === 'custom' || MIRROR_SIZES.includes(r.size as MirrorSize) ? (r.size as MirrorPrefs['size']) : d.size
  const share = typeof r.share === 'number' && Number.isFinite(r.share) ? Math.min(MAX_SHARE, Math.max(MIN_SHARE, r.share)) : size === 'custom' ? d.share : SIZE_SHARE[size]
  return {
    onTop: typeof r.onTop === 'boolean' ? r.onTop : d.onTop,
    size,
    share: size === 'custom' ? share : SIZE_SHARE[size],
    framed: typeof r.framed === 'boolean' ? r.framed : d.framed,
    awake: typeof r.awake === 'boolean' ? r.awake : d.awake,
  }
}

/** "Phone screen 2026-12-12 at 14.03.22.png": sorts by time, with no characters a file name can't hold. */
export function shotName(at: Date): string {
  const two = (n: number) => String(n).padStart(2, '0')
  return `Phone screen ${at.getFullYear()}-${two(at.getMonth() + 1)}-${two(at.getDate())} at ${two(at.getHours())}.${two(at.getMinutes())}.${two(at.getSeconds())}.png`
}
