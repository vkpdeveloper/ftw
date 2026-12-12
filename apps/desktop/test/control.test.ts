import { describe, expect, test } from 'bun:test'
import {
  flatPath,
  framePoint,
  HOLD_EVERY,
  HOLD_FIRST,
  HOLD_MAX,
  holdDelay,
  keyAction,
  screenPoint,
  TouchOrder,
  TouchStream,
  unturnPath,
  WHEEL_MIN,
  WheelGather,
  wheelMoves,
  wheelSwipe,
  type WheelBatch,
} from '../src/renderer/lib/control'
import type { TouchPhase } from '../src/shared/protocol'
import { MAX_TOUCH_POINTS, touchEvent } from '../src/shared/touch'

const key = (k: string, mods: Partial<{ ctrlKey: boolean; metaKey: boolean; altKey: boolean }> = {}) => ({
  key: k,
  ctrlKey: false,
  metaKey: false,
  altKey: false,
  ...mods,
})

describe('phone control input', () => {
  test('a pointer maps to 0..1 of the frame and stays on it', () => {
    const rect = { left: 10, top: 20, width: 200, height: 400 }
    expect(framePoint(110, 220, rect)).toEqual({ x: 0.5, y: 0.5 })
    expect(framePoint(0, 1000, rect)).toEqual({ x: 0, y: 1 })
  })

  test('with the picture turned, a pointer still lands where it looks on the phone', () => {
    // The screen shown landscape (turned a quarter clockwise) in a 400 x 200 box.
    const rect = { left: 0, top: 0, width: 400, height: 200 }
    // Its top right corner is the phone's top left.
    expect(screenPoint(400, 0, rect, 90)).toEqual({ x: 0, y: 0 })
    // Its bottom left corner is the phone's bottom right.
    expect(screenPoint(0, 200, rect, 90)).toEqual({ x: 1, y: 1 })
    expect(screenPoint(100, 50, rect, 0)).toEqual({ x: 0.25, y: 0.25 })
  })

  test('a drag on a turned picture turns back with it, keeping its timing', () => {
    const path = unturnPath([{ x: 0.5, y: 0.9, t: 0 }, { x: 0.5, y: 0.1, t: 120 }], 90)
    // Up the turned picture is right to left on the phone.
    expect(path).toEqual([
      { x: 0.9, y: 0.5, t: 0 },
      { x: 0.1, y: 0.5, t: 120 },
    ])
  })

  test('the path goes flat as x, y, t', () => {
    expect(flatPath([{ x: 0.123456, y: 0.5, t: 0 }, { x: 1, y: 0.25, t: 33.6 }])).toEqual([0.1235, 0.5, 0, 1, 0.25, 34])
  })

  test('wheel down moves the finger up, and stays on the frame', () => {
    const path = wheelSwipe({ x: 0.5, y: 0.05 }, 0, 100, { width: 300, height: 600 })
    expect(path[0].y).toBeGreaterThan(path[path.length - 1].y)
    for (const p of path) {
      expect(p.y).toBeGreaterThanOrEqual(0)
      expect(p.y).toBeLessThanOrEqual(1)
    }
    expect(path[path.length - 1].t).toBe(220)
  })

  test('a huge scroll is capped', () => {
    const path = wheelSwipe({ x: 0.5, y: 0.5 }, 0, 100_000, { width: 300, height: 600 })
    expect(path[0].y - path[path.length - 1].y).toBeCloseTo(0.45)
  })

  test('keys', () => {
    expect(keyAction(key('a'), false)).toEqual({ kind: 'text', text: 'a' })
    expect(keyAction(key(' '), false)).toEqual({ kind: 'text', text: ' ' })
    expect(keyAction(key('é'), false)).toEqual({ kind: 'text', text: 'é' })
    expect(keyAction(key('Backspace'), false)).toEqual({ kind: 'key', key: 'backspace' })
    expect(keyAction(key('Escape'), false)).toEqual({ kind: 'nav', action: 'back' })
    expect(keyAction(key('Shift'), false)).toBeNull()
    expect(keyAction(key('v', { ctrlKey: true }), false)).toEqual({ kind: 'paste' })
    expect(keyAction(key('a', { metaKey: true }), true)).toEqual({ kind: 'key', key: 'select_all' })
    expect(keyAction(key('@', { ctrlKey: true, altKey: true }), false)).toEqual({ kind: 'text', text: '@' })
    // Ctrl on a Mac is not the command key, so it stays with the computer.
    expect(keyAction(key('a', { ctrlKey: true }), true)).toBeNull()
  })
})

describe('a held side key', () => {
  test('waits a moment before it repeats, then repeats steadily', () => {
    expect(holdDelay(0)).toBe(HOLD_FIRST)
    expect(holdDelay(1)).toBe(HOLD_EVERY)
    expect(holdDelay(10)).toBe(HOLD_EVERY)
    expect(HOLD_FIRST).toBeGreaterThan(HOLD_EVERY)
  })

  test('stops repeating on its own after a while, so a lost release cannot run on', () => {
    expect(holdDelay(HOLD_MAX - 1)).toBe(HOLD_EVERY)
    expect(holdDelay(HOLD_MAX)).toBeNull()
    let total = 0
    for (let n = 0; holdDelay(n) !== null; n++) total += holdDelay(n) ?? 0
    expect(total).toBeLessThan(10_000)
    expect(holdDelay(-1)).toBeNull()
    expect(holdDelay(Number.NaN)).toBeNull()
  })
})

describe('wheel', () => {
  test('steps gather into one swipe, and steps during a swipe wait for it and go as the next one', async () => {
    const sent: WheelBatch[] = []
    const playing: (() => void)[] = []
    const gather = new WheelGather((batch) => {
      sent.push({ ...batch })
      return new Promise<void>((resolve) => playing.push(resolve))
    }, 5)
    gather.add(0, 40, { x: 0.5, y: 0.5 })
    gather.add(0, 60, { x: 0.6, y: 0.6 })
    await Bun.sleep(15)
    expect(sent).toEqual([{ dx: 0, dy: 100, at: { x: 0.5, y: 0.5 } }])
    // The phone is still playing the first swipe: these wait, gathered.
    gather.add(10, 30, { x: 0.2, y: 0.2 })
    gather.add(0, 30, { x: 0.3, y: 0.3 })
    await Bun.sleep(15)
    expect(sent.length).toBe(1)
    playing[0]()
    await Bun.sleep(5)
    expect(sent).toEqual([
      { dx: 0, dy: 100, at: { x: 0.5, y: 0.5 } },
      { dx: 10, dy: 60, at: { x: 0.2, y: 0.2 } },
    ])
    playing[1]()
    await Bun.sleep(15)
    expect(sent.length).toBe(2)
  })

  test('a failed swipe frees the wheel, and steps that cancel out send nothing', async () => {
    const sent: WheelBatch[] = []
    const gather = new WheelGather((batch) => {
      sent.push(batch)
      return Promise.reject(new Error('denied'))
    }, 5)
    gather.add(0, 50, { x: 0.5, y: 0.5 })
    await Bun.sleep(15)
    gather.add(0, 20, { x: 0.5, y: 0.5 })
    gather.add(0, -20, { x: 0.5, y: 0.5 })
    await Bun.sleep(15)
    gather.add(0, 10, { x: 0.5, y: 0.5 })
    await Bun.sleep(15)
    expect(sent.map((b) => b.dy)).toEqual([50, 10])
  })

  test('clearing drops what was gathered', async () => {
    const sent: WheelBatch[] = []
    const gather = new WheelGather(async (batch) => {
      sent.push(batch)
    }, 5)
    gather.add(0, 50, { x: 0.5, y: 0.5 })
    gather.clear()
    await Bun.sleep(15)
    expect(sent).toEqual([])
  })
})


describe('a gentle wheel', () => {
  test('a scroll too short to be a swipe is not sent, as it would tap the phone', () => {
    const frame = { width: 300, height: 600 }
    expect(wheelMoves({ dx: 0, dy: 4 }, frame)).toBe(false)
    expect(wheelMoves({ dx: 0, dy: -4 }, frame)).toBe(false)
    const enough = Math.ceil((WHEEL_MIN * frame.height) / 0.8)
    expect(wheelMoves({ dx: 0, dy: enough }, frame)).toBe(true)
    expect(wheelMoves({ dx: -Math.ceil((WHEEL_MIN * frame.width) / 0.8), dy: 0 }, frame)).toBe(true)
    expect(wheelMoves({ dx: 0, dy: 100 }, { width: 0, height: 0 })).toBe(false)
  })

  test('short steps gather until they make a swipe, and go stale when the wheel stops', async () => {
    const sent: WheelBatch[] = []
    const gather = new WheelGather(
      async (batch) => {
        sent.push({ ...batch })
      },
      5,
      (batch) => Math.abs(batch.dy) >= 30,
      30,
    )
    gather.add(0, 10, { x: 0.5, y: 0.5 })
    await Bun.sleep(15)
    expect(sent).toEqual([])
    gather.add(0, 10, { x: 0.6, y: 0.6 })
    gather.add(0, 15, { x: 0.6, y: 0.6 })
    await Bun.sleep(15)
    expect(sent).toEqual([{ dx: 0, dy: 35, at: { x: 0.5, y: 0.5 } }])
    // A last nudge too short to send is let go once the wheel rests.
    gather.add(0, 10, { x: 0.5, y: 0.5 })
    await Bun.sleep(60)
    gather.add(0, 25, { x: 0.5, y: 0.5 })
    await Bun.sleep(15)
    expect(sent.length).toBe(1)
  })
})

describe('a touch as it happens', () => {
  const recorder = () => {
    const parts: [TouchPhase, number[]][] = []
    return { parts, send: (phase: TouchPhase, path: number[]) => void parts.push([phase, path]) }
  }

  test('press, moves and release go as they happen, each move only where the pointer went', () => {
    const { parts, send } = recorder()
    const finger = new TouchStream(send, 60_000)
    expect(finger.active).toBe(false)
    finger.down({ x: 0.5, y: 0.5, t: 12 })
    expect(finger.active).toBe(true)
    finger.move([
      { x: 0.5, y: 0.5, t: 8 },
      { x: 0.5, y: 0.6, t: 16 },
      { x: 0.5, y: 0.7, t: 24.4 },
    ])
    // Still: nothing to send.
    finger.move([{ x: 0.5, y: 0.7, t: 40 }])
    finger.up({ x: 0.5, y: 0.7, t: 90 })
    expect(finger.active).toBe(false)
    expect(parts).toEqual([
      ['down', [0.5, 0.5, 0]],
      ['move', [0.5, 0.6, 16, 0.5, 0.7, 24]],
      ['up', []],
    ])
    // Nothing goes once the finger is up.
    finger.move([{ x: 0.1, y: 0.1, t: 100 }])
    finger.up()
    expect(parts.length).toBe(3)
  })

  test('a release somewhere new carries that point', () => {
    const { parts, send } = recorder()
    const finger = new TouchStream(send, 60_000)
    finger.down({ x: 0.1, y: 0.1, t: 0 })
    finger.up({ x: 0.2, y: 0.1, t: 50 })
    expect(parts[1]).toEqual(['up', [0.2, 0.1, 50]])
  })

  test('a new press while one is still down lets go of the old one first', () => {
    const { parts, send } = recorder()
    const finger = new TouchStream(send, 60_000)
    finger.down({ x: 0.1, y: 0.1, t: 0 })
    finger.down({ x: 0.9, y: 0.9, t: 0 })
    finger.cancel()
    expect(parts.map((p) => p[0])).toEqual(['down', 'cancel', 'down', 'cancel'])
  })

  test('a finger held still tells the phone it is still down, and stops once lifted', async () => {
    const { parts, send } = recorder()
    const finger = new TouchStream(send, 20)
    finger.down({ x: 0.3, y: 0.3, t: 0 })
    await Bun.sleep(70)
    const kept = parts.filter(([phase, path]) => phase === 'move' && path.length === 0).length
    expect(kept).toBeGreaterThanOrEqual(2)
    finger.up()
    const after = parts.length
    await Bun.sleep(50)
    expect(parts.length).toBe(after)
  })

  test('a press waits for input still being answered, and its moves wait with it', () => {
    let busy = true
    const later: (() => void)[] = []
    const order = new TouchOrder(
      () => busy,
      (go) => later.push(go),
    )
    const went: string[] = []
    order.push('down', () => went.push('down'))
    order.push('move', () => went.push('move'))
    expect(went).toEqual([])
    later[0]()
    expect(went).toEqual(['down', 'move'])
    order.push('up', () => went.push('up'))
    expect(went).toEqual(['down', 'move', 'up'])
    busy = false
    order.push('down', () => went.push('down 2'))
    expect(went.at(-1)).toBe('down 2')
    expect(later.length).toBe(1)
  })

  test('only well formed moves and releases go to the phone', () => {
    expect(touchEvent('move', [0.1, 0.2, 16])).toEqual({ t: 'control.touch', phase: 'move', path: [0.1, 0.2, 16] })
    expect(touchEvent('up', [])).toEqual({ t: 'control.touch', phase: 'up', path: [] })
    expect(touchEvent('down', [0.1, 0.2, 0])).toBeNull()
    expect(touchEvent('fling', [])).toBeNull()
    expect(touchEvent('move', [0.1, 0.2])).toBeNull()
    expect(touchEvent('move', [0.1, Number.NaN, 3])).toBeNull()
    expect(touchEvent('move', ['0.1', 0.2, 3])).toBeNull()
    expect(touchEvent('move', 'x')).toBeNull()
    expect(touchEvent('move', new Array((MAX_TOUCH_POINTS + 1) * 3).fill(0))).toBeNull()
  })
})
