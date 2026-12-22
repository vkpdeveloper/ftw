import { describe, expect, test } from 'bun:test'
import { LEFT_MS, SETTLE_PX, SPRING_MS, SpringLoad } from '../src/shared/springload'

/** A page with a clock the test moves. */
function page() {
  let now = 0
  let next = 1
  const timers = new Map<number, { at: number; run: () => void }>()
  const opened: string[] = []
  const targets: (string | null)[] = []
  let left = 0
  const spring = new SpringLoad({
    open: (path) => opened.push(path),
    target: (path) => targets.push(path),
    left: () => left++,
    later: ((run: () => void, ms: number) => {
      timers.set(next, { at: now + ms, run })
      return next++
    }) as never,
    cancel: (id) => void timers.delete(id as never),
  })
  const wait = (ms: number) => {
    const end = now + ms
    for (;;) {
      const due = [...timers].filter(([, t]) => t.at <= end).sort((a, b) => a[1].at - b[1].at)[0]
      if (!due) break
      timers.delete(due[0])
      now = due[1].at
      due[1].run()
    }
    now = end
  }
  return { spring, wait, opened, targets, left: () => left, pending: () => timers.size }
}

describe('folders that open under a drag', () => {
  test('one opens after the drag rests on it, not before', () => {
    const p = page()
    p.spring.over('/a', 10, 10)
    p.wait(SPRING_MS - 1)
    p.spring.over('/a', 11, 10)
    expect(p.opened).toEqual([])
    p.wait(1)
    expect(p.opened).toEqual(['/a'])
  })

  test('passing over folders opens none of them', () => {
    const p = page()
    for (let i = 0; i < 20; i++) {
      p.spring.over(`/f${i}`, 10, i * 40)
      p.wait(SPRING_MS / 2)
    }
    p.spring.over(null, 10, 900)
    p.wait(SPRING_MS * 3)
    expect(p.opened).toEqual([])
  })

  test('it goes as deep as the drag does, once the pointer moves in each folder', () => {
    const p = page()
    let y = 0
    for (const path of ['/a', '/a/b', '/a/b/c', '/a/b/c/d']) {
      y += 40
      p.spring.over(path, 10, y)
      p.wait(SPRING_MS)
    }
    expect(p.opened).toEqual(['/a', '/a/b', '/a/b/c', '/a/b/c/d'])
  })

  test('a folder that comes up under a pointer at rest stays shut, and a drop there goes to the open one', () => {
    const p = page()
    p.spring.over('/a', 10, 10)
    p.wait(SPRING_MS)
    p.spring.over('/a/b', 10 + SETTLE_PX - 1, 10)
    p.wait(SPRING_MS * 4)
    expect(p.opened).toEqual(['/a'])
    expect(p.spring.end()).toBeNull()
  })

  test('a drop says which folder it was over, and nothing opens after it', () => {
    const p = page()
    p.spring.over('/a', 10, 10)
    p.wait(100)
    expect(p.spring.end()).toBe('/a')
    p.wait(SPRING_MS * 2)
    expect(p.opened).toEqual([])
    expect(p.targets).toEqual(['/a', null])
    expect(p.pending()).toBe(0)
  })

  test('the Trash takes a drop but never opens', () => {
    const p = page()
    p.spring.over('trash', 10, 10, false)
    p.wait(SPRING_MS * 2)
    expect(p.opened).toEqual([])
    expect(p.spring.end()).toBe('trash')
  })

  test('off the page for good it says so once; a slip over the edge does not count', () => {
    const p = page()
    p.spring.over('/a', 10, 10)
    p.spring.leave()
    p.wait(LEFT_MS - 1)
    p.spring.over('/a', 10, 10)
    p.wait(LEFT_MS)
    expect(p.left()).toBe(0)
    p.spring.leave()
    p.spring.leave()
    p.wait(LEFT_MS)
    expect(p.left()).toBe(1)
  })
})
