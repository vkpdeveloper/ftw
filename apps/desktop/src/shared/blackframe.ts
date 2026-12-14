// A picture gone fully black, and the last good one shown in its place.
// Some phones black out the whole screen capture while a notification drops
// down from the top, or while a window that keeps out of captures shows. The
// mirror then shows the last good picture over the black one for a while,
// as screen recorders do, and lets go the moment the picture comes back.
// The window reads a small copy of the picture a few times a second, never
// on each frame. Pure, so tests can run it.

import type { Size } from './mirrorframe'

/** A pixel at most this bright (0..255, on every channel) counts as black. */
export const BLACK_LEVEL = 10

/** The picture is read this long, at most, on its long side, in pixels: enough that thin text still shows. */
export const BLACK_SAMPLE_LONG = 256

/** A good picture is kept at most this often, in ms, and only when a new frame came in since the last copy. */
export const KEEP_EVERY = 1000

/** The kept picture stands in for a black one for at most this long, in ms; after that the black shows. */
export const HOLD_MAX_MS = 15000

/** The size a frame of [frame] px is read at: the whole frame, smaller, in its own shape. */
export function blackSample(frame: Size): Size {
  const long = Math.max(1, frame.width, frame.height)
  const k = Math.min(1, BLACK_SAMPLE_LONG / long)
  return { width: Math.max(1, Math.round(frame.width * k)), height: Math.max(1, Math.round(frame.height * k)) }
}

/** Whether every pixel of RGBA [data], [width] by [height], is black. Nothing to read is not black. */
export function isBlack(data: ArrayLike<number>, width: number, height: number, level = BLACK_LEVEL): boolean {
  const n = Math.min(Math.max(0, width * height), Math.floor(data.length / 4))
  if (n === 0) return false
  for (let i = 0; i < n; i++) {
    const at = i * 4
    if (data[at] > level || data[at + 1] > level || data[at + 2] > level) return false
  }
  return true
}

/** What the window shows of the picture: whether it is black now, and whether a kept picture stands in for it. */
export interface PictureState {
  black: boolean
  held: boolean
}

export const CLEAR_PICTURE: PictureState = { black: false, held: false }

/** What to do after a reading: copy the picture as the kept one, and show the kept one over it. */
export interface HoldStep {
  keep: boolean
  hold: boolean
}

const sameSize = (a: Size, b: Size) => a.width === b.width && a.height === b.height

/**
 * When to keep a copy of the picture and when to show it, from readings
 * over time. A good picture is kept now and then. Once the picture goes
 * black the kept one shows over it, for up to [HOLD_MAX_MS], and stops at
 * the first good reading. Nothing shows before the first good picture, and
 * a kept picture of another size (the phone turned, or the stream changed
 * size) is dropped. Once kept, a picture is copied again only after a new
 * frame came in ([fresh]), so a still screen is not copied over and over.
 */
export class FrameHold {
  private kept: Size | null = null
  private keptAt = 0
  private blackSince: number | null = null
  /** A good frame came in that the kept picture is older than. */
  private newer = false

  push(black: boolean, size: Size, at: number, fresh = true): HoldStep {
    if (this.kept && !sameSize(this.kept, size)) this.kept = null
    if (!black) {
      this.blackSince = null
      if (fresh) this.newer = true
      const keep = !this.kept || (this.newer && at - this.keptAt >= KEEP_EVERY)
      if (keep) {
        this.kept = { width: size.width, height: size.height }
        this.keptAt = at
        this.newer = false
      }
      return { keep, hold: false }
    }
    this.blackSince ??= at
    return { keep: false, hold: this.kept !== null && at - this.blackSince < HOLD_MAX_MS }
  }

  /** Forgets the kept picture, as when it could not be copied. */
  drop() {
    this.kept = null
  }

  reset() {
    this.kept = null
    this.keptAt = 0
    this.blackSince = null
    this.newer = false
  }
}
