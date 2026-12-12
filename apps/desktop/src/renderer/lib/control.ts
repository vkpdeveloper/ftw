import { unturnPoint, type Turn } from '../../shared/mirrorframe'
import type { ControlKey, ControlNav, TouchPhase } from '../../shared/protocol'

/** A point on the mirror, 0..1 of the frame, and ms since the press began. */
export interface TouchPoint {
  x: number
  y: number
  t: number
}

/** Where a pointer is on the mirrored frame, 0..1 each way, clamped to it. */
export function framePoint(clientX: number, clientY: number, rect: { left: number; top: number; width: number; height: number }) {
  const clamp = (v: number) => Math.min(1, Math.max(0, v))
  return { x: clamp((clientX - rect.left) / rect.width), y: clamp((clientY - rect.top) / rect.height) }
}

/**
 * Where a pointer on the screen as shown is on the phone's frame (0..1 each
 * way), undoing a manual clockwise [turn] of the picture. [rect] is the
 * screen's box as shown.
 */
export function screenPoint(clientX: number, clientY: number, rect: { left: number; top: number; width: number; height: number }, turn: Turn) {
  const p = framePoint(clientX, clientY, rect)
  return unturnPoint(p.x, p.y, turn)
}

/** A path drawn on the screen as shown, on the phone's frame. */
export function unturnPath(points: TouchPoint[], turn: Turn): TouchPoint[] {
  return points.map((p) => ({ ...unturnPoint(p.x, p.y, turn), t: p.t }))
}

/** The flat x, y, t list control.gesture takes, rounded so the message stays small. */
export function flatPath(points: TouchPoint[]): number[] {
  return points.flatMap((p) => [Math.round(p.x * 10_000) / 10_000, Math.round(p.y * 10_000) / 10_000, Math.max(0, Math.round(p.t))])
}

/**
 * A scroll of the wheel as a swipe on the phone, starting at [at]. Content
 * follows the wheel the way it does on the computer: wheel down moves the
 * page up, so the finger moves up. Long scrolls are capped to most of the
 * frame so one notch never flings past everything.
 */
export function wheelSwipe(at: { x: number; y: number }, deltaX: number, deltaY: number, frame: { width: number; height: number }): TouchPoint[] {
  const cap = 0.45
  const dy = Math.max(-cap, Math.min(cap, (deltaY * 0.8) / frame.height))
  const dx = Math.max(-cap, Math.min(cap, (deltaX * 0.8) / frame.width))
  const steps = 6
  const ms = 220
  // Start far enough from the edge that the swipe fits; the phone clamps the rest.
  const sx = Math.min(1 - Math.max(0, -dx), Math.max(Math.max(0, dx), at.x))
  const sy = Math.min(1 - Math.max(0, -dy), Math.max(Math.max(0, dy), at.y))
  return Array.from({ length: steps + 1 }, (_, i) => ({ x: sx - (dx * i) / steps, y: sy - (dy * i) / steps, t: (ms * i) / steps }))
}

/**
 * The least a wheel swipe moves, as a share of the frame along its way. A
 * shorter one would be a tap on the phone (it moves less than a finger may
 * while tapping), so a gentle scroll gathers until it is this long instead.
 */
export const WHEEL_MIN = 0.035

/** Whether a gathered wheel movement is long enough to go as a swipe; see [WHEEL_MIN]. */
export function wheelMoves(batch: { dx: number; dy: number }, frame: { width: number; height: number }): boolean {
  if (frame.width <= 0 || frame.height <= 0) return false
  return Math.max(Math.abs((batch.dx * 0.8) / frame.width), Math.abs((batch.dy * 0.8) / frame.height)) >= WHEEL_MIN
}

/** Wheel movement gathered for one swipe on the phone, and where it began. */
export interface WheelBatch {
  dx: number
  dy: number
  at: { x: number; y: number }
}

/**
 * The wheel as swipes on the phone, one at a time: steps gather for [delayMs],
 * then go as one swipe, and steps that come while a swipe plays on the phone
 * join the next one instead of cutting it off. [fire] resolves once the phone
 * has played the swipe. A gathering too short to be a swipe ([moves] says)
 * waits for more, and is let go after [staleMs] without any.
 */
export class WheelGather {
  private batch: WheelBatch | null = null
  private timer: ReturnType<typeof setTimeout> | null = null
  private stale: ReturnType<typeof setTimeout> | null = null
  private busy = false

  constructor(
    private readonly fire: (batch: WheelBatch) => Promise<unknown>,
    private readonly delayMs = 50,
    private readonly moves: (batch: WheelBatch) => boolean = () => true,
    private readonly staleMs = 400,
  ) {}

  add(dx: number, dy: number, at: { x: number; y: number }): void {
    if (this.stale) clearTimeout(this.stale)
    this.stale = null
    if (this.batch) {
      this.batch.dx += dx
      this.batch.dy += dy
    } else {
      this.batch = { dx, dy, at }
    }
    if (!this.timer && !this.busy) this.timer = setTimeout(() => this.flush(), this.delayMs)
  }

  /** Drops what was gathered and not sent. */
  clear(): void {
    if (this.timer) clearTimeout(this.timer)
    if (this.stale) clearTimeout(this.stale)
    this.timer = null
    this.stale = null
    this.batch = null
  }

  private flush(): void {
    this.timer = null
    if (this.busy) return
    const batch = this.batch
    if (batch && (batch.dx !== 0 || batch.dy !== 0) && !this.moves(batch)) {
      // Too short to be a swipe: it waits for more, or goes.
      this.stale = setTimeout(() => {
        this.stale = null
        this.batch = null
      }, this.staleMs)
      return
    }
    this.batch = null
    if (!batch || (batch.dx === 0 && batch.dy === 0)) return
    this.busy = true
    void this.fire(batch)
      .catch(() => {})
      .finally(() => {
        this.busy = false
        if (this.batch && !this.timer) this.flush()
      })
  }
}

/** While the button is held still, the phone hears this often that the finger is still down; it lifts a finger it has not heard of for 3 s. */
export const TOUCH_KEEPALIVE_MS = 1000

/**
 * One touch on the phone sent as it happens (phones whose screen.start reply
 * has `touch: true`): the press as the button goes down, each move as the
 * pointer moves, the release as it comes up. Points are on the phone's frame
 * with ms since the press; a point where the finger already is goes nowhere.
 * [send] carries each part to the phone in order.
 */
export class TouchStream {
  private last: [number, number] | null = null
  private lastSent = 0
  private timer: ReturnType<typeof setInterval> | null = null

  constructor(
    private readonly send: (phase: TouchPhase, path: number[]) => void,
    private readonly keepAliveMs = TOUCH_KEEPALIVE_MS,
    private readonly now: () => number = () => performance.now(),
  ) {}

  /** A finger is down on the phone. */
  get active(): boolean {
    return this.last !== null
  }

  down(p: TouchPoint): void {
    if (this.last) this.cancel()
    const path = flatPath([{ ...p, t: 0 }])
    this.last = [path[0], path[1]]
    this.out('down', path)
    this.timer = setInterval(() => {
      if (this.last && this.now() - this.lastSent >= this.keepAliveMs * 0.9) this.out('move', [])
    }, this.keepAliveMs)
  }

  move(points: TouchPoint[]): void {
    if (!this.last) return
    const path = this.fresh(points)
    if (path.length) this.out('move', path)
  }

  /** The button came up, at [p] when the window saw where. */
  up(p?: TouchPoint): void {
    if (!this.last) return
    const path = p ? this.fresh([p]) : []
    this.end()
    this.out('up', path)
  }

  /** The window lost the pointer: the finger lifts where it is. */
  cancel(): void {
    if (!this.last) return
    this.end()
    this.out('cancel', [])
  }

  private fresh(points: TouchPoint[]): number[] {
    const out: number[] = []
    for (const [x, y, t] of chunks(flatPath(points))) {
      if (this.last && this.last[0] === x && this.last[1] === y) continue
      this.last = [x, y]
      out.push(x, y, t)
    }
    return out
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

function* chunks(flat: number[]): Generator<[number, number, number]> {
  for (let i = 0; i + 2 < flat.length; i += 3) yield [flat[i], flat[i + 1], flat[i + 2]]
}

/**
 * Parts of touches in order behind the requests before them: a press waits
 * while earlier input is still being answered (so a tap never overtakes the
 * text typed before it), and the parts after it wait with it. Otherwise each
 * part goes at once, with no answer awaited.
 */
export class TouchOrder {
  private held: (() => void)[] | null = null

  constructor(
    /** Earlier input not answered yet. */
    private readonly busy: () => boolean,
    /** Runs [go] once earlier input is answered. */
    private readonly after: (go: () => void) => void,
  ) {}

  push(phase: TouchPhase, go: () => void): void {
    if (this.held) {
      this.held.push(go)
      return
    }
    if (phase !== 'down' || !this.busy()) return go()
    const held = [go]
    this.held = held
    this.after(() => {
      if (this.held === held) this.held = null
      for (const part of held) part()
    })
  }
}

export type KeyAction = { kind: 'key'; key: ControlKey } | { kind: 'nav'; action: ControlNav } | { kind: 'text'; text: string } | { kind: 'paste' }

/** What a key pressed in the mirror window does on the phone, or null to leave it to the computer. */
export function keyAction(e: { key: string; ctrlKey: boolean; metaKey: boolean; altKey: boolean }, mac: boolean): KeyAction | null {
  // Ctrl+Alt is AltGr on Windows and Linux keyboards, which types characters.
  const altGr = !mac && e.ctrlKey && e.altKey
  const command = mac ? e.metaKey : e.ctrlKey && !altGr
  if (command) {
    switch (e.key.toLowerCase()) {
      case 'a':
        return { kind: 'key', key: 'select_all' }
      case 'c':
        return { kind: 'key', key: 'copy' }
      case 'x':
        return { kind: 'key', key: 'cut' }
      case 'v':
        return { kind: 'paste' }
      default:
        return null
    }
  }
  if ((e.ctrlKey && !altGr) || e.metaKey) return null
  const keys: Record<string, ControlKey> = {
    Backspace: 'backspace',
    Delete: 'delete',
    Enter: 'enter',
    Tab: 'tab',
    ArrowLeft: 'left',
    ArrowRight: 'right',
    ArrowUp: 'up',
    ArrowDown: 'down',
    Home: 'home',
    End: 'end',
  }
  if (keys[e.key]) return { kind: 'key', key: keys[e.key] }
  if (e.key === 'Escape') return { kind: 'nav', action: 'back' }
  // One printable character, space included; dead keys and names like "Shift" are longer.
  if ([...e.key].length === 1) return { kind: 'text', text: e.key }
  return null
}

/** A held volume key: the first repeat after this many ms, like a phone's own key. */
export const HOLD_FIRST = 400
/** Then one step every this many ms. */
export const HOLD_EVERY = 140
/** At most this many repeats from one press, so a release the window never saw can't run on. */
export const HOLD_MAX = 40

/** The wait before repeat number [repeats] (0 for the first) of a held key, or null once it has repeated enough. */
export function holdDelay(repeats: number): number | null {
  if (!Number.isFinite(repeats) || repeats < 0 || repeats >= HOLD_MAX) return null
  return repeats === 0 ? HOLD_FIRST : HOLD_EVERY
}
