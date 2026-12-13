import { describe, expect, test } from 'bun:test'
import type { SmsThread } from '../src/shared/protocol'
import { applyReads, isUnread, markRead, newestTime, pruneReads, READ_MARK_DAYS, readMarksFrom, showsNewest, withThreadsRead } from '../src/shared/readstate'

const thread = (threadId: string | number, time: number, unread: boolean | number): SmsThread => ({
  threadId: threadId as string,
  address: `+9198${threadId}`,
  snippet: 'hi',
  time,
  unread: unread as boolean,
})

const DAY = 86_400_000

describe('read on the computer', () => {
  test('a thread read here shows read until a newer text comes in', () => {
    const marks = markRead({}, thread('1', 100, 2), 5_000)
    expect(applyReads([thread('1', 100, 2)], marks)[0]!.unread).toBe(false)
    expect(applyReads([thread('1', 101, 3)], marks)[0]!.unread).toBe(3 as unknown as boolean)
  })

  test('nothing to change gives the same array back', () => {
    const threads = [thread('1', 100, false), thread('2', 100, 1)]
    expect(applyReads(threads, {})).toBe(threads)
    expect(applyReads(threads, { 1: { time: 100, at: 100 } })).toBe(threads)
  })

  test('marking again keeps the newest time', () => {
    const marks = markRead({}, thread('1', 200, true), 1_000)
    expect(markRead(marks, thread('1', 100, true), 2_000)).toBe(marks)
    expect(markRead(marks, thread('1', 300, true), 3_000)).toEqual({ 1: { time: 300, at: 3_000 } })
  })

  test('unread counts and booleans both count', () => {
    expect(isUnread(thread('1', 1, 0))).toBe(false)
    expect(isUnread(thread('1', 1, 4))).toBe(true)
    expect(isUnread(thread('1', 1, true))).toBe(true)
    expect(isUnread(thread('1', 1, false))).toBe(false)
  })

  test("the phone's numeric thread ids match marks kept as strings", () => {
    const marks = markRead({}, thread(7, 100, 2), 1_000)
    expect(Object.keys(marks)).toEqual(['7'])
    expect(applyReads([thread(7, 100, 2)], marks)[0]!.unread).toBe(false)
  })

  test('only marks in the stored shape are read back', () => {
    expect(readMarksFrom({ 1: { time: 100, at: 200 }, 2: 300, 3: { time: 'x', at: 1 } })).toEqual({ 1: { time: 100, at: 200 } })
    expect(readMarksFrom(null)).toEqual({})
  })
})

describe('the phone catches up', () => {
  const now = 1_000 * DAY

  test('a mark goes once the phone shows the thread read, or a newer text came', () => {
    const t = now - 60_000
    const mark = { time: t, at: t }
    const marks = { 1: mark, 2: mark, 3: mark }
    const threads = [thread('1', t, false), thread('2', t + 50, 1), thread('3', t, 1)]
    expect(pruneReads(marks, threads, now)).toEqual({ 3: mark })
  })

  test("numeric thread ids from the phone end their marks too", () => {
    const t = now - 60_000
    const marks = { 7: { time: t, at: t }, 8: { time: t, at: t } }
    expect(pruneReads(marks, [thread(7, t, 0), thread(8, t, 2)], now)).toEqual({ 8: { time: t, at: t } })
  })

  test('threads past the list keep their mark until it is old', () => {
    const old = now - (READ_MARK_DAYS + 1) * DAY
    expect(pruneReads({ 9: { time: now - 1000, at: now - 1000 }, 8: { time: old, at: old } }, [], now)).toEqual({ 9: { time: now - 1000, at: now - 1000 } })
    const marks = { 9: { time: now - 1000, at: now - 1000 } }
    expect(pruneReads(marks, [], now)).toBe(marks)
  })

  test('an old conversation read today keeps its mark: age counts from the reading, not the text', () => {
    const text = now - 40 * DAY
    const marks = markRead({}, thread('4', text, 1), now)
    expect(pruneReads(marks, [thread('4', text, 1)], now + DAY)).toBe(marks)
    expect(pruneReads(marks, [thread('4', text, 1)], now + (READ_MARK_DAYS + 1) * DAY)).toEqual({})
  })

  test('threads read on the phone show read at once', () => {
    const threads = [thread('1', 100, 2), thread('2', 100, true), thread('3', 100, false)]
    const next = withThreadsRead(threads, ['1', '3'])
    expect(next.map((t) => isUnread(t))).toEqual([false, true, false])
    expect(withThreadsRead(threads, ['3', '7'])).toBe(threads)
  })

  test('a read event matches numeric thread ids', () => {
    const threads = [thread(12, 100, 2), thread(13, 100, 1)]
    expect(withThreadsRead(threads, ['12']).map((t) => isUnread(t))).toEqual([false, true])
  })
})

describe('a conversation counts as read only once its newest text shows', () => {
  test('texts that hold the thread’s newest text count', () => {
    expect(showsNewest(thread('1', 100, 1), { threadId: '1', newest: 100 })).toBe(true)
    // The thread list is behind the texts: what shows still covers it.
    expect(showsNewest(thread('1', 100, 1), { threadId: '1', newest: 120 })).toBe(true)
    expect(showsNewest(thread(7, 100, 1), { threadId: '7', newest: 100 })).toBe(true)
  })

  test('an earlier answer kept on screen while a newer one loads does not count', () => {
    // A text came in at 150: the thread list has it, the texts on screen are from before it.
    expect(showsNewest(thread('1', 150, 2), { threadId: '1', newest: 100 })).toBe(false)
  })

  test('another thread’s texts, none, or nothing loaded do not count', () => {
    expect(showsNewest(thread('1', 100, 1), { threadId: '2', newest: 200 })).toBe(false)
    expect(showsNewest(thread('1', 100, 1), { threadId: '1', newest: null })).toBe(false)
    expect(showsNewest(thread('1', 100, 1), null)).toBe(false)
  })

  test('the newest of the texts loaded', () => {
    expect(newestTime([{ time: 5 }, { time: 9 }, { time: 7 }])).toBe(9)
    expect(newestTime([])).toBe(null)
  })
})
