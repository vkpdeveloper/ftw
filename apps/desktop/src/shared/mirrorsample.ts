// One small read of the mirrored picture, shared by the checks that look at
// it: whether it has gone fully black (blackframe.ts) and whether its top is
// a blank strip that needs a drawn status bar (statusbar.ts). Both shrinks
// are drawn on the GPU into one small canvas, one above the other, and come
// back in one read, at most twice a second and only when a new frame came
// in. Pure, so tests can run it.

import { blackSample } from './blackframe'
import type { Rect, Size } from './mirrorframe'
import { topSample } from './statusbar'

/** How often the picture is read while it shows, in ms: at most twice a second. */
export const READ_EVERY = 500

/** Where each shrink sits in the small canvas, and how much of it one read takes. */
export interface SampleLayout {
  /** The small canvas. */
  size: Size
  /** The whole picture, shrunk, for the black check. */
  whole: Rect
  /** The top of the picture, shrunk, for the status bar check; [from] is how many rows of the picture it covers. */
  top: Rect & { from: number; stripRows: number }
}

/** The small canvas for a picture of [frame] px: the top strip first, the whole picture under it. */
export function sampleLayout(frame: Size): SampleLayout {
  const whole = blackSample(frame)
  const { height: from, sample, stripRows } = topSample(frame)
  return {
    size: { width: Math.max(whole.width, sample.width), height: sample.height + whole.height },
    top: { x: 0, y: 0, width: sample.width, height: sample.height, from, stripRows },
    whole: { x: 0, y: sample.height, width: whole.width, height: whole.height },
  }
}

/** The rows of the small canvas one read takes: all of it when the top is wanted, else only the whole picture. */
export function readArea(layout: SampleLayout, top: boolean): Rect {
  if (top) return { x: 0, y: 0, width: layout.size.width, height: layout.size.height }
  return { ...layout.whole }
}

/**
 * The RGBA pixels of [box] out of [data], a read of [area] (in the same
 * canvas), packed row after row, so the checks can read them as their own
 * picture. Parts of [box] outside [area] come back as zeros.
 */
export function cropPixels(data: ArrayLike<number>, area: Rect, box: Rect): Uint8ClampedArray {
  const out = new Uint8ClampedArray(Math.max(0, box.width) * Math.max(0, box.height) * 4)
  for (let row = 0; row < box.height; row++) {
    const y = box.y + row - area.y
    if (y < 0 || y >= area.height) continue
    const x0 = Math.max(box.x, area.x)
    const x1 = Math.min(box.x + box.width, area.x + area.width)
    if (x1 <= x0) continue
    const from = (y * area.width + (x0 - area.x)) * 4
    const to = (row * box.width + (x0 - box.x)) * 4
    const n = (x1 - x0) * 4
    if (data instanceof Uint8ClampedArray) out.set(data.subarray(from, from + n), to)
    else for (let i = 0; i < n; i++) out[to + i] = data[from + i] ?? 0
  }
  return out
}
