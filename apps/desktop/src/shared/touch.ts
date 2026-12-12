import type { TouchPhase } from './protocol'

/** Points one part of a touch may carry: the phone keeps no more. */
export const MAX_TOUCH_POINTS = 400

/**
 * The control.touch event for a move or release from the phone screen
 * window, or null for one that is not well formed. The press is a request
 * and goes the usual way; this is what follows it, sent with no answer.
 */
export function touchEvent(phase: unknown, path: unknown): { t: 'control.touch'; phase: Exclude<TouchPhase, 'down'>; path: number[] } | null {
  if (phase !== 'move' && phase !== 'up' && phase !== 'cancel') return null
  if (!Array.isArray(path) || path.length % 3 !== 0 || path.length > MAX_TOUCH_POINTS * 3) return null
  if (!path.every((n) => typeof n === 'number' && Number.isFinite(n))) return null
  return { t: 'control.touch', phase, path: path as number[] }
}
