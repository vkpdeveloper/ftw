export interface Rect {
  x: number
  y: number
  width: number
  height: number
}

/**
 * A saved window rect is used again only when the middle of its top edge
 * (where it is grabbed to move) is on a screen that is still connected.
 * Otherwise the window opens centered, as it did before.
 */
export function restorable(saved: Rect | undefined, screens: Rect[]): Rect | undefined {
  if (!saved || saved.width <= 0 || saved.height <= 0) return undefined
  const grabX = saved.x + saved.width / 2
  const grabY = saved.y + 10
  const onScreen = screens.some((s) => grabX >= s.x && grabX < s.x + s.width && grabY >= s.y && grabY < s.y + s.height)
  return onScreen ? saved : undefined
}

/**
 * Where a corner window goes in [area]: top right, or bottom right on Windows,
 * where the system shows its own notifications.
 */
export function corner(area: Rect, width: number, height: number, bottom: boolean, margin = 0): { x: number; y: number } {
  const x = area.x + area.width - width - margin
  return { x, y: bottom ? area.y + area.height - height - margin : area.y + margin }
}

/**
 * The displays connected now, as one key: a laptop alone and the same laptop
 * with its external screen are two keys, so a window can sit where it was
 * last left in each. By bounds, which stay the same across restarts.
 */
export function screensKey(screens: Rect[]): string {
  return screens
    .map((s) => `${Math.round(s.x)},${Math.round(s.y)},${Math.round(s.width)}x${Math.round(s.height)}`)
    .sort()
    .join('|')
}

/** How many sets of displays a window remembers a place for; the oldest goes first. */
export const PLACES_KEPT = 8

/**
 * Where a window goes on the displays of [key]: where it was last left with
 * them, else where it was last left at all, either only while still on a
 * connected screen ([restorable]).
 */
export function placeFor(saved: unknown, key: string, last: Rect | undefined, screens: Rect[]): Rect | undefined {
  const byScreens = saved && typeof saved === 'object' ? (saved as Record<string, unknown>)[key] : undefined
  return restorable(isRect(byScreens) ? byScreens : undefined, screens) ?? restorable(last, screens)
}

/** [saved] with [place] for [key], newest last, keeping at most [kept]. */
export function withPlace(saved: unknown, key: string, place: Rect, kept = PLACES_KEPT): Record<string, Rect> {
  const entries = Object.entries(saved && typeof saved === 'object' ? (saved as Record<string, unknown>) : {}).filter(
    (entry): entry is [string, Rect] => entry[0] !== key && isRect(entry[1]),
  )
  entries.push([key, place])
  return Object.fromEntries(entries.slice(-kept))
}

function isRect(value: unknown): value is Rect {
  if (!value || typeof value !== 'object') return false
  const r = value as Record<string, unknown>
  return [r.x, r.y, r.width, r.height].every((n) => typeof n === 'number' && Number.isFinite(n))
}

/** A corner of the screen a small window sits in. */
export type Corner = 'top-left' | 'top-right' | 'bottom-left' | 'bottom-right'

export function isCorner(value: unknown): value is Corner {
  return value === 'top-left' || value === 'top-right' || value === 'bottom-left' || value === 'bottom-right'
}

/** The corner of [area] nearest the middle of [rect]: where a window was dragged to. */
export function nearestCorner(rect: Rect, area: Rect): Corner {
  const top = rect.y + rect.height / 2 < area.y + area.height / 2
  const left = rect.x + rect.width / 2 < area.x + area.width / 2
  return `${top ? 'top' : 'bottom'}-${left ? 'left' : 'right'}`
}

/** Where a [width] by [height] window goes in [which] corner of [area], [margin] in from its edges. */
export function inCorner(area: Rect, width: number, height: number, which: Corner, margin = 0): { x: number; y: number } {
  const x = which.endsWith('left') ? area.x + margin : area.x + area.width - width - margin
  const y = which.startsWith('top') ? area.y + margin : area.y + area.height - height - margin
  return { x, y }
}
