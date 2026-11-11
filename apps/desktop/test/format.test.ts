import { expect, test } from 'bun:test'
import { awayLine, sinceLabel } from '../src/renderer/lib/format'

const now = new Date(2026, 10, 11, 21, 41).getTime()

test('away since uses the time today, the weekday this week, else the date', () => {
  expect(sinceLabel(new Date(2026, 10, 11, 21, 0).getTime(), now)).toBe('9:00 PM')
  expect(sinceLabel(new Date(2026, 10, 9, 8, 5).getTime(), now)).toBe('Mon 8:05 AM')
  expect(sinceLabel(new Date(2026, 9, 30, 8, 5).getTime(), now)).toBe('Oct 30')
})

test('the away line counts down to the next dial', () => {
  const lastSeen = new Date(2026, 10, 11, 21, 0).getTime()
  expect(awayLine('Pixel 9', lastSeen, now + 39_200, now)).toBe('Pixel 9 is away since 9:00 PM. Trying again in 40 s.')
  expect(awayLine('Pixel 9', lastSeen, null, now)).toBe('Pixel 9 is away since 9:00 PM. Trying now.')
  expect(awayLine('Pixel 9', null, now - 1, now)).toBe('Pixel 9 is away. Trying now.')
})
