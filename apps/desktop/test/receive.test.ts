import { expect, mock, test } from 'bun:test'
import { existsSync, mkdtempSync, readFileSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import type { Peer, StreamSink } from '../src/core/peer'
import { MAX_OFFER_BYTES, offerSizeOk } from '../src/main/offersize'

mock.module('electron', () => ({ app: { getPath: () => tmpdir() } }))
const { receiveTo } = await import('../src/main/files')

/** Just the stream side of a peer: what receiveTo accepts, cancels and sends. */
function fakePeer() {
  const sent: object[] = []
  const cancelled: number[] = []
  let sink: StreamSink | null = null
  const peer = {
    send: (message: object) => sent.push(message),
    acceptStream: (_stream: number, next: StreamSink) => (sink = next),
    cancelIncoming: (stream: number) => {
      cancelled.push(stream)
      const current = sink
      sink = null
      current?.end(false)
    },
  }
  return { peer: peer as unknown as Peer, sent, cancelled, sink: () => sink }
}

const offer = (size: number) => ({ stream: 7, name: 'a.bin', size, mime: 'application/octet-stream' })

test('offer sizes outside what a phone could send are refused', () => {
  expect(offerSizeOk(0)).toBe(true)
  expect(offerSizeOk(1234)).toBe(true)
  expect(offerSizeOk(MAX_OFFER_BYTES)).toBe(true)
  expect(offerSizeOk(MAX_OFFER_BYTES + 1)).toBe(false)
  expect(offerSizeOk(-1)).toBe(false)
  expect(offerSizeOk(1.5)).toBe(false)
  expect(offerSizeOk(Number.NaN)).toBe(false)
  expect(offerSizeOk(undefined)).toBe(false)
  expect(offerSizeOk('10')).toBe(false)
})

test('a stream that runs past its declared size is cancelled and its part file deleted', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'calmos-receive-'))
  try {
    const target = join(dir, 'a.bin')
    const { peer, cancelled, sink } = fakePeer()
    const done = receiveTo(peer, offer(4), target, () => {})
    sink()?.data(Buffer.from([1, 2, 3]))
    sink()?.data(Buffer.from([4, 5]))
    expect(await done).toBe(false)
    expect(cancelled).toEqual([7])
    expect(existsSync(target)).toBe(false)
    expect(existsSync(`${target}.part`)).toBe(false)
  } finally {
    rmSync(dir, { recursive: true, force: true })
  }
})

test('a stream within its declared size is saved', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'calmos-receive-'))
  try {
    const target = join(dir, 'a.bin')
    const { peer, cancelled, sink } = fakePeer()
    const done = receiveTo(peer, offer(4), target, () => {})
    sink()?.data(Buffer.from([1, 2, 3, 4]))
    sink()?.end(true)
    expect(await done).toBe(true)
    expect(cancelled).toEqual([])
    expect(Array.from(readFileSync(target))).toEqual([1, 2, 3, 4])
  } finally {
    rmSync(dir, { recursive: true, force: true })
  }
})

test('an offer with no sensible size is refused before anything is written', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'calmos-receive-'))
  try {
    const target = join(dir, 'a.bin')
    const { peer, sent, sink } = fakePeer()
    expect(await receiveTo(peer, offer(-1), target, () => {})).toBe(false)
    expect(sent).toEqual([{ t: 'stream.cancel', stream: 7 }])
    expect(sink()).toBeNull()
    expect(existsSync(`${target}.part`)).toBe(false)
  } finally {
    rmSync(dir, { recursive: true, force: true })
  }
})
