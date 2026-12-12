// The phone's status bar, drawn by the screen window over the top of the
// picture when that strip comes through blank: dark and plain, with no clock
// or icons in it. Some phones leave it black in a screen capture, and a home
// screen may hide it. A strip with anything in it is left alone, so the
// window never draws a second bar over a real one. Pure, so tests can run it.

import type { Rect, Size } from './mirrorframe'
import type { DeviceStatus, Notif } from './protocol'
import type { PathKind } from './bridge'

/**
 * The status bar's height, as a share of the picture's short side. A phone's
 * bar is 24 to 36 dp on a screen about 360 to 412 dp across, so 0.058 to
 * 0.1; with a punch-hole camera it is about as tall as the cutout, near 0.075.
 */
export const STATUS_BAR_SHARE = 0.075

/** The strip is read this wide, at most, in pixels: enough for the strokes of a clock to show. */
export const SAMPLE_WIDTH = 240

/** How often the strip is read while the picture changes, in ms. */
export const SAMPLE_EVERY = 250

/** A strip whose usual colour is at most this bright (0..255) is dark: black, or a dark grey app bar. */
export const DARK_LEVEL = 64
/** A pixel this far (0..255, on any channel) from the strip's usual colour is ink: part of a clock, an icon or text. */
export const INK_DELTA = 48
/** The share of ink a blank strip may have: a clock alone covers several times this. */
export const INK_START = 0.003
/** Once blank, the strip stays so up to this share, so a little noise does not blink the bar. */
export const INK_KEEP = 0.008
/** Ink past this ends the drawn bar at the next reading: a real bar came back. */
export const INK_CLEAR = 0.02

/** The strip of a frame of [frame] px that is read, and the size it is read at. */
export function stripSample(frame: Size): { height: number; sample: Size } {
  const short = Math.max(1, Math.min(frame.width, frame.height))
  const height = Math.max(1, Math.round(short * STATUS_BAR_SHARE))
  const width = Math.max(1, Math.min(frame.width, SAMPLE_WIDTH))
  const k = width / Math.max(1, frame.width)
  return { height, sample: { width, height: Math.max(2, Math.round(height * k)) } }
}

/** What a read of the strip found. */
export interface StripReading {
  /** The strip's usual brightness, 0..255: the median. */
  level: number
  /** Its usual colour is dark. */
  dark: boolean
  /** The share of its pixels that stand out from that colour. */
  ink: number
}

/** Reads RGBA pixels of a strip [width] by [height]. */
export function readStrip(data: ArrayLike<number>, width: number, height: number): StripReading {
  const n = Math.min(Math.max(0, width * height), Math.floor(data.length / 4))
  if (n === 0) return { level: 255, dark: false, ink: 1 }
  const red = new Uint32Array(256)
  const green = new Uint32Array(256)
  const blue = new Uint32Array(256)
  for (let i = 0; i < n; i++) {
    red[data[i * 4]]++
    green[data[i * 4 + 1]]++
    blue[data[i * 4 + 2]]++
  }
  const r = median(red, n)
  const g = median(green, n)
  const b = median(blue, n)
  let ink = 0
  for (let i = 0; i < n; i++) {
    const off = Math.max(Math.abs(data[i * 4] - r), Math.abs(data[i * 4 + 1] - g), Math.abs(data[i * 4 + 2] - b))
    if (off > INK_DELTA) ink++
  }
  const level = Math.round(0.2126 * r + 0.7152 * g + 0.0722 * b)
  return { level, dark: level <= DARK_LEVEL, ink: ink / n }
}

function median(counts: Uint32Array, n: number): number {
  let seen = 0
  for (let v = 0; v < 256; v++) {
    seen += counts[v]
    if (seen * 2 >= n) return v
  }
  return 255
}

/** Whether [reading] is a blank strip; one already blank is allowed a little more noise. */
export function stripBlank(reading: StripReading, wasBlank: boolean): boolean {
  return reading.dark && reading.ink <= (wasBlank ? INK_KEEP : INK_START)
}

/** Readings in a row that start the drawn bar, so it does not flash in as screens change. */
export const BLANK_AFTER = 3
/** Readings in a row that end it, unless one is plainly a real bar (light, or past [INK_CLEAR]). */
export const SHOWN_AFTER = 2

/** Whether the strip is blank now, from readings over time, with some hold so the bar does not blink. */
export class BlankStrip {
  blank = false
  private run = 0

  push(reading: StripReading): boolean {
    const now = stripBlank(reading, this.blank)
    if (now === this.blank) {
      this.run = 0
      return this.blank
    }
    this.run++
    const plain = this.blank && (!reading.dark || reading.ink > INK_CLEAR)
    if (plain || this.run >= (this.blank ? SHOWN_AFTER : BLANK_AFTER)) {
      this.blank = now
      this.run = 0
    }
    return this.blank
  }

  reset() {
    this.blank = false
    this.run = 0
  }
}

// ---- the drawn bar ------------------------------------------------------------

/** One side of the bar: from [x], [width] px across. */
export interface Span {
  x: number
  width: number
}

/** The drawn bar in a screen, in CSS px. */
export interface StatusBarLayout {
  height: number
  /** Where the content's middle sits, down from the top: level with the camera, as on a phone. */
  mid: number
  /** The clock's and the percent's text size. */
  font: number
  /** A status icon's size. */
  icon: number
  /** The clock and the app icons. */
  left: Span
  /** Do not disturb, the ringer, Wi-Fi and the battery, flush right. */
  right: Span
}

/**
 * The bar in a screen of [screen], clear of the camera [hole]. A hole near
 * the middle splits the bar into a left and a right side round it; one off
 * to a side pushes that side's content away from it.
 */
export function statusBarLayout(screen: Size, hole: Rect | null): StatusBarLayout {
  const short = Math.max(1, Math.min(screen.width, screen.height))
  const height = Math.max(1, Math.round(short * STATUS_BAR_SHARE))
  const pad = Math.round(short * 0.062)
  const gap = Math.round(short * 0.03)
  const font = Math.max(8, Math.round(short * 0.034 * 2) / 2)
  const icon = Math.max(8, Math.round(short * 0.04))
  const half = screen.width / 2
  let left = { from: pad, to: half - gap }
  let right = { from: half + gap, to: screen.width - pad }
  let mid = height / 2
  if (hole && hole.y < height) {
    mid = Math.min(height - icon / 2, hole.y + hole.height / 2)
    const cx = hole.x + hole.width / 2
    if (Math.abs(cx - half) <= screen.width * 0.2) {
      left = { from: pad, to: hole.x - gap }
      right = { from: hole.x + hole.width + gap, to: screen.width - pad }
    } else if (cx < half) {
      left = { from: Math.max(pad, hole.x + hole.width + gap), to: half - gap }
    } else {
      right = { from: half + gap, to: Math.min(screen.width - pad, hole.x - gap) }
    }
  }
  const span = (s: { from: number; to: number }): Span => ({ x: Math.round(s.from), width: Math.max(0, Math.round(s.to - s.from)) })
  return { height, mid: Math.round(mid), font, icon, left: span(left), right: span(right) }
}

/** The clock as a phone's status bar shows it: "9:41" on a 12-hour clock, with no AM or PM; "09:41" on a 24-hour one. */
export function statusTime(at: Date, twentyFour: boolean): string {
  const h = at.getHours()
  const mm = String(at.getMinutes()).padStart(2, '0')
  return twentyFour ? `${String(h).padStart(2, '0')}:${mm}` : `${h % 12 || 12}:${mm}`
}

/** Ms until the clock next turns a minute. */
export function untilNextMinute(at: Date): number {
  return 60_000 - (at.getSeconds() * 1000 + at.getMilliseconds())
}

/** The battery as the bar shows it: a whole percent 0..100, whether it charges, and whether it runs low. */
export function batteryShown(device: Pick<DeviceStatus, 'battery' | 'charging'>): { level: number; charging: boolean; low: boolean } {
  const raw = Number.isFinite(device.battery) ? device.battery : 0
  const level = Math.min(100, Math.max(0, Math.round(raw)))
  return { level, charging: device.charging, low: !device.charging && level <= 15 }
}

export type StatusIcon = 'dnd' | 'vibrate' | 'silent' | 'wifi'

/**
 * The system icons right of the camera, in the phone's order: Do not
 * disturb, the ringer when not normal, then Wi-Fi. Wi-Fi only when the link
 * runs over the same Wi-Fi as this computer; over Tailscale or the cable the
 * phone may be on mobile data, and no signal strength is known either way.
 */
export function statusIcons(device: Pick<DeviceStatus, 'ringer' | 'dnd'> | null, path: PathKind | null): StatusIcon[] {
  const icons: StatusIcon[] = []
  if (device?.dnd) icons.push('dnd')
  if (device?.ringer === 'vibrate') icons.push('vibrate')
  else if (device?.ringer === 'silent') icons.push('silent')
  if (path === 'lan') icons.push('wifi')
  return icons
}

/** Most app icons the bar shows; more adds a dot, as on a phone. */
export const MAX_APP_ICONS = 4

/**
 * The apps whose icons the bar shows: one per app, newest first, leaving out
 * silent notifications, which a phone keeps out of its status bar too.
 * [room] is how many fit beside the clock.
 */
export function notifApps(notifs: readonly Pick<Notif, 'pkg' | 'silent'>[], room = MAX_APP_ICONS): { pkgs: string[]; more: boolean } {
  const pkgs: string[] = []
  for (const n of notifs) {
    if (n.silent || !n.pkg || pkgs.includes(n.pkg)) continue
    pkgs.push(n.pkg)
  }
  const max = Math.max(0, Math.min(MAX_APP_ICONS, Math.floor(room)))
  return { pkgs: pkgs.slice(0, max), more: pkgs.length > max }
}

/** How many app icons fit on the left beside the clock [time], with a dot's room kept. */
export function appIconRoom(layout: StatusBarLayout, time: string): number {
  const clock = time.length * layout.font * 0.62
  const step = layout.icon * 0.9 + layout.icon * 0.3
  const free = layout.left.width - clock - layout.icon * 0.5 - layout.icon * 0.5
  return Math.max(0, Math.floor(free / step))
}
