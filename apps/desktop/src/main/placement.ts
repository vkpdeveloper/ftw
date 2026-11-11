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
