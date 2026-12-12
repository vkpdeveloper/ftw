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

/** Pixels one line of a line-mode wheel counts as (some mice on Linux). */
export const WHEEL_LINE = 40

/**
 * How far a wheel event scrolls, in pixels of the screen as shown ([box]),
 * whatever unit it came in: lines, pages or pixels. Shift with a vertical
 * wheel scrolls sideways off the Mac, as it does in pages there.
 */
export function wheelPixels(
  e: { deltaX: number; deltaY: number; deltaMode: number; shiftKey?: boolean },
  box: { width: number; height: number },
  mac: boolean,
): { dx: number; dy: number } {
  const unitX = e.deltaMode === 1 ? WHEEL_LINE : e.deltaMode === 2 ? box.width : 1
  const unitY = e.deltaMode === 1 ? WHEEL_LINE : e.deltaMode === 2 ? box.height : 1
  const dx = e.deltaX * unitX
  const dy = e.deltaY * unitY
  if (!mac && e.shiftKey && dx === 0) return { dx: dy, dy: 0 }
  return { dx, dy }
}

/** A wheel finger stays this far in from each edge of the screen, clear of the phone's edge gestures (back from the sides, home from the bottom). */
export const WHEEL_EDGE = 0.08
/** A wheel finger goes down with at least this much of the screen ahead of it, moving off the pointer as far as it must. */
export const WHEEL_ROOM = 0.4
/** The wheel has stopped once nothing came for this long, and the finger lifts. */
export const WHEEL_IDLE_MS = 70
/** The finger lifts with the speed the wheel had over its last this many ms. */
export const WHEEL_VELOCITY_MS = 50
/** A lift with speed moves on at that speed for this long first, so the phone measures it (it samples a stroke about every 16 ms). */
export const WHEEL_RELEASE_MS = 40
/** Slower than this (share of the screen a ms) at the end and the finger lifts still, with no fling on the phone. */
export const WHEEL_FLING_MIN = 0.25 / 1000
/** Wheel movement too short to put a finger down is let go after this long with no more. */
export const WHEEL_STALE_MS = 400

/** One finger on the phone, as [TouchStream] holds it; points on the screen as shown. */
export interface WheelFinger {
  down(p: TouchPoint): void
  move(points: TouchPoint[]): void
  up(p?: TouchPoint): void
  cancel(): void
}

type Pt = { x: number; y: number }
type Schedule = (run: () => void, ms: number) => () => void
const later: Schedule = (run, ms) => {
  const timer = setTimeout(run, ms)
  return () => clearTimeout(timer)
}

/**
 * The wheel as one finger dragging on the phone, for phones that hold a
 * finger (`touch: true`): the finger goes down once the wheel has moved far
 * enough not to be a tap ([WHEEL_MIN]), follows each wheel event as it comes,
 * and lifts once the wheel stops ([WHEEL_IDLE_MS]). Content follows the
 * wheel the way it does on the computer: wheel down moves the page up, so
 * the finger moves up, one pixel of the screen as shown for each pixel the
 * wheel scrolls. A scroll mostly along one axis stays on it, so a vertical
 * scroll never catches a sideways list on the way.
 *
 * The finger lifts with the speed the wheel had as it stopped. A touchpad's
 * momentum (macOS sends it as more wheel events, slowing down) is followed by
 * the finger like the rest, as wheel events cannot tell the two apart and
 * the computer's own momentum is what the hand expects; by its end the
 * wheel is slow and the finger lifts still. A wheel that stops while still
 * fast (a mouse wheel spun, a touchpad with no momentum) lifts the finger
 * moving at that speed, and the phone's own fling carries on.
 *
 * The finger stays [WHEEL_EDGE] in from the edges. Where the next step would
 * leave that, it lifts at the edge, still moving (the phone flings for a
 * moment), and goes down again with room ahead, which catches the fling and
 * drags on with no pause. [add] takes the wheel as a share of the screen as
 * shown, positive for scrolling down or right, the pointer on it, and the
 * event's time in ms.
 */
export class WheelDrag {
  private gathered: { dx: number; dy: number; since: number } | null = null
  private drag: {
    /** When the finger went down; points go with ms since. */
    start: number
    /** Where the finger is, and when it got there. */
    at: Pt
    t: number
    axis: 'x' | 'y' | null
    /** How far the finger has moved in all, with the time, for its speed (anchors left out). */
    travel: Pt
    trail: (Pt & { t: number })[]
  } | null = null
  private cancelTimer: (() => void) | null = null

  constructor(
    private readonly finger: WheelFinger,
    private readonly schedule: Schedule = later,
  ) {}

  /** A wheel finger is down on the phone. */
  get active(): boolean {
    return this.drag !== null
  }

  add(dx: number, dy: number, pointer: Pt, now: number): void {
    if (!Number.isFinite(dx) || !Number.isFinite(dy) || !Number.isFinite(now)) return
    this.wait(null)
    if (!this.drag) {
      const g = this.gathered ?? { dx: 0, dy: 0, since: now }
      g.dx += dx
      g.dy += dy
      this.gathered = g
      if (Math.max(Math.abs(g.dx), Math.abs(g.dy)) < WHEEL_MIN) {
        // Too short to be anything but a tap: it waits for more, or goes.
        this.wait(() => (this.gathered = null), WHEEL_STALE_MS)
        return
      }
      this.gathered = null
      const axis = Math.abs(g.dy) >= 2 * Math.abs(g.dx) ? 'y' : Math.abs(g.dx) >= 2 * Math.abs(g.dy) ? 'x' : null
      const d = onAxis(axis, -g.dx, -g.dy)
      // The gathered movement plays as one step, over about the time it took; its speed counts only from when it began.
      this.press(pointer, d, now - Math.min(48, Math.max(16, now - g.since)), axis, g.since)
      this.follow(d, pointer, now)
    } else {
      this.follow(onAxis(this.drag.axis, -dx, -dy), pointer, now)
    }
    this.wait(() => this.release(), WHEEL_IDLE_MS)
  }

  /** The wheel has stopped: the finger lifts, with the speed it had if fast enough to fling. */
  release(): void {
    this.wait(null)
    this.gathered = null
    const drag = this.drag
    if (!drag) return
    this.drag = null
    const v = trailSpeed(drag.trail)
    if (Math.hypot(v.x, v.y) < WHEEL_FLING_MIN) return this.finger.up()
    const ahead = { x: v.x * WHEEL_RELEASE_MS, y: v.y * WHEEL_RELEASE_MS }
    const s = reach(drag.at, ahead)
    this.finger.up({ x: drag.at.x + ahead.x * s, y: drag.at.y + ahead.y * s, t: drag.t - drag.start + WHEEL_RELEASE_MS * s })
  }

  /** A press or the end of control: the finger lifts where it is, and what was gathered goes. */
  cancel(): void {
    this.wait(null)
    this.gathered = null
    if (!this.drag) return
    this.drag = null
    this.finger.cancel()
  }

  private wait(run: (() => void) | null, ms = 0): void {
    this.cancelTimer?.()
    this.cancelTimer = null
    if (!run) return
    this.cancelTimer = this.schedule(() => {
      this.cancelTimer = null
      run()
    }, ms)
  }

  /** The finger goes down at [time] near [pointer], with room for [d] ahead; a first press measures its speed from [since]. */
  private press(pointer: Pt, d: Pt, time: number, axis: 'x' | 'y' | null, since = time): void {
    const at = { x: anchor(pointer.x, d.x), y: anchor(pointer.y, d.y) }
    const travel = this.drag?.travel ?? { x: 0, y: 0 }
    const trail = this.drag?.trail ?? [{ x: 0, y: 0, t: since }]
    this.drag = { start: time, at, t: time, axis, travel, trail }
    this.finger.down({ ...at, t: 0 })
  }

  /** The finger moves by [d], getting there at [now]; it lets go at an edge and goes down again as often as it takes. */
  private follow(d: Pt, pointer: Pt, now: number): void {
    let rest = { x: Math.max(-1, Math.min(1, d.x)), y: Math.max(-1, Math.min(1, d.y)) }
    const first = this.drag
    if (!first || (rest.x === 0 && rest.y === 0)) return
    first.travel = { x: first.travel.x + rest.x, y: first.travel.y + rest.y }
    // Kept a little while, one point for each time: where the finger was after everything up to then.
    first.trail = [...first.trail.filter((p) => p.t >= now - 2 * WHEEL_VELOCITY_MS && p.t !== now), { ...first.travel, t: now }]
    for (let i = 0; i < 8; i++) {
      const drag = this.drag
      if (!drag) return
      const s = reach(drag.at, rest)
      const t = drag.t + Math.max(0, now - drag.t) * s
      const to = { x: drag.at.x + rest.x * s, y: drag.at.y + rest.y * s }
      if (s >= 1) {
        this.finger.move([{ ...to, t: t - drag.start }])
        drag.at = to
        drag.t = t
        return
      }
      // The next step leaves the screen: let go at the edge, still moving, and go down again with room ahead.
      this.finger.up({ ...to, t: t - drag.start })
      rest = { x: rest.x * (1 - s), y: rest.y * (1 - s) }
      this.press(pointer, rest, t, drag.axis)
    }
  }
}

function onAxis(axis: 'x' | 'y' | null, x: number, y: number): Pt {
  return { x: axis === 'y' ? 0 : x, y: axis === 'x' ? 0 : y }
}

/** Where along one axis a wheel finger goes down: at the pointer, moved just enough to have [WHEEL_ROOM] ahead of a move of [d]. */
function anchor(p: number, d: number): number {
  const at = d < 0 ? Math.max(p, WHEEL_EDGE + WHEEL_ROOM) : d > 0 ? Math.min(p, 1 - WHEEL_EDGE - WHEEL_ROOM) : p
  return Math.min(1 - WHEEL_EDGE, Math.max(WHEEL_EDGE, at))
}

/** How much of a move by [d] from [at] (0..1) stays [WHEEL_EDGE] in from the edges. */
function reach(at: Pt, d: Pt): number {
  let s = 1
  for (const [p, v] of [
    [at.x, d.x],
    [at.y, d.y],
  ]) {
    if (v > 0) s = Math.min(s, (1 - WHEEL_EDGE - p) / v)
    else if (v < 0) s = Math.min(s, (p - WHEEL_EDGE) / -v)
  }
  return Math.max(0, Math.min(1, s))
}

/** The speed (share of the screen a ms) the finger had over the last [WHEEL_VELOCITY_MS] of [trail]; still when there is too little to tell. */
export function trailSpeed(trail: (Pt & { t: number })[]): Pt {
  const last = trail[trail.length - 1]
  const first = last && trail.find((p) => p.t >= last.t - WHEEL_VELOCITY_MS && p.t < last.t)
  if (!last || !first) return { x: 0, y: 0 }
  const ms = last.t - first.t
  return { x: (last.x - first.x) / ms, y: (last.y - first.y) / ms }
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
 * text typed before it), and the parts after it wait with it. Each press
 * waiting so takes its own place in line, so a second press waits for text
 * typed after the first. A press cancelled before it went out goes nowhere:
 * the phone never sees it. Otherwise each part goes at once, with no answer
 * awaited.
 */
export class TouchOrder {
  /** The latest press still waiting, and the parts after it. */
  private held: (() => void)[] | null = null

  constructor(
    /** Earlier input not answered yet. */
    private readonly busy: () => boolean,
    /** Runs [go] once earlier input is answered. */
    private readonly after: (go: () => void) => void,
  ) {}

  push(phase: TouchPhase, go: () => void): void {
    const held = this.held
    if (held && phase === 'cancel') {
      // Its press has not gone out: drop the whole touch rather than tap it down and up.
      held.length = 0
      this.held = null
      return
    }
    if (held && phase !== 'down') {
      held.push(go)
      return
    }
    // A press goes at once only with nothing before it still waiting, a press of its own included.
    if (phase !== 'down' || (!held && !this.busy())) return go()
    const parts = [go]
    this.held = parts
    this.after(() => {
      if (this.held === parts) this.held = null
      for (const part of parts) part()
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
