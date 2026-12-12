import { describe, expect, test } from 'bun:test'
import {
  diagonal,
  MIRROR_MIN_SPAN,
  mirrorFingers,
  PINCH_MARGIN,
  PINCH_MIN_SPAN,
  PINCH_START_IN,
  PINCH_START_OUT,
  pinchFingers,
  pinchScale,
  pinchSpan,
  PinchStream,
  toFrame,
  WheelPinch,
  type Box,
  type Fingers,
} from '../src/renderer/lib/pinch'
import { MAX_PINCH_POINTS, pinchEvent } from '../src/shared/pinch'
import type { TouchPhase } from '../src/shared/protocol'

const box: Box = { width: 300, height: 650 }
const span = (f: Fingers) => Math.hypot(f[1].x - f[0].x, f[1].y - f[0].y)
const mid = (f: Fingers) => ({ x: (f[0].x + f[1].x) / 2, y: (f[0].y + f[1].y) / 2 })
const inside = (f: Fingers, b: Box, margin = PINCH_MARGIN) => {
  for (const p of f) {
    expect(p.x).toBeGreaterThanOrEqual(b.width * margin - 1e-9)
    expect(p.x).toBeLessThanOrEqual(b.width * (1 - margin) + 1e-9)
    expect(p.y).toBeGreaterThanOrEqual(b.height * margin - 1e-9)
    expect(p.y).toBeLessThanOrEqual(b.height * (1 - margin) + 1e-9)
  }
}
const wait = (ms: number) => new Promise((r) => setTimeout(r, ms))

describe('pinch math', () => {
  test('a trackpad pinch out zooms in, a pinch in zooms out, and a mouse notch is one capped step', () => {
    expect(pinchScale(-10)).toBeCloseTo(Math.exp(0.1))
    expect(pinchScale(10)).toBeCloseTo(Math.exp(-0.1))
    expect(pinchScale(0)).toBe(1)
    // A ctrl+wheel notch of 100 px scales no more than a capped step, either way.
    expect(pinchScale(100)).toBeCloseTo(pinchScale(30))
    expect(pinchScale(-100)).toBeCloseTo(pinchScale(-30))
    // Lines count as 40 px.
    expect(pinchScale(-0.25, 1)).toBeCloseTo(pinchScale(-10))
    expect(pinchScale(Number.NaN)).toBe(1)
  })

  test('two fingers sit around the centre at the span asked for, along the diagonal', () => {
    const f = pinchFingers({ x: 150, y: 325 }, 300, box)
    expect(span(f)).toBeCloseTo(300)
    expect(mid(f).x).toBeCloseTo(150)
    expect(mid(f).y).toBeCloseTo(325)
    // Along the screen's diagonal: the first finger up and to the left.
    expect(f[0].x).toBeLessThan(f[1].x)
    expect(f[0].y).toBeLessThan(f[1].y)
    inside(f, box)
  })

  test('the span stays between the least the phone scales at and what fits on the screen', () => {
    const d = diagonal(box)
    expect(pinchSpan(1, box)).toBeCloseTo(d * PINCH_MIN_SPAN)
    expect(pinchSpan(1e6, box)).toBeCloseTo(d * (1 - 2 * PINCH_MARGIN))
    expect(pinchSpan(Number.NaN, box)).toBeCloseTo(d * PINCH_MIN_SPAN)
    expect(span(pinchFingers({ x: 150, y: 325 }, 1e6, box))).toBeCloseTo(d * (1 - 2 * PINCH_MARGIN))
  })

  test('near an edge or a corner the pair slides inward and keeps its span', () => {
    for (const at of [
      { x: 0, y: 0 },
      { x: 300, y: 650 },
      { x: 5, y: 600 },
      { x: 290, y: 20 },
      { x: -50, y: 900 },
    ]) {
      for (const s of [10, 200, 400, 2000]) {
        const f = pinchFingers(at, s, box)
        inside(f, box)
        expect(span(f)).toBeCloseTo(pinchSpan(s, box))
      }
    }
  })

  test('a landscape screen works the same', () => {
    const wide = { width: 800, height: 360 }
    const f = pinchFingers({ x: 790, y: 10 }, 600, wide)
    inside(f, wide)
    expect(span(f)).toBeCloseTo(600)
  })

  test("the mouse's pinch puts one finger at the pointer and the other across the centre", () => {
    const f = mirrorFingers({ x: 250, y: 500 }, box)
    expect(f[0]).toEqual({ x: 250, y: 500 })
    expect(f[1]).toEqual({ x: 50, y: 150 })
    // Outside the screen (the button held past its edge), the pointer is kept on it.
    const out = mirrorFingers({ x: 400, y: -20 }, box)
    expect(out[0]).toEqual({ x: 300, y: 0 })
    expect(out[1]).toEqual({ x: 0, y: 650 })
  })

  test("the mouse's fingers never meet, even at the centre", () => {
    const least = diagonal(box) * MIRROR_MIN_SPAN
    const near = mirrorFingers({ x: 151, y: 325 }, box)
    expect(span(near)).toBeCloseTo(least)
    expect(near[0].x).toBeGreaterThan(near[1].x)
    expect(mid(near).x).toBeCloseTo(150)
    const centre = mirrorFingers({ x: 150, y: 325 }, box)
    expect(span(centre)).toBeCloseTo(least)
    inside(centre, box, 0)
  })

  test('fingers land on the phone frame with a manual turn undone', () => {
    expect(toFrame({ x: 150, y: 325 }, box, 0)).toEqual({ x: 0.5, y: 0.5 })
    // Shown turned a quarter clockwise: the top left as shown is the phone's bottom left.
    expect(toFrame({ x: 0, y: 0 }, { width: 650, height: 300 }, 90)).toEqual({ x: 0, y: 1 })
    expect(toFrame({ x: -10, y: 900 }, box, 0)).toEqual({ x: 0, y: 1 })
    expect(toFrame({ x: 1, y: 1 }, { width: 0, height: 0 }, 0)).toEqual({ x: 0.5, y: 0.5 })
  })
})

describe('pinch stream', () => {
  const make = () => {
    let clock = 0
    const sent: [TouchPhase, number[]][] = []
    const stream = new PinchStream((phase, path) => sent.push([phase, path]), 1000, () => clock)
    return { stream, sent, tick: (ms: number) => (clock += ms) }
  }

  test('both fingers go down together, move, and lift, with ms since the press', () => {
    const { stream, sent, tick } = make()
    stream.down({ x: 0.3, y: 0.4 }, { x: 0.7, y: 0.6 })
    expect(stream.active).toBe(true)
    tick(16)
    stream.move({ x: 0.25, y: 0.35 }, { x: 0.75, y: 0.65 })
    tick(16)
    stream.up()
    expect(stream.active).toBe(false)
    expect(sent).toEqual([
      ['down', [0.3, 0.4, 0.7, 0.6, 0]],
      ['move', [0.25, 0.35, 0.75, 0.65, 16]],
      ['up', []],
    ])
  })

  test('a move to where the fingers are sends nothing, and nothing goes with no fingers down', () => {
    const { stream, sent, tick } = make()
    stream.move({ x: 0.1, y: 0.1 }, { x: 0.2, y: 0.2 })
    stream.up()
    stream.cancel()
    expect(sent).toEqual([])
    stream.down({ x: 0.3, y: 0.4 }, { x: 0.7, y: 0.6 })
    tick(10)
    stream.move({ x: 0.30001, y: 0.4 }, { x: 0.7, y: 0.6 })
    expect(sent.length).toBe(1)
    stream.up({ x: 0.2, y: 0.4 }, { x: 0.7, y: 0.6 })
    expect(sent[1]).toEqual(['up', [0.2, 0.4, 0.7, 0.6, 10]])
  })

  test('a new press cancels the pinch still down', () => {
    const { stream, sent } = make()
    stream.down({ x: 0.3, y: 0.4 }, { x: 0.7, y: 0.6 })
    stream.down({ x: 0.1, y: 0.1 }, { x: 0.9, y: 0.9 })
    expect(sent.map((s) => s[0])).toEqual(['down', 'cancel', 'down'])
    stream.cancel()
  })

  test('held still, the phone keeps hearing that the fingers are down', async () => {
    let clock = 0
    const sent: [TouchPhase, number[]][] = []
    const stream = new PinchStream((phase, path) => sent.push([phase, path]), 20, () => clock)
    stream.down({ x: 0.3, y: 0.4 }, { x: 0.7, y: 0.6 })
    clock = 30
    await wait(30)
    stream.cancel()
    expect(sent.some(([phase, path]) => phase === 'move' && path.length === 0)).toBe(true)
    const count = sent.length
    await wait(40)
    expect(sent.length).toBe(count)
  })
})

describe('wheel pinch', () => {
  const record = () => {
    const parts: ['down' | 'move' | 'up', Fingers][] = []
    return { parts, place: (phase: 'down' | 'move' | 'up', f: Fingers) => parts.push([phase, f]) }
  }

  test('a pinch out starts close and spreads around the pointer; a pinch in starts wide and closes', () => {
    const out = record()
    const spread = new WheelPinch(out.place, 1000)
    spread.add(-10, 0, { x: 150, y: 325 }, box)
    spread.add(-10, 0, { x: 150, y: 325 }, box)
    expect(out.parts.map((p) => p[0])).toEqual(['down', 'move', 'move'])
    expect(span(out.parts[0][1])).toBeCloseTo(diagonal(box) * PINCH_START_IN)
    expect(span(out.parts[2][1])).toBeCloseTo(diagonal(box) * PINCH_START_IN * Math.exp(0.2))
    expect(mid(out.parts[2][1]).x).toBeCloseTo(150)
    spread.clear()

    const close = record()
    const pinch = new WheelPinch(close.place, 1000)
    pinch.add(10, 0, { x: 150, y: 325 }, box)
    expect(span(close.parts[0][1])).toBeCloseTo(diagonal(box) * PINCH_START_OUT)
    expect(span(close.parts[1][1])).toBeLessThan(span(close.parts[0][1]))
    pinch.clear()
  })

  test('the fingers stop at the edges of what fits, and turn back at once', () => {
    const r = record()
    const pinch = new WheelPinch(r.place, 1000)
    for (let i = 0; i < 100; i++) pinch.add(-30, 0, { x: 150, y: 325 }, box)
    const widest = span(r.parts[r.parts.length - 1][1])
    expect(widest).toBeCloseTo(pinchSpan(1e9, box))
    for (const [, f] of r.parts) inside(f, box)
    pinch.add(10, 0, { x: 150, y: 325 }, box)
    expect(span(r.parts[r.parts.length - 1][1])).toBeLessThan(widest)
    pinch.clear()
  })

  test('the fingers lift once the wheel rests, and the next pinch starts afresh', async () => {
    const r = record()
    const pinch = new WheelPinch(r.place, 20)
    pinch.add(-5, 0, { x: 100, y: 100 }, box)
    await wait(10)
    pinch.add(-5, 0, { x: 120, y: 120 }, box)
    expect(pinch.active).toBe(true)
    await wait(40)
    expect(pinch.active).toBe(false)
    expect(r.parts.map((p) => p[0])).toEqual(['down', 'move', 'move', 'up'])
    // The centre stayed where the pinch began.
    expect(mid(r.parts[2][1]).x).toBeCloseTo(mid(r.parts[0][1]).x)
    pinch.add(-5, 0, { x: 200, y: 400 }, box)
    expect(r.parts[4][0]).toBe('down')
    pinch.end()
    expect(r.parts[r.parts.length - 1][0]).toBe('up')
  })

  test('cleared, a pinch lifts nothing; ended twice, it lifts once', () => {
    const r = record()
    const pinch = new WheelPinch(r.place, 1000)
    pinch.add(-5, 0, { x: 100, y: 100 }, box)
    pinch.clear()
    pinch.end()
    expect(r.parts.map((p) => p[0])).toEqual(['down', 'move'])
    pinch.add(-5, 0, { x: 100, y: 100 }, box)
    pinch.end()
    pinch.end()
    expect(r.parts.filter((p) => p[0] === 'up').length).toBe(1)
  })

  test('a screen with no size takes no pinch', () => {
    const r = record()
    const pinch = new WheelPinch(r.place, 1000)
    pinch.add(-5, 0, { x: 0, y: 0 }, { width: 0, height: 0 })
    expect(r.parts).toEqual([])
    expect(pinch.active).toBe(false)
  })
})

describe('pinch events', () => {
  test('only well formed moves and releases go to the phone', () => {
    expect(pinchEvent('move', [0.1, 0.2, 0.3, 0.4, 16])).toEqual({ t: 'control.pinch', phase: 'move', path: [0.1, 0.2, 0.3, 0.4, 16] })
    expect(pinchEvent('up', [])).toEqual({ t: 'control.pinch', phase: 'up', path: [] })
    expect(pinchEvent('cancel', [])?.phase).toBe('cancel')
    expect(pinchEvent('down', [0.1, 0.2, 0.3, 0.4, 0])).toBeNull()
    expect(pinchEvent('move', [0.1, 0.2, 16])).toBeNull()
    expect(pinchEvent('move', [0.1, 0.2, 0.3, 0.4, Number.NaN])).toBeNull()
    expect(pinchEvent('move', ['0.1', 0.2, 0.3, 0.4, 16])).toBeNull()
    expect(pinchEvent('move', 'nope')).toBeNull()
    expect(pinchEvent('move', new Array((MAX_PINCH_POINTS + 1) * 5).fill(0))).toBeNull()
  })
})
