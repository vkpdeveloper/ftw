import { describe, expect, test } from 'bun:test'
import { clockText, lengthText, parseClock, readDuration, readTime } from '../src/shared/barclock'

// 8:00 PM local time, so "alarm in" rows have a fixed ring time.
const NOW = new Date(2026, 11, 13, 20, 0).getTime()
const h12 = { hour12: true, now: NOW }
const h24 = { hour12: false, now: NOW }
const set = (text: string, options = h12) => parseClock(text, options)?.set ?? null
const title = (text: string, options = h12) => parseClock(text, options)?.title ?? null

describe('alarms at a time', () => {
  test('the ways people type one', () => {
    expect(set('alarm 7am')).toEqual({ kind: 'alarm', hour: 7, minute: 0 })
    expect(set('alarm 7 am')).toEqual({ kind: 'alarm', hour: 7, minute: 0 })
    expect(set('Alarm 6:45')).toEqual({ kind: 'alarm', hour: 6, minute: 45 })
    expect(set('alarm 7.30pm')).toEqual({ kind: 'alarm', hour: 19, minute: 30 })
    expect(set('alarm at 18:15')).toEqual({ kind: 'alarm', hour: 18, minute: 15 })
    expect(set('set an alarm for 6am')).toEqual({ kind: 'alarm', hour: 6, minute: 0 })
    expect(set('wake me at 7')).toEqual({ kind: 'alarm', hour: 7, minute: 0 })
    expect(set('wake me up at 5:30 a.m.')).toEqual({ kind: 'alarm', hour: 5, minute: 30 })
    expect(set('alarm 0730')).toEqual({ kind: 'alarm', hour: 7, minute: 30 })
    expect(set('alarm noon')).toEqual({ kind: 'alarm', hour: 12, minute: 0 })
  })

  test('12 AM is midnight and 12 PM is noon', () => {
    expect(set('alarm 12am')).toEqual({ kind: 'alarm', hour: 0, minute: 0 })
    expect(set('alarm 12pm')).toEqual({ kind: 'alarm', hour: 12, minute: 0 })
  })

  test('a label after "for"', () => {
    expect(set('alarm 7am for gym')).toEqual({ kind: 'alarm', hour: 7, minute: 0, label: 'gym' })
    expect(title('alarm 7am for gym')).toBe('Alarm at 7:00 AM: gym')
    // While "for" is still being typed the row stays as it was.
    expect(set('alarm 7am fo')).toEqual({ kind: 'alarm', hour: 7, minute: 0 })
  })

  test('the row says the time on this computer’s clock', () => {
    expect(title('alarm 6:45')).toBe('Alarm at 6:45 AM')
    expect(title('alarm 6:45', h24)).toBe('Alarm at 06:45')
    expect(title('alarm 7pm', h24)).toBe('Alarm at 19:00')
  })

  test('not an alarm the phone can take', () => {
    for (const text of ['alarm', 'alarm 25', 'alarm 7:75', 'alarm 13pm', 'alarm 7am gym', 'alarm sometime', 'alarms', 'alarm 0am']) expect(set(text)).toBeNull()
  })
})

describe('alarms in some minutes', () => {
  test('a length from now, with when it rings', () => {
    expect(set('alarm in 45 min')).toEqual({ kind: 'alarm', inMinutes: 45 })
    expect(set('wake me in 1h30')).toEqual({ kind: 'alarm', inMinutes: 90 })
    expect(set('alarm in an hour for tea')).toEqual({ kind: 'alarm', inMinutes: 60, label: 'tea' })
    const row = parseClock('alarm in 45 min', h12)!
    expect(row.title).toBe('Alarm in 45 min')
    expect(row.detail).toBe('Rings at 8:45 PM')
  })

  test('within a day, whole minutes', () => {
    expect(set('alarm in 90 s')).toEqual({ kind: 'alarm', inMinutes: 2 })
    expect(set('alarm in 25 h')).toBeNull()
  })
})

describe('timers', () => {
  test('the ways people type one', () => {
    expect(set('timer 10 min')).toEqual({ kind: 'timer', seconds: 600 })
    expect(set('timer 10')).toEqual({ kind: 'timer', seconds: 600 })
    expect(set('timer 1h30')).toEqual({ kind: 'timer', seconds: 5400 })
    expect(set('timer 1h 30m')).toEqual({ kind: 'timer', seconds: 5400 })
    expect(set('timer 1 hour and 30 minutes')).toEqual({ kind: 'timer', seconds: 5400 })
    expect(set('timer for 90s')).toEqual({ kind: 'timer', seconds: 90 })
    expect(set('timer 2m30')).toEqual({ kind: 'timer', seconds: 150 })
    expect(set('timer 1.5 h')).toEqual({ kind: 'timer', seconds: 5400 })
    expect(set('start a timer for half an hour')).toEqual({ kind: 'timer', seconds: 1800 })
    expect(set('10 min timer')).toEqual({ kind: 'timer', seconds: 600 })
  })

  test('a label after "for"', () => {
    expect(set('timer 10 min for pasta')).toEqual({ kind: 'timer', seconds: 600, label: 'pasta' })
    expect(set('timer for 10 min for pasta')).toEqual({ kind: 'timer', seconds: 600, label: 'pasta' })
    expect(set('timer 10 for eggs')).toEqual({ kind: 'timer', seconds: 600, label: 'eggs' })
    expect(set('10 min timer for tea')).toEqual({ kind: 'timer', seconds: 600, label: 'tea' })
    expect(title('timer 1h30 for pasta')).toBe('Timer 1 h 30 min: pasta')
  })

  test('not a timer the phone can take', () => {
    for (const text of ['timer', 'timer 0', 'timer 25 h', 'timer 10x', 'timer 30 min 1 h', 'kitchen timer', 'timer soon']) expect(set(text)).toBeNull()
  })
})

describe('the pieces', () => {
  test('times', () => {
    expect(readTime('7am for gym')).toEqual({ hour: 7, minute: 0, rest: ' for gym' })
    expect(readTime('midnight')).toEqual({ hour: 0, minute: 0, rest: '' })
    expect(readTime('7x')).toBeNull()
  })

  test('lengths', () => {
    expect(readDuration('45')).toEqual({ seconds: 2700, rest: '' })
    expect(readDuration('1h30 for tea')).toEqual({ seconds: 5400, rest: ' for tea' })
    expect(readDuration('tea')).toBeNull()
  })

  test('words', () => {
    expect(clockText(0, 5, true)).toBe('12:05 AM')
    expect(clockText(13, 0, false)).toBe('13:00')
    expect(lengthText(3725)).toBe('1 h 2 min 5 s')
  })
})
