// The phone's status bar, drawn by the screen window over the top of the
// picture when that strip comes through blank: dark and plain, with no clock
// or icons in it. Some phones leave it black in a screen capture, and a home
// screen may hide it. A strip with anything in it is left alone, so the
// window never draws a second bar over a real one. The drawn bar takes its
// colour from the app just below the strip, and its clock, signal and icons
// from the phone where it sends them (`screen.statusBar`). Pure, so tests can
// run it.

import type { Rect, Size } from './mirrorframe'
import type { DeviceStatus, Notif, ScreenStatusBar } from './protocol'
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
export function statusBarLayout(screen: Size, hole: Rect | null, share = STATUS_BAR_SHARE): StatusBarLayout {
  const short = Math.max(1, Math.min(screen.width, screen.height))
  const height = Math.max(1, Math.round(short * share))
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
  return clockText(at.getHours(), at.getMinutes(), twentyFour)
}

/** [h]:[m] as the bar shows it, 24-hour or 12-hour with no AM or PM. */
export function clockText(h: number, m: number, twentyFour: boolean): string {
  const mm = String(m).padStart(2, '0')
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

// ---- the bar's colour, from the picture -----------------------------------------

/** How deep the top of the picture is read, as a share of its short side: the strip, where it ends and the app under it. */
export const TOP_SHARE = 0.16
/** Where a blank strip may end, as a share of the short side; past it the app's own top counts as the strip's colour. */
export const MIN_BAR_SHARE = 0.05
export const MAX_BAR_SHARE = 0.115
/** A row of the picture this far (0..255, on any channel) from the strip's colour is where the strip ends. */
export const EDGE_DELTA = 12
/** A pixel of the band under the strip this close to the band's usual colour counts as that colour. */
export const BAND_DELTA = 28
/** The share of the band that must be its usual colour for the bar to take it; less is a picture, which gets a scrim. */
export const BAND_UNIFORM = 0.85

/** The top of a frame of [frame] px that is read: [height] px of it, at [sample]; its first [stripRows] rows are the strip. */
export function topSample(frame: Size): { height: number; sample: Size; stripRows: number } {
  const short = Math.max(1, Math.min(frame.width, frame.height))
  const height = Math.max(1, Math.min(frame.height, Math.round(short * TOP_SHARE)))
  const strip = Math.max(1, Math.round(short * STATUS_BAR_SHARE))
  const width = Math.max(1, Math.min(frame.width, SAMPLE_WIDTH))
  const k = width / Math.max(1, frame.width)
  const rows = Math.max(4, Math.round(height * k))
  const stripRows = Math.min(rows - 2, Math.max(2, Math.round(strip * k)))
  return { height, sample: { width, height: rows }, stripRows }
}

export type Rgb = readonly [number, number, number]

/** What the top of the picture says about the bar to draw: where the blank strip ends, and the app's colour under it. */
export interface TopRead {
  /** Where the strip ends, as a share of the rows read; null when the app's top is the strip's colour all the way down. */
  edge: number | null
  /** The app's usual colour just under the strip, or the strip's own when it does not end. */
  color: Rgb
  /** That colour fills the band under the strip: an app bar, not a picture. */
  uniform: boolean
  /** The strip's own colour. */
  strip: Rgb
}

/**
 * Reads the top of the picture, RGBA [width] by [height] with the strip in
 * its first [stripRows] rows: finds the first two rows in a row that differ
 * from the strip's colour, then takes the usual colour of a thin band just
 * below them (the row at the edge is skipped, as shrinking blends it).
 */
export function readTop(data: ArrayLike<number>, width: number, height: number, stripRows: number): TopRead {
  const rows = Math.min(height, Math.floor(data.length / 4 / Math.max(1, width)))
  if (width < 1 || rows < 1) return { edge: null, color: [0, 0, 0], uniform: true, strip: [0, 0, 0] }
  const strip = medianColor(data, width, 0, Math.max(1, Math.min(stripRows, rows)))
  const rowColor: Rgb[] = []
  for (let y = 0; y < rows; y++) rowColor.push(medianColor(data, width, y, y + 1))
  const from = Math.max(1, Math.ceil(stripRows * 0.6))
  let edge = -1
  for (let y = from; y + 1 < rows; y++) {
    if (colorDelta(rowColor[y], strip) > EDGE_DELTA && colorDelta(rowColor[y + 1], strip) > EDGE_DELTA) {
      edge = y
      break
    }
  }
  if (edge < 0) return { edge: null, color: strip, uniform: true, strip }
  const start = Math.min(rows - 1, edge + 1)
  const end = Math.min(rows, start + Math.max(2, Math.round(rows * 0.12)))
  const color = medianColor(data, width, start, end)
  let near = 0
  let n = 0
  for (let y = start; y < end; y++) {
    for (let x = 0; x < width; x++) {
      const i = (y * width + x) * 4
      n++
      if (Math.max(Math.abs(data[i] - color[0]), Math.abs(data[i + 1] - color[1]), Math.abs(data[i + 2] - color[2])) <= BAND_DELTA) near++
    }
  }
  return { edge: edge / rows, color, uniform: n > 0 && near / n >= BAND_UNIFORM, strip }
}

/** The per-channel median of rows [from] to [to] of RGBA pixels [width] wide. */
function medianColor(data: ArrayLike<number>, width: number, from: number, to: number): Rgb {
  const red = new Uint32Array(256)
  const green = new Uint32Array(256)
  const blue = new Uint32Array(256)
  let n = 0
  for (let y = from; y < to; y++) {
    for (let x = 0; x < width; x++) {
      const i = (y * width + x) * 4
      red[data[i]]++
      green[data[i + 1]]++
      blue[data[i + 2]]++
      n++
    }
  }
  if (n === 0) return [0, 0, 0]
  return [median(red, n), median(green, n), median(blue, n)]
}

const colorDelta = (a: Rgb, b: Rgb): number => Math.max(Math.abs(a[0] - b[0]), Math.abs(a[1] - b[1]), Math.abs(a[2] - b[2]))

/** Relative luminance, 0..1, as Android and the web count it. */
export function luminance([r, g, b]: Rgb): number {
  const lin = (v: number) => {
    const c = v / 255
    return c <= 0.03928 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4
  }
  return 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b)
}

/** Light ink (white text and icons) or dark, as on a phone's status bar. */
export type Ink = 'light' | 'dark'

/** The luminance where the ink turns, with some room either side so a colour near it does not flip back and forth. */
export const INK_TURN = 0.5
export const INK_ROOM = 0.06

/**
 * The ink for a bar of [color]: dark on a light colour, light on a dark one,
 * as Android picks for its bars from what is behind them. Near the turn the
 * [previous] ink stays.
 */
export function inkFor(color: Rgb, previous: Ink | null = null): Ink {
  const l = luminance(color)
  if (l >= INK_TURN + INK_ROOM) return 'dark'
  if (l <= INK_TURN - INK_ROOM) return 'light'
  return previous ?? (l >= INK_TURN ? 'dark' : 'light')
}

/** How the drawn bar looks. */
export interface BarLook {
  /** Its colour, as CSS. */
  background: string
  ink: Ink
  /** Over a picture: a soft dark scrim, as a phone puts behind its bar there. */
  scrim: boolean
  /** Its height, as a share of the screen's short side. */
  share: number
}

/** The plain dark bar, before anything is read. */
export const DARK_LOOK: BarLook = { background: 'rgb(0, 0, 0)', ink: 'light', scrim: false, share: STATUS_BAR_SHARE }

/** [color] taken [by] (0..1) of the way to black. */
export const darken = (color: Rgb, by: number): Rgb => color.map((v) => Math.round(v * (1 - by))) as unknown as Rgb

const css = ([r, g, b]: Rgb) => `rgb(${r}, ${g}, ${b})`

/**
 * The bar for what [top] read: the app bar's own colour and the ink that
 * goes on it; over a picture, its colour darkened, with light ink. The
 * strip's end sets the bar's height when it is where a status bar ends.
 */
export function barLook(top: TopRead, previous: BarLook | null = null): BarLook {
  const end = top.edge === null ? null : top.edge * TOP_SHARE
  const share = end !== null && end >= MIN_BAR_SHARE && end <= MAX_BAR_SHARE ? Math.round(end * 1000) / 1000 : STATUS_BAR_SHARE
  // An edge far down means the strip's colour runs on into the app: the app's top is that colour.
  if (end !== null && end > MAX_BAR_SHARE) return { background: css(top.strip), ink: inkFor(top.strip, previous?.ink ?? null), scrim: false, share }
  const color = top.color
  if (!top.uniform) return { background: css(darken(color, 0.45)), ink: 'light', scrim: true, share }
  return { background: css(color), ink: inkFor(color, previous?.ink ?? null), scrim: false, share }
}

/** Whether two looks would draw the same bar, so an unchanged one is not set again. */
export const sameLook = (a: BarLook, b: BarLook): boolean =>
  a.background === b.background && a.ink === b.ink && a.scrim === b.scrim && Math.abs(a.share - b.share) < 0.004

/**
 * The look to set for what [top] read, or null when it draws the same bar as
 * [stored]. [stored] must be the look the bar has now, not a fresh default,
 * or a reading that matches a stale default is skipped and the bar keeps the
 * wrong look.
 */
export function nextLook(stored: BarLook, top: TopRead): BarLook | null {
  const next = barLook(top, stored)
  return sameLook(next, stored) ? null : next
}

// ---- what the phone says its bar shows (`screen.statusBar`) ------------------------

/** The phone's own status bar as the window keeps it: `screen.statusBar`, checked, with every icon sent so far. */
export type PhoneBar = ScreenStatusBar

/** A signal level 0..4, or null for anything else. */
export function signalLevel(value: unknown): number | null {
  if (typeof value !== 'number' || !Number.isFinite(value)) return null
  return Math.min(4, Math.max(0, Math.round(value)))
}

const PKG = /^[A-Za-z0-9_.]{1,200}$/
const BASE64 = /^[A-Za-z0-9+/]+={0,2}$/

/**
 * The phone's `screen.statusBar` as the window keeps it: unknown fields and
 * wrong types left out, and icons from [previous] messages kept, as each
 * app's icon comes once. Every icon is kept for the whole share, since the
 * phone never sends one again while it lasts; the window drops them all when
 * the share ends. Null when [raw] is not an object.
 */
export function parsePhoneBar(raw: unknown, previous: PhoneBar | null = null): PhoneBar | null {
  if (!raw || typeof raw !== 'object') return null
  const m = raw as Record<string, unknown>
  const bar: PhoneBar = {}
  const bool = (key: keyof PhoneBar) => {
    if (typeof m[key] === 'boolean') (bar as Record<string, unknown>)[key] = m[key]
  }
  for (const key of ['h24', 'charging', 'dnd', 'wifi', 'data', 'noSim', 'airplane', 'bluetooth', 'btConnected', 'vpn', 'alarm'] as const) bool(key)
  if (typeof m.zone === 'string' && /^[A-Za-z0-9_+\-/]{1,64}$/.test(m.zone)) bar.zone = m.zone
  if (typeof m.offset === 'number' && Number.isFinite(m.offset) && Math.abs(m.offset) <= 18 * 60) bar.offset = Math.round(m.offset)
  if (typeof m.battery === 'number' && Number.isFinite(m.battery)) bar.battery = Math.min(100, Math.max(0, Math.round(m.battery)))
  if (m.ringer === 'normal' || m.ringer === 'vibrate' || m.ringer === 'silent') bar.ringer = m.ringer
  const wifiLevel = signalLevel(m.wifiLevel)
  if (wifiLevel !== null) bar.wifiLevel = wifiLevel
  const cell = signalLevel(m.cell)
  if (cell !== null) bar.cell = cell
  if (typeof m.cellType === 'string' && /^[A-Za-z0-9+]{1,5}$/.test(m.cellType)) bar.cellType = m.cellType
  if (Array.isArray(m.apps)) bar.apps = m.apps.filter((p): p is string => typeof p === 'string' && PKG.test(p)).slice(0, 8)
  const icons: Record<string, string> = {}
  const fresh = m.icons && typeof m.icons === 'object' ? (m.icons as Record<string, unknown>) : {}
  for (const [pkg, data] of Object.entries(fresh)) {
    if (PKG.test(pkg) && typeof data === 'string' && data.length <= 64_000 && BASE64.test(data)) icons[pkg] = data
  }
  for (const [pkg, data] of Object.entries(previous?.icons ?? {})) {
    if (!(pkg in icons)) icons[pkg] = data
  }
  if (Object.keys(icons).length) bar.icons = icons
  return bar
}

/**
 * `screen.statusBar` from a phone whose share is still being set up: a
 * `screen.start` or `screen.resume` sent to it waits on its reply. The phone
 * sends its first bar as soon as that reply is out, so the bar can come in
 * before the share is taken here, and it sends each app's icon only once.
 * Each phone's bars are kept, merged so no icon is lost, until its share is
 * taken ([take]) or its request ends ([done]). Bars from a phone with no
 * request waiting are not kept.
 */
export class EarlyBars<P> {
  private waiting = new Map<P, { requests: number; bar: PhoneBar | null }>()

  /** A share request to [peer] went out. */
  wait(peer: P) {
    const entry = this.waiting.get(peer)
    if (entry) entry.requests++
    else this.waiting.set(peer, { requests: 1, bar: null })
  }

  /** Keeps [raw] from [peer] when a share request to it waits. True when kept. */
  keep(peer: P, raw: unknown): boolean {
    const entry = this.waiting.get(peer)
    if (!entry) return false
    entry.bar = parsePhoneBar(raw, entry.bar) ?? entry.bar
    return true
  }

  /** The share on [peer] was taken: what came early, to show now, or null. */
  take(peer: P): PhoneBar | null {
    const entry = this.waiting.get(peer)
    if (!entry) return null
    const bar = entry.bar
    entry.bar = null
    return bar
  }

  /** A share request to [peer] ended, taken or not. Once none waits, its bar is dropped. */
  done(peer: P) {
    const entry = this.waiting.get(peer)
    if (!entry) return
    entry.requests--
    if (entry.requests <= 0) this.waiting.delete(peer)
  }
}

const zoneFormats = new Map<string, Intl.DateTimeFormat | null>()

function zoneFormat(zone: string): Intl.DateTimeFormat | null {
  if (!zoneFormats.has(zone)) {
    let format: Intl.DateTimeFormat | null = null
    try {
      format = new Intl.DateTimeFormat('en-GB', { timeZone: zone, hour: '2-digit', minute: '2-digit', hourCycle: 'h23' })
    } catch {
      format = null
    }
    zoneFormats.set(zone, format)
  }
  return zoneFormats.get(zone) ?? null
}

/** The hour and minute at [at] on the phone: in its [zone], else at its UTC [offset], else this computer's own. */
export function phoneHourMinute(at: Date, zone?: string, offset?: number): { h: number; m: number } {
  const format = zone ? zoneFormat(zone) : null
  if (format) {
    const parts = format.formatToParts(at)
    const h = Number(parts.find((p) => p.type === 'hour')?.value)
    const m = Number(parts.find((p) => p.type === 'minute')?.value)
    if (Number.isFinite(h) && Number.isFinite(m)) return { h: h % 24, m }
  }
  if (typeof offset === 'number' && Number.isFinite(offset)) {
    const shifted = new Date(at.getTime() + offset * 60_000)
    return { h: shifted.getUTCHours(), m: shifted.getUTCMinutes() }
  }
  return { h: at.getHours(), m: at.getMinutes() }
}

/** The bar's clock at [at]: the phone's time in the phone's format when it says them, else this computer's. */
export function barClock(at: Date, phone: Pick<PhoneBar, 'h24' | 'zone' | 'offset'> | null, computer24: boolean): string {
  const { h, m } = phoneHourMinute(at, phone?.zone, phone?.offset)
  return clockText(h, m, phone?.h24 ?? computer24)
}

/** A system icon on the right of the bar. */
export type BarIcon =
  | { kind: 'alarm' }
  | { kind: 'bluetooth'; connected: boolean }
  | { kind: 'vpn' }
  | { kind: 'dnd' }
  | { kind: 'vibrate' }
  | { kind: 'silent' }
  | { kind: 'wifi'; level: number }
  | { kind: 'cell'; level: number; label?: string; noSim: boolean }
  | { kind: 'airplane' }

/**
 * The system icons right of the camera, left to right as Android puts them:
 * the alarm, Bluetooth, VPN, Do not disturb, the ringer, Wi-Fi, the mobile
 * signal (with the network's name while mobile data is in use) or airplane
 * mode. Without the [phone]'s own bar, what [device] and the link's [path]
 * tell ([statusIcons]).
 */
export function barIcons(phone: PhoneBar | null, device: Pick<DeviceStatus, 'ringer' | 'dnd'> | null, path: PathKind | null): BarIcon[] {
  if (!phone) {
    return statusIcons(device, path).map((icon): BarIcon => (icon === 'wifi' ? { kind: 'wifi', level: 4 } : { kind: icon }))
  }
  const icons: BarIcon[] = []
  if (phone.alarm) icons.push({ kind: 'alarm' })
  if (phone.bluetooth) icons.push({ kind: 'bluetooth', connected: phone.btConnected === true })
  if (phone.vpn) icons.push({ kind: 'vpn' })
  if (phone.dnd ?? device?.dnd) icons.push({ kind: 'dnd' })
  const ringer = phone.ringer ?? device?.ringer
  if (ringer === 'vibrate') icons.push({ kind: 'vibrate' })
  else if (ringer === 'silent') icons.push({ kind: 'silent' })
  if (phone.wifi) icons.push({ kind: 'wifi', level: phone.wifiLevel ?? 4 })
  if (phone.airplane) icons.push({ kind: 'airplane' })
  else if (phone.noSim) icons.push({ kind: 'cell', level: 0, noSim: true })
  else if (typeof phone.cell === 'number') {
    const label = phone.data && phone.cellType ? phone.cellType : undefined
    icons.push({ kind: 'cell', level: phone.cell, noSim: false, ...(label ? { label } : {}) })
  }
  return icons
}

/** The battery the bar shows: the phone's own bar's, else `device.status`'s. Null with neither. */
export function barBattery(phone: PhoneBar | null, device: Pick<DeviceStatus, 'battery' | 'charging'> | null): ReturnType<typeof batteryShown> | null {
  if (phone && typeof phone.battery === 'number') return batteryShown({ battery: phone.battery, charging: phone.charging ?? device?.charging ?? false })
  return device ? batteryShown(device) : null
}

/** The apps whose small icons the phone sent, in its order, as many as [room] allows; more adds a dot. */
export function phoneApps(phone: PhoneBar, room = MAX_APP_ICONS): { pkgs: string[]; more: boolean } {
  const pkgs = (phone.apps ?? []).filter((pkg) => !!phone.icons?.[pkg])
  const max = Math.max(0, Math.min(MAX_APP_ICONS, Math.floor(room)))
  return { pkgs: pkgs.slice(0, max), more: pkgs.length > max }
}

/** The Wi-Fi fan's filled part for [level] 0..4, as a share of its full size. */
export const WIFI_FILL = [0, 0.42, 0.62, 0.81, 1] as const

/**
 * A wedge of the Wi-Fi fan, its point at ([cx], [cy]) and opening upward
 * across 90 degrees, [r] long, as an SVG path.
 */
export function wedgePath(cx: number, cy: number, r: number): string {
  if (r <= 0) return ''
  const d = r * Math.SQRT1_2
  const f = (v: number) => Math.round(v * 100) / 100
  return `M${f(cx)} ${f(cy)}L${f(cx - d)} ${f(cy - d)}A${f(r)} ${f(r)} 0 0 1 ${f(cx + d)} ${f(cy - d)}Z`
}

/** The heights of the mobile signal's four bars, as shares of the icon, shortest first. */
export const CELL_BARS = [0.3, 0.53, 0.76, 1] as const
