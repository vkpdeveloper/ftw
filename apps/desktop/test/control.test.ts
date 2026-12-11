import { describe, expect, test } from 'bun:test'
import { flatPath, framePoint, keyAction, wheelSwipe } from '../src/renderer/lib/control'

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
