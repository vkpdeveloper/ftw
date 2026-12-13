import { describe, expect, test } from 'bun:test'
import {
  delayChipText,
  delaySpeed,
  DELAY_AWAKE_MS,
  DELAY_CAPTURE_GAP_US,
  DELAY_IDLE_MS,
  DELAY_SAMPLES,
  DELAY_WAIT_MS,
  DelayMeter,
  delayPlace,
  delayReadout,
  delayStats,
  median,
  NO_DELAY,
  type DelayStats,
} from '../src/shared/delay'

describe('median', () => {
  test('none, odd and even counts', () => {
    expect(median([])).toBeNull()
    expect(median([7])).toBe(7)
    expect(median([30, 10, 20])).toBe(20)
    expect(median([40, 10, 30, 20])).toBe(25)
  })

  test('one slow click does not move it', () => {
    expect(median([40, 42, 41, 400, 43])).toBe(42)
  })

  test('leaves out values that are not numbers', () => {
    expect(median([Number.NaN, 5, Number.POSITIVE_INFINITY])).toBe(5)
  })
})

describe('delay stats', () => {
  test('takes only the last clicks', () => {
    const old = Array.from({ length: 20 }, () => ({ link: 500, total: 900, desktop: 50 }))
    const fresh = Array.from({ length: DELAY_SAMPLES }, () => ({ link: 10, total: 40, desktop: 5 }))
    const stats = delayStats([...old, ...fresh])
    expect(stats).toEqual({ total: 40, link: 10, phone: 25, desktop: 5, clicks: DELAY_SAMPLES, links: DELAY_SAMPLES })
  })

  test('the phone part is the rest of each click, never under zero', () => {
    // Medians of the parts taken apart would say 100 - 10 - 5 = 85; per click it is 50.
    const stats = delayStats([
      { link: 10, total: 60, desktop: 0 },
      { link: 0, total: 100, desktop: 50 },
      { link: 80, total: 140, desktop: 5 },
    ])
    expect(stats.total).toBe(100)
    expect(stats.phone).toBe(50)
    expect(delayStats([{ link: 50, total: 40, desktop: 5 }]).phone).toBe(0)
  })

  test('clicks timed for the link alone count for the link only', () => {
    const stats = delayStats([{ link: 12 }, { link: 14 }, { link: 10, total: 50, desktop: 4 }])
    expect(stats.link).toBe(12)
    expect(stats.total).toBe(50)
    expect(stats.clicks).toBe(1)
    expect(stats.links).toBe(3)
    expect(delayStats([{ link: 12 }])).toEqual({ ...NO_DELAY, link: 12, links: 1 })
  })
})

/** A meter and what it said last. */
function meter() {
  const said: DelayStats[] = []
  const m = new DelayMeter((s) => said.push(s))
  return { m, said, last: () => said[said.length - 1] }
}

describe('timing a click', () => {
  test('pointer down to the first picture captured after the touch is drawn', () => {
    const { m, last } = meter()
    m.arrived(1_000_000, 0)
    m.drawn(1_000_000, 3)
    const press = m.press(100)
    m.sent(press, 101)
    m.answered(press, 113, 1_050_000)
    // Captured before the finger went down: not the one.
    m.arrived(1_040_000, 120)
    m.drawn(1_040_000, 124)
    expect(last()).toBeUndefined()
    m.arrived(1_066_000, 140)
    m.drawn(1_066_000, 146)
    expect(last()).toEqual({ total: 46, link: 12, phone: 28, desktop: 6, clicks: 1, links: 1 })
  })

  test('a picture drawn before the answer came is still found', () => {
    const { m, last } = meter()
    const press = m.press(0)
    m.sent(press, 1)
    m.arrived(2_000_000, 20)
    m.drawn(2_000_000, 25)
    m.arrived(2_016_000, 36)
    m.drawn(2_016_000, 40)
    m.answered(press, 30, 2_010_000)
    expect(last()?.total).toBe(40)
    expect(last()?.desktop).toBe(4)
  })

  test('a still screen that only repeats its picture times the link alone', () => {
    const { m, last } = meter()
    const press = m.press(0)
    m.sent(press, 0)
    m.answered(press, 9, 5_000_000)
    m.arrived(5_000_000 + DELAY_CAPTURE_GAP_US + 1, 200)
    m.drawn(5_000_000 + DELAY_CAPTURE_GAP_US + 1, 205)
    expect(last()).toEqual({ ...NO_DELAY, link: 9, links: 1 })
  })

  test('an older phone, with no stream time in its answer, times the link alone', () => {
    const { m, last } = meter()
    const press = m.press(0)
    m.sent(press, 2)
    m.answered(press, 20, undefined)
    expect(last()).toEqual({ ...NO_DELAY, link: 18, links: 1 })
  })

  test('a press with no picture in time, or refused, is dropped from the picture', () => {
    const { m, said } = meter()
    const lost = m.press(0)
    m.sent(lost, 0)
    m.answered(lost, 10, 9_000_000)
    // The next press, long after, gives up on the first: its link still counts.
    m.press(DELAY_WAIT_MS + 1)
    expect(said).toHaveLength(1)
    expect(said[0].link).toBe(10)
    const refused = m.press(DELAY_WAIT_MS + 2)
    m.sent(refused, DELAY_WAIT_MS + 3)
    m.failed(refused)
    m.answered(refused, DELAY_WAIT_MS + 9, 9_100_000)
    expect(said).toHaveLength(1)
  })

  test('two presses before a picture each find it', () => {
    const { m, said } = meter()
    const a = m.press(0)
    m.sent(a, 0)
    m.answered(a, 10, 1_000)
    const b = m.press(5)
    m.sent(b, 5)
    m.answered(b, 15, 2_000)
    m.arrived(3_000, 30)
    m.drawn(3_000, 33)
    expect(said.map((s) => s.clicks)).toEqual([1, 2])
    expect(said[1].total).toBe(30.5)
  })

  test('keeps the last clicks only', () => {
    const { m, last } = meter()
    for (let i = 0; i < DELAY_SAMPLES + 5; i++) {
      const press = m.press(i * 1000)
      m.sent(press, i * 1000)
      m.answered(press, i * 1000 + 10)
    }
    expect(last()?.links).toBe(DELAY_SAMPLES)
    expect(m.stats.links).toBe(DELAY_SAMPLES)
  })
})

describe('first tap after idle', () => {
  /** A click timed in full: pressed at [at], its picture drawn 40 ms later. */
  function click(m: DelayMeter, at: number, pts: number) {
    const press = m.press(at)
    m.sent(press, at + 1)
    m.answered(press, at + 11, pts)
    m.arrived(pts + 16_000, at + 35)
    m.drawn(pts + 16_000, at + 40)
  }

  test('a click after a rest with no input is told apart; quick clicks are not', () => {
    const timed: { total: number; idle: boolean }[] = []
    const m = new DelayMeter(() => {}, undefined, (total, idle) => timed.push({ total, idle }))
    // Nothing before the first click is known: not after idle.
    click(m, 0, 1_000_000)
    click(m, 1_000, 2_000_000)
    click(m, 1_000 + DELAY_IDLE_MS, 3_000_000)
    expect(timed).toEqual([
      { total: 40, idle: false },
      { total: 40, idle: false },
      { total: 40, idle: true },
    ])
  })

  test('a key or the wheel in between is input too', () => {
    const timed: boolean[] = []
    const m = new DelayMeter(() => {}, undefined, (_total, idle) => timed.push(idle))
    click(m, 0, 1_000_000)
    m.input(DELAY_IDLE_MS - 100)
    click(m, DELAY_IDLE_MS + 50, 2_000_000)
    // The same event seen again after the press changes nothing.
    m.input(DELAY_IDLE_MS + 50)
    expect(timed).toEqual([false, false])
  })

  test('a click timed for the link alone is not one', () => {
    const timed: boolean[] = []
    const m = new DelayMeter(() => {}, undefined, (_total, idle) => timed.push(idle))
    const press = m.press(0)
    m.sent(press, 1)
    m.answered(press, 10, undefined)
    expect(timed).toEqual([])
  })
})

describe('the readout', () => {
  test('the median click to picture, with its parts', () => {
    const r = delayReadout({ total: 46.4, link: 12, phone: 28.2, desktop: 6, clicks: 5, links: 5 }, true)
    expect(r.text).toBe('46 ms')
    expect(r.lines).toEqual([
      'Click to picture: 46 ms, the median of the last 5 clicks',
      'Link round trip: 12 ms, measured',
      'Phone and video: about 28 ms, estimated from the rest',
      'This computer: 6 ms to decode and draw, measured',
    ])
    expect(delayReadout({ total: 40, link: 10, phone: 25, desktop: 5, clicks: 1, links: 1 }, true).lines[0]).toBe('Click to picture: 40 ms, the median of the last click')
  })

  test('the link alone says it is the link', () => {
    const r = delayReadout({ ...NO_DELAY, link: 12, links: 3 }, true)
    expect(r.text).toBe('link 12 ms')
    expect(r.lines[0]).toBe('Link round trip: 12 ms, the median of the last 3 clicks')
  })

  test('nothing timed yet', () => {
    expect(delayReadout(NO_DELAY, true)).toEqual({ text: '– ms', lines: ['Click the screen to time the delay.'] })
    expect(delayReadout(NO_DELAY, false).lines[0]).toContain('need control')
  })
})

describe('the chip', () => {
  test('says Fast under 80 ms, OK under 150 ms and Slow from there', () => {
    expect(delaySpeed(12)).toBe('Fast')
    expect(delaySpeed(79.4)).toBe('Fast')
    expect(delaySpeed(79.6)).toBe('OK')
    expect(delaySpeed(80)).toBe('OK')
    expect(delaySpeed(149)).toBe('OK')
    expect(delaySpeed(150)).toBe('Slow')
    expect(delaySpeed(900)).toBe('Slow')
  })

  test('shows the word once a click is timed in full, with the numbers left to the tooltip', () => {
    expect(delayChipText({ total: 46, link: 12, phone: 28, desktop: 6, clicks: 5, links: 5 })).toBe('Fast')
    expect(delayChipText({ total: 210, link: 12, phone: 28, desktop: 6, clicks: 5, links: 5 }, true)).toBe('Slow · relayed')
    expect(delayChipText({ ...NO_DELAY, link: 12, links: 3 })).toBe('Delay')
    expect(delayChipText(NO_DELAY)).toBe('Delay')
  })
})

describe('where the readout sits', () => {
  test('beside the phone buttons when there is room', () => {
    expect(delayPlace({ width: 400 }, { x: 100, y: 600, width: 200, height: 38 }, 64, 20)).toEqual({ x: 308, y: 609, width: 64, height: 20 })
  })

  test('above their right end in a narrow window', () => {
    expect(delayPlace({ width: 300 }, { x: 20, y: 600, width: 260, height: 38 }, 64, 20)).toEqual({ x: 216, y: 576, width: 64, height: 20 })
  })
})

describe('round trips apart by whether the phone had just sent video', () => {
  test('a press right after video, and one after a pause', () => {
    const linked: { link: number; awake: boolean }[] = []
    const m = new DelayMeter(() => {}, undefined, undefined, (link, awake) => linked.push({ link, awake }))
    m.arrived(1_000_000, 100)
    const soon = m.press(120)
    m.sent(soon, 100 + DELAY_AWAKE_MS)
    m.answered(soon, 100 + DELAY_AWAKE_MS + 12)
    const late = m.press(400)
    m.sent(late, 401)
    m.answered(late, 481)
    expect(linked).toEqual([
      { link: 12, awake: true },
      { link: 80, awake: false },
    ])
  })

  test('before any video, a press counts as after a pause; one never answered is not counted', () => {
    const linked: boolean[] = []
    const m = new DelayMeter(() => {}, undefined, undefined, (_link, awake) => linked.push(awake))
    const first = m.press(0)
    m.sent(first, 1)
    m.answered(first, 50)
    const lost = m.press(100)
    m.sent(lost, 101)
    m.failed(lost)
    expect(linked).toEqual([false])
  })
})
