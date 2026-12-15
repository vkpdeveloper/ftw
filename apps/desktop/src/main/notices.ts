import type { PathKind } from '../shared/bridge'

/** Away at least this long before a reconnect is worth a notice. */
export const BACK_AFTER_MS = 60 * 60_000

export interface ConnectContext {
  /** This session came straight from pairing. */
  justPaired: boolean
  /** When the last session in this run ended; null when there was none. */
  awaySince: number | null
  /** Away periods that began before this (the computer slept) stay quiet. */
  quietBefore: number
  now: number
}

function timeOf(time: number, now: number): string {
  const date = new Date(time)
  const clock = date.toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' })
  if (date.toDateString() === new Date(now).toDateString()) return clock
  return `${date.toLocaleDateString([], { weekday: 'short' })} ${clock}`
}

/**
 * What to say when a phone connects. Phones drop and rejoin Wi-Fi all day and
 * the header dot already shows it, so only the first connect after pairing and
 * a return after an hour or more get a notice.
 */
export function connectNotice(name: string, path: PathKind | null, context: ConnectContext): { title: string; body: string } | null {
  if (context.justPaired) return { title: `${name} connected`, body: path === 'usb' ? 'Over the USB cable' : path === 'tailscale' ? 'Over Tailscale' : path === 'relay' ? 'Over the relay' : 'On the same Wi-Fi' }
  const away = backFrom(context)
  if (away === null) return null
  return { title: `${name} is back`, body: `Away since ${timeOf(away, context.now)}` }
}

/** When a long away that just ended began: an hour or more, while this computer was awake. Null for a short one. */
export function backFrom(context: ConnectContext): number | null {
  const away = context.awaySince
  if (context.justPaired || away === null || away < context.quietBefore || context.now - away < BACK_AFTER_MS) return null
  return away
}

/** The phone's battery is low at or under this, as a percent. */
export const BATTERY_LOW_AT = 15
/** A low battery is told again only after the phone climbs back to this. */
const LOW_AGAIN_AT = 20
/** A full charge is told again only after the phone drops to this. */
const FULL_AGAIN_AT = 95

/** Which battery moments can still be told: each once per crossing. */
export interface BatteryArmed {
  low: boolean
  full: boolean
}

export type BatteryMoment = 'low' | 'full'

/**
 * Follows the phone's battery from one status to the next and says when it
 * just crossed into low (unplugged, at or under 15%) or full (plugged in at
 * 100%). Each is told once, then waits until the level has moved well away,
 * so a battery that wavers around the line stays quiet. The first status
 * only sets the starting point: a phone that connects already low is not a
 * crossing.
 */
export function batteryMoment(armed: BatteryArmed | null, device: { battery: number | null; charging: boolean }): { armed: BatteryArmed | null; moment: BatteryMoment | null } {
  const level = typeof device.battery === 'number' && Number.isFinite(device.battery) ? Math.min(100, Math.max(0, Math.round(device.battery))) : null
  // A phone that can't read its battery says nothing yet, and sets no starting point.
  if (level === null) return { armed, moment: null }
  if (!armed) return { armed: { low: level > BATTERY_LOW_AT, full: level < 100 }, moment: null }
  const next = { ...armed }
  let moment: BatteryMoment | null = null
  if (next.low && !device.charging && level <= BATTERY_LOW_AT) {
    next.low = false
    moment = 'low'
  } else if (level >= LOW_AGAIN_AT) {
    next.low = true
  }
  if (next.full && device.charging && level >= 100) {
    next.full = false
    moment = 'full'
  } else if (level <= FULL_AGAIN_AT) {
    next.full = true
  }
  return { armed: next, moment }
}

/** What a battery moment says, with the phone's own name. */
export function batteryNotice(moment: BatteryMoment, name: string, level: number): string {
  return moment === 'low' ? `${name} is at ${Math.round(level)}%` : `${name} is charged`
}

/**
 * Said once, the first time the main window is closed: CalmOS keeps running
 * where its icon is, and is quit from there: the menu bar on a Mac, the
 * system tray elsewhere.
 */
export function stillRunningNotice(platform: NodeJS.Platform): { title: string; body: string } {
  const place = platform === 'darwin' ? 'the menu bar' : 'the system tray'
  return { title: `CalmOS is still running in ${place}`, body: 'Quit it from there.' }
}
