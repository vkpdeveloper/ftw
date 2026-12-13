import { expect, test } from 'bun:test'
import { callHistoryNote, callLine, callTitle, groupCalls, isMissed } from '../src/renderer/lib/callLog'
import type { CallLogEntry } from '../src/shared/protocol'

const now = new Date(2026, 10, 11, 21, 41).getTime()
const at = (day: number, hour: number) => new Date(2026, 10, day, hour, 0).getTime()
const call = (callId: string, fields: Partial<CallLogEntry>): CallLogEntry => ({ callId, number: '', type: 'in', time: 0, duration: 0, ...fields })

test('a call line says what happened and, when picked up, how long', () => {
  expect(callLine({ type: 'missed', video: false, duration: 0 })).toBe('Missed')
  expect(callLine({ type: 'out', video: false, duration: 252_000 })).toBe('Outgoing, 4:12')
  expect(callLine({ type: 'in', video: true, duration: 45_000 })).toBe('Incoming video, 0:45')
  expect(callLine({ type: 'out', video: false, duration: 0 })).toBe('Outgoing')
  expect(callLine({ type: 'rejected', video: false, duration: 0 })).toBe('Declined')
})

test('a private number has a title even with nothing to show', () => {
  expect(callTitle({ name: 'Mom', number: '9800000011', hidden: false })).toBe('Mom')
  expect(callTitle({ number: '', hidden: true })).toBe('Private number')
  expect(callTitle({ number: '555 0100', hidden: false })).toBe('555 0100')
})

test('missed and declined calls count as missed', () => {
  expect(isMissed({ type: 'missed' })).toBe(true)
  expect(isMissed({ type: 'rejected' })).toBe(true)
  expect(isMissed({ type: 'in' })).toBe(false)
})

test('calls group by day, newest first, and back-to-back ones from one number join', () => {
  const days = groupCalls(
    [
      call('1', { number: '+91 98000 00011', name: 'Mom', type: 'missed', time: at(11, 20) }),
      call('2', { number: '9800000011', type: 'missed', time: at(11, 19), new: true }),
      call('3', { number: '9800000011', type: 'in', time: at(11, 18), duration: 60_000 }),
      call('4', { number: '555 0100', type: 'out', time: at(10, 9) }),
      call('5', { hidden: true, type: 'missed', time: at(10, 8) }),
      call('6', { hidden: true, type: 'missed', time: at(10, 7) }),
    ],
    now,
  )
  expect(days.map((d) => d.day)).toEqual(['Today', 'Yesterday'])
  expect(days[0].rows.map((r) => [r.key, r.type, r.count, r.fresh])).toEqual([
    ['1', 'missed', 2, true],
    ['3', 'in', 1, false],
  ])
  expect(days[0].rows[0].name).toBe('Mom')
  expect(days[1].rows.map((r) => [r.key, r.count, r.hidden])).toEqual([
    ['4', 1, false],
    ['5', 2, true],
  ])
})

test('the call history line: nothing while it shows, the switch when it is off, plain words on a build without the call log', () => {
  expect(callHistoryNote({ hasLog: true, logShared: true })).toBeNull()
  expect(callHistoryNote({ hasLog: false, logShared: true })).toContain('turn on Settings > Computers > Call history')
  const play = callHistoryNote({ hasLog: false, logShared: false })
  expect(play).toBe("This phone's version of CalmOS can't read the call log, so call history isn't shown here.")
  expect(play).not.toContain('turn on')
})
