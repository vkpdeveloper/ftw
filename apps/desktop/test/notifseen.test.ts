import { describe, expect, test } from 'bun:test'
import { hasNewNotifs, readSeenMark, seenMark } from '../src/shared/notifseen'

const n = (time: number, fields: { silent?: boolean; dndSilenced?: boolean } = {}) => ({ time, silent: false, ...fields })

describe('notifications dot', () => {
  test('only notifications newer than the last visit count', () => {
    expect(hasNewNotifs([n(100), n(200)], 200)).toBe(false)
    expect(hasNewNotifs([n(100), n(201)], 200)).toBe(true)
  })

  test('silent ones and ones held by the phone\'s Do not disturb never light it', () => {
    expect(hasNewNotifs([n(500, { silent: true }), n(600, { dndSilenced: true })], 0)).toBe(false)
  })

  test('nothing seen yet: anything that would sound counts', () => {
    expect(hasNewNotifs([n(1)], 0)).toBe(true)
    expect(hasNewNotifs([], 0)).toBe(false)
  })

  test('a visit marks now, or the newest notification when the phone clock runs ahead', () => {
    expect(seenMark([n(10), n(20)], 100)).toBe(100)
    expect(seenMark([n(10), n(250)], 100)).toBe(250)
    expect(hasNewNotifs([n(250)], seenMark([n(250)], 100))).toBe(false)
  })

  test('a stored mark reads back as a number, or 0 when missing or broken', () => {
    expect(readSeenMark('1700000000000')).toBe(1700000000000)
    expect(readSeenMark(null)).toBe(0)
    expect(readSeenMark('nope')).toBe(0)
    expect(readSeenMark('-5')).toBe(0)
  })
})
