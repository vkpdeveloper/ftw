import { expect, test } from 'bun:test'
import { parseTaskLine, taskWhen } from '../src/renderer/lib/taskLine'

// The phone's TaskLineParserTest table, so a line typed here lands where it
// would on the phone. Today is Thu 5 Nov 2026.
const at = (hour: number, day = 5) => new Date(2026, 10, day, hour).getTime()
const parse = (line: string, now = at(14), dayFirst = true) => parseTaskLine(line, now, dayFirst)
const lands = (line: string, text: string, date: string, time?: string, now = at(14)) =>
  expect(parse(line, now)).toEqual({ text, date, time })

test('relative days', () => {
  lands('Call mom tomorrow 9pm', 'Call mom', '2026-11-06', '21:00')
  lands('Call mom tmrw', 'Call mom', '2026-11-06')
  lands('Pay rent today', 'Pay rent', '2026-11-05')
  lands('Pack day after tomorrow', 'Pack', '2026-11-07')
  lands('Renew passport in 3 days', 'Renew passport', '2026-11-08')
  lands('Book flights in 2 weeks', 'Book flights', '2026-11-19')
  lands('Clean garage this weekend', 'Clean garage', '2026-11-07')
  lands('Plan sprint next week', 'Plan sprint', '2026-11-09')
})

test('weekdays are the coming one, never today', () => {
  lands('Send report friday', 'Send report', '2026-11-06')
  lands('Send report on fri', 'Send report', '2026-11-06')
  lands('Standup thursday', 'Standup', '2026-11-12')
  lands('Dinner next friday', 'Dinner', '2026-11-13')
})

test('short weekday names need a little word or the end of the line', () => {
  expect(parse('Sat down with Aman').date).toBeUndefined()
  lands('Laundry sat', 'Laundry', '2026-11-07')
  lands('Laundry on sun', 'Laundry', '2026-11-08')
})

test('calendar dates', () => {
  for (const line of ['Dentist 8 nov', 'Dentist nov 8', 'Dentist 8th november', 'Dentist 8 november 26', 'Dentist 8/11']) {
    lands(line, 'Dentist', '2026-11-08')
  }
  lands('Dentist 8th november 10:30', 'Dentist', '2026-11-08', '10:30')
  lands('Dentist on 8 nov at 4pm', 'Dentist', '2026-11-08', '16:00')
  expect(parse('Dentist 12/8', at(14), false).date).toBe('2026-12-08')
  expect(parse('Taxes 1 mar').date).toBe('2027-03-01')
  expect(parse('Taxes 1 mar 2025').date).toBeUndefined()
})

test('a time alone is today when ahead, otherwise tomorrow', () => {
  lands('Gym 7pm', 'Gym', '2026-11-05', '19:00')
  lands('Gym 9am', 'Gym', '2026-11-06', '09:00')
  lands('Lunch at noon', 'Lunch', '2026-11-06', '12:00')
  lands('Report 21:00', 'Report', '2026-11-05', '21:00')
  lands('Gym at 7', 'Gym', '2026-11-05', '19:00')
  lands('Gym at 7', 'Gym', '2026-11-06', '07:00', at(21))
  lands('Call at 9:30', 'Call', '2026-11-05', '21:30')
  lands('Call tomorrow at 3', 'Call', '2026-11-06', '15:00')
  lands('Run tomorrow morning', 'Run', '2026-11-06', '09:00')
  lands('Call dad this evening', 'Call dad', '2026-11-05', '18:00')
})

test('words that only look like days stay put', () => {
  for (const line of ["Finish today's notes", 'Log in to the bank', 'Buy 2 apples', 'Morning pages', 'Meet at 5th avenue', 'tomorrow']) {
    expect(parse(line)).toEqual({ text: line })
  }
})

test('relative days count from the task day after midnight', () => {
  // 01:00 Fri is still Thursday's task day, so tomorrow is Friday.
  lands('Call mom tomorrow', 'Call mom', '2026-11-06', undefined, at(1, 6))
})

test('days and times read like the phone', () => {
  expect(taskWhen.day('2026-11-06', '2026-11-05')).toBe('Tomorrow')
  expect(taskWhen.time('21:00', false)).toBe('9 pm')
  expect(taskWhen.time('10:30', false)).toBe('10:30 am')
  expect(taskWhen.time('21:00', true)).toBe('21:00')
})
