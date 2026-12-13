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
  if (context.justPaired) return { title: `${name} connected`, body: path === 'usb' ? 'Over the USB cable' : path === 'tailscale' ? 'Over Tailscale' : 'On the same Wi-Fi' }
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
