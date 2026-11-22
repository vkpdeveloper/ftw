import { expect, test } from 'bun:test'
import { BACK_AFTER_MS, connectNotice } from '../src/main/notices'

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
