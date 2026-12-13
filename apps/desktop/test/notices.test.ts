import { describe, expect, test } from 'bun:test'
import { BACK_AFTER_MS, batteryMoment, batteryNotice, connectNotice, type BatteryArmed, type BatteryMoment } from '../src/main/notices'

const now = new Date(2026, 10, 11, 21, 41).getTime()
const base = { justPaired: false, awaySince: null, quietBefore: 0, now }

test('a reconnect says nothing', () => {
  expect(connectNotice('Pixel 9', 'lan', base)).toBeNull()
  expect(connectNotice('Pixel 9', 'lan', { ...base, awaySince: now - 5 * 60_000 })).toBeNull()
})

test('the first connect after pairing is announced', () => {
  expect(connectNotice('Pixel 9', 'tailscale', { ...base, justPaired: true })).toEqual({ title: 'Pixel 9 connected', body: 'Over Tailscale' })
})

test('coming back after an hour or more says since when', () => {
  const awaySince = new Date(2026, 10, 11, 18, 12).getTime()
  const notice = connectNotice('Pixel 9', 'lan', { ...base, awaySince })
  expect(notice?.title).toBe('Pixel 9 is back')
  expect(notice?.body).toMatch(/^Away since 6:12/)
  expect(connectNotice('Pixel 9', 'lan', { ...base, awaySince: now - BACK_AFTER_MS + 1000 })).toBeNull()
})

test('a phone that dropped while the computer slept is not news', () => {
  const awaySince = now - 3 * BACK_AFTER_MS
  expect(connectNotice('Pixel 9', 'lan', { ...base, awaySince, quietBefore: awaySince + 1 })).toBeNull()
})

describe('battery moments', () => {
  const run = (steps: [number, boolean][]) => {
    let armed: BatteryArmed | null = null
    const told: (BatteryMoment | null)[] = []
    for (const [battery, charging] of steps) {
      const next: { armed: BatteryArmed | null; moment: BatteryMoment | null } = batteryMoment(armed, { battery, charging })
      armed = next.armed
      told.push(next.moment)
    }
    return told
  }

  test('the first status only sets where it starts', () => {
    expect(run([[10, false]])).toEqual([null])
    expect(run([[100, true]])).toEqual([null])
  })

  test('low once when it drops to 15% unplugged, not again while it wavers', () => {
    expect(run([[17, false], [16, false], [15, false], [16, false], [15, false], [14, false]])).toEqual([null, null, 'low', null, null, null])
  })

  test('low again only after climbing back to 20%', () => {
    expect(run([[16, false], [15, false], [20, true], [16, false], [15, false]])).toEqual([null, 'low', null, null, 'low'])
  })

  test('no low while charging; told once it is unplugged', () => {
    expect(run([[16, true], [14, true], [14, false]])).toEqual([null, null, 'low'])
  })

  test('charged once at 100% plugged in, again only after dropping to 95%', () => {
    expect(run([[98, true], [100, true], [99, true], [100, true], [95, false], [100, true]])).toEqual([null, 'full', null, null, null, 'full'])
  })

  test("a battery the phone can't read sets no starting point", () => {
    const first = batteryMoment(null, { battery: null, charging: false })
    expect(first).toEqual({ armed: null, moment: null })
    expect(batteryMoment(first.armed, { battery: 10, charging: false }).moment).toBeNull()
  })

  test('says it with the phone name', () => {
    expect(batteryNotice('low', 'Nord 6', 15)).toBe('Nord 6 is at 15%')
    expect(batteryNotice('full', 'Nord 6', 100)).toBe('Nord 6 is charged')
  })
})
