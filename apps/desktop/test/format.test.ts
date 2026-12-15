import { expect, test } from 'bun:test'
import { awayLine, barLabel, dayLabel, durationLabel, routesLabel, shortDate, sinceLabel, threadMarks } from '../src/renderer/lib/format'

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

test('day labels read as a person would say them', () => {
  expect(dayLabel(new Date(2026, 10, 11, 0, 5).getTime(), now)).toBe('Today')
  expect(dayLabel(new Date(2026, 10, 10, 23, 59).getTime(), now)).toBe('Yesterday')
  expect(dayLabel(new Date(2026, 10, 7, 12).getTime(), now)).toBe('Saturday')
  expect(dayLabel(new Date(2026, 10, 2, 12).getTime(), now)).toBe('Nov 2')
  expect(dayLabel(new Date(2025, 11, 30, 12).getTime(), now)).toBe('Dec 30, 2025')
})

test('a conversation gets a day label per day and a time per run', () => {
  const at = (d: number, h: number, m: number) => new Date(2026, 10, d, h, m).getTime()
  const marks = threadMarks(
    [
      { time: at(10, 20, 0), out: false },
      { time: at(11, 20, 1), out: false },
      { time: at(11, 20, 2), out: false },
      { time: at(11, 20, 6), out: true },
      { time: at(11, 20, 49), out: true },
    ],
    now,
  )
  expect(marks.map((m) => m.day)).toEqual(['Yesterday', 'Today', null, null, null])
  expect(marks.map((m) => m.time)).toEqual(['8:00 PM', null, '8:02 PM', '8:06 PM', '8:49 PM'])
})

test('bar values stay short', () => {
  expect(barLabel(0)).toBe('')
  expect(barLabel(45)).toBe('45 min')
  expect(barLabel(126)).toBe('2.1 h')
})

test('row dates keep the clock only for today and the year only for other years', () => {
  expect(shortDate(new Date(2026, 10, 11, 12, 31).getTime(), now)).toBe('Today, 12:31 PM')
  expect(shortDate(new Date(2026, 10, 10, 9, 0).getTime(), now)).toBe('Yesterday')
  expect(shortDate(new Date(2026, 10, 9, 9, 0).getTime(), now)).toBe('Mon')
  expect(shortDate(new Date(2026, 9, 2).getTime(), now)).toBe('Oct 2')
  expect(shortDate(new Date(2025, 9, 2).getTime(), now)).toBe('Oct 2, 2025')
})

test('video lengths read like a player shows them', () => {
  expect(durationLabel(7_400)).toBe('0:07')
  expect(durationLabel(65_000)).toBe('1:05')
  expect(durationLabel(3_725_000)).toBe('1:02:05')
})

test('a found phone names every route it is on, the relay last', () => {
  expect(routesLabel('lan', ['lan', 'tailscale', 'relay'])).toBe('Same Wi-Fi + Tailscale + Relay')
  expect(routesLabel('relay', ['relay'])).toBe('Relay')
  expect(routesLabel('lan', ['lan'])).toBe('Same Wi-Fi')
})
