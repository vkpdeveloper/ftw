import { describe, expect, test } from 'bun:test'
import { cleanDelay, CLOSED_MIRROR, delayWords, elapsedWords, Latest, reduceMirror, type MirrorChange, type MirrorSummary } from '../src/shared/mirrorsummary'

const run = (...changes: MirrorChange[]): MirrorSummary => changes.reduce(reduceMirror, CLOSED_MIRROR)

describe('the phone screen summary', () => {
  test('opens, goes live with control, and closes clean', () => {
    const live = run({ t: 'open' }, { t: 'live', control: true }, { t: 'sound', on: true }, { t: 'recording', since: 10 }, { t: 'delay', ms: 46.4 })
    expect(live).toEqual({ open: true, live: true, control: true, sound: true, recordingSince: 10, delayMs: 46 })
    expect(reduceMirror(live, { t: 'closed' })).toEqual(CLOSED_MIRROR)
  })

  test('a stopped picture drops control, sound and delay but keeps the recording going', () => {
    const s = run({ t: 'open' }, { t: 'live', control: true }, { t: 'sound', on: true }, { t: 'recording', since: 5 }, { t: 'delay', ms: 40 }, { t: 'stopped' })
    expect(s).toEqual({ open: true, live: false, control: false, sound: false, recordingSince: 5, delayMs: null })
  })

  test('nothing changes while the window is closed', () => {
    expect(run({ t: 'live', control: true })).toBe(CLOSED_MIRROR)
    expect(run({ t: 'control', on: true })).toBe(CLOSED_MIRROR)
    expect(run({ t: 'delay', ms: 30 })).toBe(CLOSED_MIRROR)
    expect(run({ t: 'recording', since: 3 })).toBe(CLOSED_MIRROR)
    expect(run({ t: 'closed' })).toBe(CLOSED_MIRROR)
  })

  test('the same state comes back as the same object, so no broadcast follows', () => {
    const s = run({ t: 'open' }, { t: 'live', control: false })
    expect(reduceMirror(s, { t: 'control', on: false })).toBe(s)
    expect(reduceMirror(s, { t: 'live', control: false })).toBe(s)
  })

  test('only a sane delay is kept', () => {
    expect(cleanDelay(46.6)).toBe(47)
    expect(cleanDelay(-1)).toBeNull()
    expect(cleanDelay(Number.NaN)).toBeNull()
    expect(cleanDelay(20_000)).toBeNull()
    expect(cleanDelay('40')).toBeNull()
  })

  test('words for the chips', () => {
    expect(delayWords(46)).toBe('Delay 46 ms, smooth')
    expect(delayWords(120)).toBe('Delay 120 ms, fine')
    expect(delayWords(300)).toBe('Delay 300 ms, slow')
    expect(elapsedWords(42_900)).toBe('0:42')
    expect(elapsedWords(725_000)).toBe('12:05')
    expect(elapsedWords(3_725_000)).toBe('1:02:05')
  })
})

describe('at most one delay a second', () => {
  const clock = () => {
    let now = 0
    const timers: { at: number; run: () => void }[] = []
    return {
      now: () => now,
      later: (run: () => void, ms: number) => {
        const t = { at: now + ms, run }
        timers.push(t)
        return t
      },
      cancel: (t: unknown) => timers.splice(timers.indexOf(t as (typeof timers)[number]), 1),
      advance(ms: number) {
        now += ms
        for (const t of [...timers].sort((a, b) => a.at - b.at)) {
          if (t.at > now) continue
          timers.splice(timers.indexOf(t), 1)
          t.run()
        }
      },
      pending: () => timers.length,
    }
  }

  test('the first goes at once, then the newest at the end of each second', () => {
    const c = clock()
    const got: (number | null)[] = []
    const gate = new Latest<number | null>((v) => got.push(v), 1000, c.now, c.later, c.cancel)
    gate.offer(10)
    gate.offer(20)
    gate.offer(30)
    expect(got).toEqual([10])
    c.advance(999)
    expect(got).toEqual([10])
    c.advance(1)
    expect(got).toEqual([10, 30])
    c.advance(5000)
    gate.offer(null)
    expect(got).toEqual([10, 30, null])
  })

  test('clear drops what waits', () => {
    const c = clock()
    const got: number[] = []
    const gate = new Latest<number>((v) => got.push(v), 1000, c.now, c.later, c.cancel)
    gate.offer(1)
    gate.offer(2)
    gate.clear()
    expect(c.pending()).toBe(0)
    c.advance(2000)
    expect(got).toEqual([1])
  })
})
