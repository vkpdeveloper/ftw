import { expect, test } from 'bun:test'
import { freshSampleDue, IDLE_BACKOFF_S, IDLE_SAMPLE_MS, parseLsappinfo } from '../src/main/activitycore'

test('the app in front is read from lsappinfo info', () => {
  const info = '"Safari" ASN:0x0-0x1d01d:\n    pid = 6131 type="Foreground" flavor=3 Version="18.4"\n'
  expect(parseLsappinfo(info)).toEqual({ name: 'Safari', pid: 6131 })
  // The -only form some versions print.
  expect(parseLsappinfo('"LSDisplayName"="Terminal"\n"pid"=414\n')).toEqual({ name: 'Terminal', pid: 414 })
  expect(parseLsappinfo('')).toBeNull()
})

test('someone at the keys gets a fresh read of the app in front every sample', () => {
  expect(freshSampleDue(0, 5000, true)).toBe(true)
  expect(freshSampleDue(IDLE_BACKOFF_S - 1, 1, true)).toBe(true)
})

test('an idle computer reads the app in front again only now and then', () => {
  expect(freshSampleDue(IDLE_BACKOFF_S, 5000, true)).toBe(false)
  expect(freshSampleDue(90, IDLE_SAMPLE_MS - 1, true)).toBe(false)
  expect(freshSampleDue(90, IDLE_SAMPLE_MS, true)).toBe(true)
  // With nothing read yet there is nothing to count the time to.
  expect(freshSampleDue(90, 0, false)).toBe(true)
})
