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
  trailSpeed,
  unturnPath,
  WHEEL_EDGE,
  WHEEL_IDLE_MS,
  WHEEL_LINE,
  WHEEL_MIN,
  WHEEL_RELEASE_MS,
  WHEEL_ROOM,
  WHEEL_STALE_MS,
  WheelDrag,
  WheelGather,
  wheelMoves,
  wheelPixels,
  wheelSwipe,
  type TouchPoint,
  type WheelBatch,
  type WheelFinger,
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

  test('a second press waits for text typed after the first, and its parts stay behind it', () => {
    // A chain like the window's: each request runs after the one before it.
    const chain: (() => void)[] = []
    const went: string[] = []
    const order = new TouchOrder(
      () => chain.length > 0,
      (go) => chain.push(go),
    )
    const step = () => chain.shift()?.()
    chain.push(() => went.push('text 1'))
    order.push('down', () => went.push('down 1'))
    order.push('up', () => went.push('up 1'))
    chain.push(() => went.push('text 2'))
    order.push('down', () => went.push('down 2'))
    order.push('move', () => went.push('move 2'))
    order.push('up', () => went.push('up 2'))
    while (chain.length) step()
    expect(went).toEqual(['text 1', 'down 1', 'up 1', 'text 2', 'down 2', 'move 2', 'up 2'])
  })

  test('the wheel lifting at an edge and going down again keeps its order behind waiting text', () => {
    const chain: (() => void)[] = []
    const went: string[] = []
    const order = new TouchOrder(
      () => chain.length > 0,
      (go) => chain.push(go),
    )
    chain.push(() => went.push('text'))
    order.push('down', () => went.push('down 1'))
    order.push('move', () => went.push('move 1'))
    order.push('up', () => went.push('up 1'))
    order.push('down', () => went.push('down 2'))
    order.push('move', () => went.push('move 2'))
    while (chain.length) chain.shift()?.()
    expect(went).toEqual(['text', 'down 1', 'move 1', 'up 1', 'down 2', 'move 2'])
    // Nothing waits now: the release goes at once.
    order.push('up', () => went.push('up 2'))
    expect(went.at(-1)).toBe('up 2')
  })

  test('a press cancelled before it went out never reaches the phone', () => {
    const chain: (() => void)[] = []
    const went: string[] = []
    const order = new TouchOrder(
      () => chain.length > 0,
      (go) => chain.push(go),
    )
    chain.push(() => went.push('text'))
    order.push('down', () => went.push('down 1'))
    order.push('move', () => went.push('move 1'))
    order.push('cancel', () => went.push('cancel 1'))
    order.push('down', () => went.push('down 2'))
    order.push('up', () => went.push('up 2'))
    while (chain.length) chain.shift()?.()
    expect(went).toEqual(['text', 'down 2', 'up 2'])
  })

  test('a press cancelled after it went out still lifts on the phone', () => {
    const went: string[] = []
    const order = new TouchOrder(
      () => false,
      () => {
        throw new Error('nothing waits')
      },
    )
    order.push('down', () => went.push('down'))
    order.push('cancel', () => went.push('cancel'))
    expect(went).toEqual(['down', 'cancel'])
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

describe('the wheel as a live finger', () => {
  /** A finger that records what it was told, and timers run by hand. */
  const rig = () => {
    const parts: [string, TouchPoint[]][] = []
    const finger: WheelFinger = {
      down: (p) => void parts.push(['down', [p]]),
      move: (points) => void parts.push(['move', points]),
      up: (p) => void parts.push(['up', p ? [p] : []]),
      cancel: () => void parts.push(['cancel', []]),
    }
    let timer: { run: () => void; ms: number } | null = null
    const drag = new WheelDrag(finger, (run, ms) => {
      const mine = { run, ms }
      timer = mine
      return () => {
        if (timer === mine) timer = null
      }
    })
    const fire = () => {
      const t = timer
      timer = null
      t?.run()
    }
    return { parts, drag, fire, waiting: () => timer?.ms ?? null }
  }
  const near = (a: number, b: number) => expect(Math.abs(a - b)).toBeLessThan(1e-9)

  test('a scroll too small to be more than a tap puts no finger down, and is let go', () => {
    const { parts, drag, fire, waiting } = rig()
    drag.add(0, WHEEL_MIN / 3, { x: 0.5, y: 0.5 }, 0)
    expect(parts).toEqual([])
    expect(waiting()).toBe(WHEEL_STALE_MS)
    fire()
    // What was gathered went: the same again is still too little.
    drag.add(0, WHEEL_MIN / 3, { x: 0.5, y: 0.5 }, 1000)
    drag.add(0, WHEEL_MIN / 3, { x: 0.5, y: 0.5 }, 1016)
    expect(parts).toEqual([])
    expect(drag.active).toBe(false)
  })

  test('wheel down drags the finger up from the pointer, following each event as it comes', () => {
    const { parts, drag } = rig()
    drag.add(0, 0.05, { x: 0.5, y: 0.6 }, 1000)
    expect(drag.active).toBe(true)
    expect(parts[0]).toEqual(['down', [{ x: 0.5, y: 0.6, t: 0 }]])
    // The first step plays over a short time, not at once.
    expect(parts[1][0]).toBe('move')
    near(parts[1][1][0].y, 0.55)
    expect(parts[1][1][0].t).toBe(16)
    drag.add(0, 0.02, { x: 0.5, y: 0.6 }, 1016)
    near(parts[2][1][0].y, 0.53)
    expect(parts[2][1][0].x).toBe(0.5)
    expect(parts[2][1][0].t).toBe(32)
  })

  test('wheel right drags the finger left, and wheel up drags it down', () => {
    const { parts, drag } = rig()
    drag.add(0.1, 0, { x: 0.5, y: 0.5 }, 0)
    near(parts[1][1][0].x, 0.4)
    expect(parts[1][1][0].y).toBe(0.5)
    drag.cancel()
    drag.add(0, -0.1, { x: 0.5, y: 0.3 }, 100)
    expect(parts[3]).toEqual(['down', [{ x: 0.5, y: 0.3, t: 0 }]])
    near(parts[4][1][0].y, 0.4)
  })

  test('a mostly vertical scroll stays vertical, so a sideways list never catches it', () => {
    const { parts, drag } = rig()
    drag.add(0.01, 0.06, { x: 0.5, y: 0.5 }, 0)
    drag.add(0.02, 0.02, { x: 0.5, y: 0.5 }, 16)
    expect(parts.filter(([phase]) => phase === 'move').every(([, ps]) => ps.every((p) => p.x === 0.5))).toBe(true)
  })

  test('a finger near the edge goes down with room ahead, clear of the edge gestures', () => {
    const { parts, drag } = rig()
    // Pointer at the very top, scrolling down: the finger moves up, so it starts lower.
    drag.add(0, 0.05, { x: 0, y: 0.02 }, 0)
    const at = parts[0][1][0]
    expect(at.x).toBe(WHEEL_EDGE)
    near(at.y, WHEEL_EDGE + WHEEL_ROOM)
  })

  test('a long scroll lets go at the edge, still moving, and goes down again with room ahead', () => {
    const { parts, drag } = rig()
    drag.add(0, 0.05, { x: 0.5, y: 0.5 }, 0)
    let now = 0
    for (let i = 0; i < 10; i++) drag.add(0, 0.05, { x: 0.5, y: 0.5 }, (now += 16))
    const phases = parts.map(([phase]) => phase)
    const lift = phases.indexOf('up')
    expect(lift).toBeGreaterThan(0)
    // Lifted right at the edge, and it moved to get there.
    const edge = parts[lift][1][0]
    near(edge.y, WHEEL_EDGE)
    expect(parts[lift - 1][1][0].y).toBeGreaterThan(edge.y)
    expect(phases[lift + 1]).toBe('down')
    near(parts[lift + 1][1][0].y, 0.5)
    // Then on from there, with nothing lost: 0.55 of travel in all.
    const moved = parts.slice(lift + 2).filter(([phase]) => phase === 'move')
    near(0.5 - moved[moved.length - 1][1][0].y + (0.5 - WHEEL_EDGE), 0.55)
    for (const [, ps] of parts) for (const p of ps) expect(p.y).toBeGreaterThanOrEqual(WHEEL_EDGE - 1e-9)
  })

  test('a wheel that stops while fast lifts the finger moving at that speed, for the phone to fling', () => {
    const { parts, drag, fire, waiting } = rig()
    let now = 0
    drag.add(0, 0.04, { x: 0.5, y: 0.7 }, now)
    for (let i = 0; i < 5; i++) drag.add(0, 0.02, { x: 0.5, y: 0.7 }, (now += 10))
    expect(waiting()).toBe(WHEEL_IDLE_MS)
    const last = parts[parts.length - 1][1][0]
    fire()
    expect(drag.active).toBe(false)
    const [phase, [up]] = parts[parts.length - 1]
    expect(phase).toBe('up')
    // 0.02 every 10 ms: the release moves on at that speed for WHEEL_RELEASE_MS.
    expect(up.t - last.t).toBe(WHEEL_RELEASE_MS)
    near((last.y - up.y) / (up.t - last.t), 0.002)
    expect(up.x).toBe(0.5)
  })

  test('a wheel that slowed to a stop (a touchpad momentum dying out) lifts the finger still', () => {
    const { parts, drag, fire } = rig()
    let now = 0
    drag.add(0, 0.06, { x: 0.5, y: 0.7 }, now)
    // Momentum: smaller and smaller steps a frame apart, down to a pixel or so.
    for (const step of [0.02, 0.01, 0.005, 0.002, 0.001, 0.0005, 0.0005, 0.0005, 0.0005]) drag.add(0, step, { x: 0.5, y: 0.7 }, (now += 16))
    fire()
    expect(parts[parts.length - 1]).toEqual(['up', []])
  })

  test('wheel notches far apart are no fling', () => {
    const { parts, drag, fire } = rig()
    drag.add(0, 0.1, { x: 0.5, y: 0.5 }, 0)
    fire()
    expect(parts.map(([phase]) => phase)).toEqual(['down', 'move', 'up'])
    expect(parts[2][1]).toEqual([])
  })

  test('the speed at the end is measured over the last moments only', () => {
    expect(trailSpeed([])).toEqual({ x: 0, y: 0 })
    expect(trailSpeed([{ x: 0, y: 0, t: 0 }])).toEqual({ x: 0, y: 0 })
    // Long ago it moved; lately not at all.
    expect(trailSpeed([{ x: 0, y: 0, t: 0 }, { x: 0, y: 0.5, t: 100 }, { x: 0, y: 0.5, t: 120 }])).toEqual({ x: 0, y: 0 })
    const v = trailSpeed([{ x: 0, y: 0, t: 0 }, { x: 0.1, y: -0.2, t: 20 }, { x: 0.2, y: -0.4, t: 40 }])
    near(v.x, 0.005)
    near(v.y, -0.01)
  })

  test('a release near the edge stays on the screen', () => {
    const { parts, drag, fire } = rig()
    let now = 0
    drag.add(0, 0.3, { x: 0.5, y: 0.9 }, now)
    drag.add(0, 0.2, { x: 0.5, y: 0.9 }, (now += 10))
    drag.add(0, 0.25, { x: 0.5, y: 0.9 }, (now += 10))
    fire()
    for (const [, ps] of parts) for (const p of ps) expect(p.y).toBeGreaterThanOrEqual(WHEEL_EDGE - 1e-9)
    expect(parts[parts.length - 1][0]).toBe('up')
  })

  test('a press cancels the wheel finger, and what was gathered', () => {
    const { parts, drag, waiting } = rig()
    drag.add(0, 0.1, { x: 0.5, y: 0.5 }, 0)
    drag.cancel()
    expect(drag.active).toBe(false)
    expect(parts[parts.length - 1]).toEqual(['cancel', []])
    expect(waiting()).toBeNull()
    drag.add(0, WHEEL_MIN / 2, { x: 0.5, y: 0.5 }, 100)
    drag.cancel()
    drag.add(0, WHEEL_MIN / 2, { x: 0.5, y: 0.5 }, 120)
    expect(parts.length).toBe(3)
    // Nothing to cancel sends nothing.
    drag.cancel()
    expect(parts.length).toBe(3)
  })

  test('wheel units: pixels, lines and pages all come out in pixels; shift scrolls sideways off the Mac', () => {
    const box = { width: 300, height: 600 }
    expect(wheelPixels({ deltaX: 3, deltaY: 50, deltaMode: 0 }, box, false)).toEqual({ dx: 3, dy: 50 })
    expect(wheelPixels({ deltaX: 0, deltaY: 3, deltaMode: 1 }, box, false)).toEqual({ dx: 0, dy: 3 * WHEEL_LINE })
    expect(wheelPixels({ deltaX: 1, deltaY: -1, deltaMode: 2 }, box, false)).toEqual({ dx: 300, dy: -600 })
    expect(wheelPixels({ deltaX: 0, deltaY: 100, deltaMode: 0, shiftKey: true }, box, false)).toEqual({ dx: 100, dy: 0 })
    // Already sideways, or on the Mac (which turns it itself): left alone.
    expect(wheelPixels({ deltaX: 100, deltaY: 0, deltaMode: 0, shiftKey: true }, box, false)).toEqual({ dx: 100, dy: 0 })
    expect(wheelPixels({ deltaX: 0, deltaY: 100, deltaMode: 0, shiftKey: true }, box, true)).toEqual({ dx: 0, dy: 100 })
  })

  test('nothing that is not a number moves the finger', () => {
    const { parts, drag } = rig()
    drag.add(Number.NaN, 0.1, { x: 0.5, y: 0.5 }, 0)
    drag.add(0, Number.POSITIVE_INFINITY, { x: 0.5, y: 0.5 }, 0)
    expect(parts).toEqual([])
  })
})
