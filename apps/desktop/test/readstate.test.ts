import { describe, expect, test } from 'bun:test'
import type { SmsThread } from '../src/shared/protocol'
import { applyReads, isUnread, markRead, pruneReads, READ_MARK_DAYS, withThreadsRead } from '../src/shared/readstate'

const thread = (threadId: string, time: number, unread: boolean | number): SmsThread => ({
  threadId,
  address: `+9198${threadId}`,
  snippet: 'hi',
  time,
  unread: unread as boolean,
})

describe('read on the computer', () => {
  test('a thread read here shows read until a newer text comes in', () => {
    const marks = markRead({}, thread('1', 100, 2))
    expect(applyReads([thread('1', 100, 2)], marks)[0]!.unread).toBe(false)
    expect(applyReads([thread('1', 101, 3)], marks)[0]!.unread).toBe(3 as unknown as boolean)
  })

  test('nothing to change gives the same array back', () => {
    const threads = [thread('1', 100, false), thread('2', 100, 1)]
    expect(applyReads(threads, {})).toBe(threads)
    expect(applyReads(threads, { 1: 100 })).toBe(threads)
  })

  test('marking again keeps the newest time', () => {
    const marks = markRead({}, thread('1', 200, true))
    expect(markRead(marks, thread('1', 100, true))).toBe(marks)
    expect(markRead(marks, thread('1', 300, true))).toEqual({ 1: 300 })
  })

  test('unread counts and booleans both count', () => {
    expect(isUnread(thread('1', 1, 0))).toBe(false)
    expect(isUnread(thread('1', 1, 4))).toBe(true)
    expect(isUnread(thread('1', 1, true))).toBe(true)
    expect(isUnread(thread('1', 1, false))).toBe(false)
  })
})

describe('the phone catches up', () => {
  const now = 1_000 * 86_400_000

  test('a mark goes once the phone shows the thread read, or a newer text came', () => {
    const t = now - 60_000
    const marks = { 1: t, 2: t, 3: t }
    const threads = [thread('1', t, false), thread('2', t + 50, 1), thread('3', t, 1)]
    expect(pruneReads(marks, threads, now)).toEqual({ 3: t })
  })

  test('threads past the list keep their mark until it is old', () => {
    const old = now - (READ_MARK_DAYS + 1) * 86_400_000
    expect(pruneReads({ 9: now - 1000, 8: old }, [], now)).toEqual({ 9: now - 1000 })
    const marks = { 9: now - 1000 }
    expect(pruneReads(marks, [], now)).toBe(marks)
  })

  test('threads read on the phone show read at once', () => {
    const threads = [thread('1', 100, 2), thread('2', 100, true), thread('3', 100, false)]
    const next = withThreadsRead(threads, ['1', '3'])
    expect(next.map((t) => isUnread(t))).toEqual([false, true, false])
    expect(withThreadsRead(threads, ['3', '7'])).toBe(threads)
  })
})
