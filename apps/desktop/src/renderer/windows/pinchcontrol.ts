import type { Turn } from '../../shared/mirrorframe'
import type { TouchPhase } from '../../shared/protocol'
import { mirrorFingers, PinchStream, toFrame, WheelPinch, type Box, type Fingers, type Spot } from '../lib/pinch'
import { TouchMark } from './touchmark'

/**
 * Pinch on the phone's screen from the mirror: a trackpad pinch (wheel
 * events with ctrl held) around the pointer, or Alt (Option) and drag with a
 * mouse, one finger at the pointer and the other mirrored across the
 * screen's centre. Both go to the phone as they happen ([PinchStream]); two
 * dots show where the fingers are. [screen] is the screen's box as shown,
 * [turn] the manual turn of the picture.
 */
export class PinchControl {
  private readonly stream: PinchStream
  private readonly wheel: WheelPinch
  private marks: [TouchMark, TouchMark] | null = null
  /** The pointer of an Alt-drag pinch, while its button is down. */
  private dragging: number | null = null

  constructor(
    private readonly screen: () => HTMLElement | null,
    private readonly turn: () => Turn,
    send: (phase: TouchPhase, path: number[]) => void,
  ) {
    this.stream = new PinchStream(send)
    this.wheel = new WheelPinch((phase, fingers) => this.place(phase, fingers))
  }

  /** A pinch is going: its fingers are down on the phone, or about to be. */
  get active(): boolean {
    return this.stream.active || this.wheel.active || this.dragging !== null
  }

  /** Draws the dots in [el] (the screen's box), or takes them away with null. */
  show(el: HTMLElement | null): void {
    this.marks?.forEach((m) => m.remove())
    this.marks = el ? [new TouchMark(el), new TouchMark(el)] : null
  }

  /** One wheel event with ctrl held on the screen: a step of a trackpad pinch. */
  wheelAt(e: { clientX: number; clientY: number; deltaY: number; deltaMode: number }): void {
    if (this.dragging !== null) return
    const at = this.spot(e)
    if (at) this.wheel.add(e.deltaY, e.deltaMode, at.spot, at.box)
  }

  /** Alt and press: the mouse's pinch starts. */
  dragStart(e: { pointerId: number; clientX: number; clientY: number }): void {
    this.end()
    const at = this.spot(e)
    if (!at) return
    this.dragging = e.pointerId
    this.place('down', mirrorFingers(at.spot, at.box))
  }

  /** The pointer moved; false when it is not the mouse's pinch. */
  dragMove(e: { pointerId: number; clientX: number; clientY: number }): boolean {
    if (this.dragging !== e.pointerId) return false
    const at = this.spot(e)
    if (at) this.place('move', mirrorFingers(at.spot, at.box))
    return true
  }

  /** The button came up; false when it is not the mouse's pinch. */
  dragEnd(e: { pointerId: number; clientX: number; clientY: number }): boolean {
    if (this.dragging !== e.pointerId) return false
    this.dragging = null
    const at = this.spot(e)
    if (at) this.place('up', mirrorFingers(at.spot, at.box))
    else this.cancel()
    return true
  }

  /** Lifts the fingers of whatever pinch is going. */
  end(): void {
    this.wheel.end()
    this.dragging = null
    if (this.stream.active) this.stream.up()
    this.marks?.forEach((m) => m.up())
  }

  /** The window lost the pointer, or control ended: the fingers lift where they are. */
  cancel(): void {
    this.wheel.clear()
    this.dragging = null
    this.stream.cancel()
    this.marks?.forEach((m) => m.up())
  }

  private place(phase: 'down' | 'move' | 'up', fingers: Fingers): void {
    const el = this.screen()
    if (!el) return this.cancel()
    const r = el.getBoundingClientRect()
    const box: Box = { width: r.width, height: r.height }
    const turn = this.turn()
    const a = toFrame(fingers[0], box, turn)
    const b = toFrame(fingers[1], box, turn)
    if (phase === 'down') this.stream.down(a, b)
    else if (phase === 'move') this.stream.move(a, b)
    else this.stream.up(a, b)
    this.marks?.forEach((m, i) => {
      if (phase === 'down') m.down(fingers[i].x, fingers[i].y)
      else if (phase === 'move') m.move(fingers[i].x, fingers[i].y)
      else m.up()
    })
  }

  private spot(e: { clientX: number; clientY: number }): { spot: Spot; box: Box } | null {
    const el = this.screen()
    if (!el) return null
    const r = el.getBoundingClientRect()
    if (r.width <= 0 || r.height <= 0) return null
    return { spot: { x: e.clientX - r.left, y: e.clientY - r.top }, box: { width: r.width, height: r.height } }
  }
}
