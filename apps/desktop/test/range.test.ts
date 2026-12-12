import { expect, test } from 'bun:test'
import { type Segment, SegmentBytes, SegmentReader, parseRange, partialHeaders } from '../src/main/range'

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

const segments = (opened: { offset: number; length: number; cancelled: boolean }[]) => {
  const open = async (offset: number, length: number): Promise<Segment> => {
    const record = { offset, length, cancelled: false }
    opened.push(record)
    const bytes = new SegmentBytes()
    // The phone answers a little later, in two chunks.
    setTimeout(() => {
      if (record.cancelled) return
      bytes.push(new Uint8Array(Math.ceil(length / 2)).fill(offset % 251))
      setTimeout(() => {
        if (record.cancelled) return bytes.end(false)
        bytes.push(new Uint8Array(Math.floor(length / 2)).fill(offset % 251))
        bytes.end(true)
      }, 1)
    }, 1)
    return { length, bytes, cancel: () => (record.cancelled = true) }
  }
  return open
}

test('a video is read a segment at a time, the next one asked for as soon as one has arrived', async () => {
  const opened: { offset: number; length: number; cancelled: boolean }[] = []
  const open = segments(opened)
  const reader = new SegmentReader(await open(0, 10), 0, 24, open, 10)
  const got: number[] = []
  const take = (chunk: Uint8Array) => got.push(chunk.length)

  expect(await reader.pull(take)).toBe(false)
  // The second segment is on its way before the player asks for it.
  expect(opened.map((o) => [o.offset, o.length])).toEqual([
    [0, 10],
    [10, 10],
  ])
  expect(await reader.pull(take)).toBe(false)
  expect(opened.map((o) => [o.offset, o.length])).toEqual([
    [0, 10],
    [10, 10],
    [20, 5],
  ])
  expect(await reader.pull(take)).toBe(true)
  // Never more than one ahead, and nothing past the end.
  expect(opened.length).toBe(3)
  expect(got.reduce((a, b) => a + b, 0)).toBe(25)
})

test('a seek or close cancels the segment coming in and the one ahead', async () => {
  const opened: { offset: number; length: number; cancelled: boolean }[] = []
  const open = segments(opened)
  const reader = new SegmentReader(await open(0, 10), 0, 99, open, 10)
  await reader.pull(() => {})
  expect(opened.length).toBe(2)
  reader.stop()
  await new Promise((resolve) => setTimeout(resolve, 5))
  expect(opened[1].cancelled).toBe(true)
  expect(opened.length).toBe(2)
})

test('a stop while a segment is still being asked for cancels it once it is there', async () => {
  let release: (segment: Segment) => void = () => {}
  let cancelled = false
  const first = new SegmentBytes()
  first.end(true)
  const later = () => new Promise<Segment>((resolve) => (release = resolve))
  const reader = new SegmentReader({ length: 10, bytes: first, cancel: () => {} }, 0, 99, later, 10)
  expect(await reader.pull(() => {})).toBe(false)
  const pulling = reader.pull(() => {})
  reader.stop()
  release({ length: 10, bytes: new SegmentBytes(), cancel: () => (cancelled = true) })
  expect(await pulling).toBe(false)
  expect(cancelled).toBe(true)
})

test('a segment the phone stopped fails the read', async () => {
  const bytes = new SegmentBytes()
  bytes.push(new Uint8Array(3))
  bytes.end(false)
  const reader = new SegmentReader({ length: 10, bytes, cancel: () => {} }, 0, 99, async () => {
    throw new Error('not asked')
  })
  await expect(reader.pull(() => {})).rejects.toThrow('The phone stopped the video')
})
