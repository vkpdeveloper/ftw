import { unturnPoint, type Turn } from '../../shared/mirrorframe'
import type { TouchPhase } from '../../shared/protocol'

/**
 * Pinch on the phone from the computer: two fingers that move apart or
 * together on the phone's screen (control.pinch). A trackpad pinch arrives
 * as wheel events with ctrl held ([WheelPinch]); with a mouse, Alt (Option)
 * and drag places one finger at the pointer and the other mirrored across
 * the screen's centre ([mirrorFingers]), as phone emulators do.
 *
 * Fingers are worked out on the screen as shown, in its CSS px, and only
 * turned back onto the phone's frame ([toFrame]) on their way out.
 */

/** A point on the screen as shown, in CSS px from its top left. */
export interface Spot {
  x: number
  y: number
}

/** The screen as shown, in CSS px. */
export interface Box {
  width: number
  height: number
}

/** Two fingers, in the order they went down. */
export type Fingers = [Spot, Spot]

/** Room kept free at each side of the screen, as a share of that side, so a finger stays off the phone's edge swipes. */
export const PINCH_MARGIN = 0.04
/**
 * The closest the fingers of a trackpad pinch come, as a share of the
 * screen's diagonal. Android's own pinch only scales while the fingers are
 * some 27 mm apart, about a fifth of a phone's diagonal.
 */
export const PINCH_MIN_SPAN = 0.2
/** The closest the mouse's fingers come, as a share of the diagonal. */
export const MIRROR_MIN_SPAN = 0.08
/** How far apart a pinch starts, as a share of the diagonal: closer for zooming in, so there is room to spread. */
export const PINCH_START_IN = 0.3
/** ... and further apart for zooming out, so there is room to close. */
export const PINCH_START_OUT = 0.8
/** The most one wheel event scales, as wheel pixels: a mouse notch with ctrl held is one large step, a trackpad sends many small ones. */
export const PINCH_MAX_STEP = 30
/** A trackpad pinch ends this long after its last wheel event, and the fingers lift. */
export const PINCH_IDLE_MS = 250
/** While the fingers are held still, the phone hears this often that they are still down; it lifts them after 3 s without. */
export const PINCH_KEEPALIVE_MS = 1000

const clamp = (v: number, lo: number, hi: number) => Math.min(hi, Math.max(lo, v))

/** The diagonal of [box]. */
export function diagonal(box: Box): number {
  return Math.hypot(box.width, box.height)
}

/**
 * How much one ctrl+wheel event scales the pinch: more than 1 spreads the
 * fingers (zoom in). Chromium sends a trackpad pinch as deltaY = -100 ln(scale);
 * line and page wheels are counted in pixels first, and each step is capped.
 */
export function pinchScale(deltaY: number, deltaMode = 0): number {
  if (!Number.isFinite(deltaY)) return 1
  const px = deltaMode === 1 ? deltaY * 40 : deltaMode === 2 ? deltaY * 800 : deltaY
  return Math.exp(-clamp(px, -PINCH_MAX_STEP, PINCH_MAX_STEP) / 100)
}

/** The span (px) between the fingers kept to what fits: no closer than [PINCH_MIN_SPAN], no wider than the screen within its margins. */
export function pinchSpan(span: number, box: Box): number {
  const most = diagonal(box) * (1 - 2 * PINCH_MARGIN)
  const least = Math.min(most, diagonal(box) * PINCH_MIN_SPAN)
  return clamp(Number.isFinite(span) ? span : least, least, most)
}

/**
 * Two fingers [span] px apart, centred on [center], along the screen's
 * diagonal (the longest line it has), both inside the screen's margins.
 * Near an edge the pair slides inward as a whole, so the span is kept.
 */
export function pinchFingers(center: Spot, span: number, box: Box): Fingers {
  const d = diagonal(box)
  if (d <= 0) return [{ ...center }, { ...center }]
  const half = pinchSpan(span, box) / 2
  const ux = box.width / d
  const uy = box.height / d
  let cx = center.x
  let cy = center.y
  // The pair spans this much each way; its centre stays where that fits inside the margins.
  const loX = box.width * PINCH_MARGIN + half * ux
  const hiX = box.width * (1 - PINCH_MARGIN) - half * ux
  const loY = box.height * PINCH_MARGIN + half * uy
  const hiY = box.height * (1 - PINCH_MARGIN) - half * uy
  cx = loX <= hiX ? clamp(cx, loX, hiX) : box.width / 2
  cy = loY <= hiY ? clamp(cy, loY, hiY) : box.height / 2
  return [
    { x: cx - half * ux, y: cy - half * uy },
    { x: cx + half * ux, y: cy + half * uy },
  ]
}

/**
 * The mouse's pinch: one finger at [pointer] and the other mirrored across
 * the screen's centre, so dragging out from the centre spreads them and
 * dragging in closes them. Kept on the screen, and never so close that the
 * phone takes them for one finger.
 */
export function mirrorFingers(pointer: Spot, box: Box): Fingers {
  const cx = box.width / 2
  const cy = box.height / 2
  let x = clamp(pointer.x, 0, box.width) - cx
  let y = clamp(pointer.y, 0, box.height) - cy
  const least = (diagonal(box) * MIRROR_MIN_SPAN) / 2
  const len = Math.hypot(x, y)
  if (len < least) {
    // Too near the centre: the fingers move apart along the pointer's way (or the diagonal, right at the centre).
    const d = diagonal(box) || 1
    const [ux, uy] = len > 0 ? [x / len, y / len] : [box.width / d, box.height / d]
    x = ux * least
    y = uy * least
  }
  return [
    { x: cx + x, y: cy + y },
    { x: cx - x, y: cy - y },
  ]
}

/** A spot on the screen as shown, on the phone's frame (0..1 each way), with a manual [turn] undone. */
export function toFrame(p: Spot, box: Box, turn: Turn): { x: number; y: number } {
  if (box.width <= 0 || box.height <= 0) return { x: 0.5, y: 0.5 }
  return unturnPoint(clamp(p.x / box.width, 0, 1), clamp(p.y / box.height, 0, 1), turn)
}

const round = (v: number) => Math.round(v * 10_000) / 10_000

/**
 * One pinch on the phone sent as it happens (control.pinch, phones whose
 * hello lists `pinch`): both fingers down, each move of either, both up.
 * Fingers are on the phone's frame, 0..1; each part's path is flat
 * `[ax, ay, bx, by, t]`, t ms since the press. A move to where the fingers
 * already are goes nowhere. [send] carries each part to the phone in order.
 */
export class PinchStream {
  private last: number[] | null = null
  private start = 0
  private lastSent = 0
  private timer: ReturnType<typeof setInterval> | null = null

  constructor(
    private readonly send: (phase: TouchPhase, path: number[]) => void,
    private readonly keepAliveMs = PINCH_KEEPALIVE_MS,
    private readonly now: () => number = () => performance.now(),
  ) {}

  /** Two fingers are down on the phone. */
  get active(): boolean {
    return this.last !== null
  }

  down(a: { x: number; y: number }, b: { x: number; y: number }): void {
    if (this.last) this.cancel()
    this.start = this.now()
    this.last = [round(a.x), round(a.y), round(b.x), round(b.y)]
    this.out('down', [...this.last, 0])
    this.timer = setInterval(() => {
      if (this.last && this.now() - this.lastSent >= this.keepAliveMs * 0.9) this.out('move', [])
    }, this.keepAliveMs)
  }

  move(a: { x: number; y: number }, b: { x: number; y: number }): void {
    const path = this.fresh(a, b)
    if (path.length) this.out('move', path)
  }

  /** Both fingers lift, from where [a] and [b] say if given. */
  up(a?: { x: number; y: number }, b?: { x: number; y: number }): void {
    if (!this.last) return
    const path = a && b ? this.fresh(a, b) : []
    this.end()
    this.out('up', path)
  }

  /** The window lost the pointer: both fingers lift where they are. */
  cancel(): void {
    if (!this.last) return
    this.end()
    this.out('cancel', [])
  }

  private fresh(a: { x: number; y: number }, b: { x: number; y: number }): number[] {
    if (!this.last) return []
    const next = [round(a.x), round(a.y), round(b.x), round(b.y)]
    if (next.every((v, i) => v === this.last?.[i])) return []
    this.last = next
    return [...next, Math.max(0, Math.round(this.now() - this.start))]
  }

  private end(): void {
    this.last = null
    if (this.timer) clearInterval(this.timer)
    this.timer = null
  }

  private out(phase: TouchPhase, path: number[]): void {
    this.lastSent = this.now()
    this.send(phase, path)
  }
}

/**
 * A trackpad pinch, which Chromium sends as wheel events with ctrl held:
 * the first puts two fingers down around the pointer, each one after moves
 * them apart or together, and the fingers lift once the events stop for
 * [idleMs]. [place] gets the fingers on the screen as shown for each part.
 */
export class WheelPinch {
  private center: Spot | null = null
  private box: Box | null = null
  private span = 0
  private fingers: Fingers | null = null
  private timer: ReturnType<typeof setTimeout> | null = null

  constructor(
    private readonly place: (phase: 'down' | 'move' | 'up', fingers: Fingers) => void,
    private readonly idleMs = PINCH_IDLE_MS,
  ) {}

  get active(): boolean {
    return this.center !== null
  }

  /** One ctrl+wheel event at [at] on the screen [box] as shown. */
  add(deltaY: number, deltaMode: number, at: Spot, box: Box): void {
    if (box.width <= 0 || box.height <= 0) return
    const scale = pinchScale(deltaY, deltaMode)
    if (!this.center || !this.box) {
      this.center = { x: clamp(at.x, 0, box.width), y: clamp(at.y, 0, box.height) }
      this.box = { ...box }
      this.span = pinchSpan(diagonal(box) * (scale < 1 ? PINCH_START_OUT : PINCH_START_IN), box)
      this.fingers = pinchFingers(this.center, this.span, box)
      this.place('down', this.fingers)
    }
    this.span = pinchSpan(this.span * scale, this.box)
    this.fingers = pinchFingers(this.center, this.span, this.box)
    this.place('move', this.fingers)
    if (this.timer) clearTimeout(this.timer)
    this.timer = setTimeout(() => this.end(), this.idleMs)
  }

  /** Lifts the fingers now, if a pinch is going. */
  end(): void {
    const fingers = this.fingers
    const going = this.active
    this.clear()
    if (going && fingers) this.place('up', fingers)
  }

  /** Forgets the pinch without lifting: the caller has let go already. */
  clear(): void {
    if (this.timer) clearTimeout(this.timer)
    this.timer = null
    this.center = null
    this.box = null
    this.fingers = null
  }
}
