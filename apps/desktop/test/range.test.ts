import { expect, test } from 'bun:test'
import { parseRange, partialHeaders } from '../src/main/range'

test('a player range keeps the end it asked for, open or not', () => {
  expect(parseRange('bytes=0-')).toEqual({ first: 0, last: null })
  expect(parseRange('bytes=10225427-')).toEqual({ first: 10_225_427, last: null })
  expect(parseRange('bytes=5000000-5000099')).toEqual({ first: 5_000_000, last: 5_000_099 })
  expect(parseRange(null)).toEqual({ first: 0, last: null })
})

test('ranges a player never sends are refused', () => {
  expect(parseRange('bytes=-500')).toBeNull()
  expect(parseRange('bytes=0-10,20-30')).toBeNull()
  expect(parseRange('bytes=50-10')).toBeNull()
  expect(parseRange('items=0-')).toBeNull()
})

test('the answer names the exact bytes and the whole size', () => {
  expect(partialHeaders(100, 149, 1000, 'video/mp4')).toMatchObject({
    'content-range': 'bytes 100-149/1000',
    'content-length': '50',
    'accept-ranges': 'bytes',
    'content-type': 'video/mp4',
  })
})
