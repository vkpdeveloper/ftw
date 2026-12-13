import { describe, expect, test } from 'bun:test'
import { retryWaiting } from '../src/renderer/lib/retry'

describe('Try again', () => {
  const failed = { state: 'error', code: 'timeout' }

  test('waits while the request still shows the failure it was pressed on', () => {
    expect(retryWaiting(failed, failed)).toBe(true)
  })

  test('stops waiting once the request answers, good or bad', () => {
    expect(retryWaiting(failed, { state: 'ready', data: {} })).toBe(false)
    expect(retryWaiting(failed, { state: 'error', code: 'timeout' })).toBe(false)
  })

  test('is not waiting before it is pressed', () => {
    expect(retryWaiting(null, failed)).toBe(false)
  })
})
