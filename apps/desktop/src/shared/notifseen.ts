import type { Notif } from './protocol'

/**
 * The Notifications dot in the dock: only for notifications that would have
 * made a sound (not silent, not held by the phone's Do not disturb) and that
 * came after the last visit to the Notifications page. Ongoing ones never
 * reach the computer at all.
 */
export function hasNewNotifs(items: readonly Pick<Notif, 'time' | 'silent' | 'dndSilenced'>[], seenAt: number): boolean {
  return items.some((item) => !item.silent && !item.dndSilenced && item.time > seenAt)
}

/**
 * The mark a visit leaves: now, or the newest notification's time if the
 * phone's clock runs ahead, so what was on the page then never brings the dot back.
 */
export function seenMark(items: readonly Pick<Notif, 'time'>[], now: number): number {
  return items.reduce((mark, item) => Math.max(mark, item.time), now)
}

/** A stored mark, read back: a finite number, else 0 (everything counts as new). */
export function readSeenMark(raw: string | null): number {
  const value = Number(raw)
  return raw !== null && Number.isFinite(value) && value > 0 ? value : 0
}
