import { describe, expect, test } from 'bun:test'
import { InteractiveWatch, INTERACTIVE_IDLE_MS } from '../src/shared/interactive'
import { FEATURES } from '../src/shared/protocol'

describe('interactive targets while controlling the phone', () => {
  test('off until the pointer is used on the screen', () => {
    const w = new InteractiveWatch(3000)
    expect(w.on(0)).toBe(false)
    expect(w.dueIn(0)).toBeNull()
    w.pointer(100)
    expect(w.on(100)).toBe(true)
    expect(w.dueIn(1100)).toBe(2000)
  })

  test('goes off once idle, and back on with the next move', () => {
    const w = new InteractiveWatch(3000)
    w.pointer(0)
    expect(w.on(2999)).toBe(true)
    expect(w.on(3000)).toBe(false)
    expect(w.dueIn(3000)).toBeNull()
    w.pointer(5000)
    expect(w.on(5000)).toBe(true)
  })

  test('goes off at once when the pointer leaves the screen', () => {
    const w = new InteractiveWatch(3000)
    w.pointer(0)
    w.leave()
    expect(w.on(10)).toBe(false)
  })

  test('typing keeps it on only with the pointer on the screen', () => {
    const w = new InteractiveWatch(3000)
    w.key(0)
    expect(w.on(0)).toBe(false)
    w.pointer(0)
    w.key(2500)
    expect(w.on(5000)).toBe(true)
    w.leave()
    w.key(6000)
    expect(w.on(6000)).toBe(false)
  })

  test('a few seconds of idle by default, and the phone names it in its hello', () => {
    expect(INTERACTIVE_IDLE_MS).toBeGreaterThanOrEqual(1000)
    expect(INTERACTIVE_IDLE_MS).toBeLessThanOrEqual(5000)
    expect(FEATURES).toContain('interactiveVideo')
  })
})

describe('only input that reaches the phone counts', () => {
  test('moving the pointer over the screen puts it over, but not active', () => {
    const w = new InteractiveWatch(1500)
    w.hover()
    expect(w.on(0)).toBe(false)
    expect(w.dueIn(0)).toBeNull()
    // A key typed with the pointer only resting on the screen still counts.
    w.key(10)
    expect(w.on(10)).toBe(true)
  })

  test('a press keeps it on for a moment and no more', () => {
    const w = new InteractiveWatch()
    w.pointer(0)
    w.hover()
    expect(w.on(INTERACTIVE_IDLE_MS - 1)).toBe(true)
    expect(w.on(INTERACTIVE_IDLE_MS)).toBe(false)
    expect(INTERACTIVE_IDLE_MS).toBeLessThanOrEqual(2000)
  })
})
