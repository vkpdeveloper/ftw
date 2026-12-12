import type { TouchPhase } from './protocol'

/** `hello.features` name of a phone that takes control.pinch (Android 8+, with control on). */
export const PINCH_FEATURE = 'pinch'

/** Points one part of a pinch may carry: the phone keeps no more. */
export const MAX_PINCH_POINTS = 400

/**
 * The control.pinch event for a move or release from the phone screen
 * window, or null for one that is not well formed. Its path is flat
 * `[ax, ay, bx, by, t, ...]`. The press is a request and goes the usual way;
 * this is what follows it, sent with no answer.
 */
export function pinchEvent(phase: unknown, path: unknown): { t: 'control.pinch'; phase: Exclude<TouchPhase, 'down'>; path: number[] } | null {
  if (phase !== 'move' && phase !== 'up' && phase !== 'cancel') return null
  if (!Array.isArray(path) || path.length % 5 !== 0 || path.length > MAX_PINCH_POINTS * 5) return null
  if (!path.every((n) => typeof n === 'number' && Number.isFinite(n))) return null
  return { t: 'control.pinch', phase, path: path as number[] }
}
