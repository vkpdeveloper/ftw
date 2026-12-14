import { expect, test } from 'bun:test'
import { createHash } from 'node:crypto'
import type { SecureChannel } from '../src/core/channel'
import { encodeJson, encodeStreamChunks, LIVE_ACK_EVERY, Peer, type Wire } from '../src/core/peer'

function fakeChannel() {
  const channel = {
    onMessage: (_plaintext: Buffer) => {},
    onClose: (_error?: Error) => {},
    closed: false,
    send(_plaintext: Buffer) {},
    close(error?: Error) {
      if (channel.closed) return
      channel.closed = true
      channel.onClose(error)
    },
    pendingBytes: 0,
  }
  const chunk = (stream: number, bytes: Buffer) => {
    for (const part of encodeStreamChunks(stream, bytes)) channel.onMessage(part)
  }
  const message = (m: Wire) => {
    for (const part of encodeJson(m)) channel.onMessage(part)
  }
  return { channel, chunk, message }
}

const sha = (b: Buffer) => createHash('sha256').update(b).digest('hex')

test('a file stream ends well only when its SHA-256 matches', () => {
  const { channel, chunk, message } = fakeChannel()
  const peer = new Peer(channel as unknown as SecureChannel, 'desktop')
  const ends: boolean[] = []
  const bytes = Buffer.alloc(5_000, 3)
  peer.acceptStream(2, { data: () => {}, end: (ok) => ends.push(ok) })
  chunk(2, bytes)
  message({ t: 'stream.end', stream: 2, sha256: sha(bytes) })
  peer.acceptStream(4, { data: () => {}, end: (ok) => ends.push(ok) })
  chunk(4, bytes)
  message({ t: 'stream.end', stream: 4, sha256: sha(Buffer.alloc(5_000, 4)) })
  expect(ends).toEqual([true, false])
  peer.close()
})

test('a live stream is not hashed: its end is taken as it comes', () => {
  const { channel, chunk, message } = fakeChannel()
  const peer = new Peer(channel as unknown as SecureChannel, 'desktop')
  const ends: boolean[] = []
  let got = 0
  peer.acceptStream(6, { data: (c) => (got += c.length), end: (ok) => ends.push(ok) }, { ackEvery: LIVE_ACK_EVERY })
  peer.acceptStream(8, { data: () => {}, end: (ok) => ends.push(ok) }, { live: true })
  chunk(6, Buffer.alloc(70_000, 1))
  chunk(8, Buffer.alloc(10, 1))
  // Whatever checksum the phone sends, or none.
  message({ t: 'stream.end', stream: 6, sha256: 'not-checked' })
  message({ t: 'stream.end', stream: 8 })
  expect(got).toBe(70_000)
  expect(ends).toEqual([true, true])
  peer.close()
})

test('a live stream cancelled still ends badly', () => {
  const { channel, message } = fakeChannel()
  const peer = new Peer(channel as unknown as SecureChannel, 'desktop')
  const ends: boolean[] = []
  peer.acceptStream(10, { data: () => {}, end: (ok) => ends.push(ok) }, { ackEvery: LIVE_ACK_EVERY })
  message({ t: 'stream.cancel', stream: 10 })
  expect(ends).toEqual([false])
  peer.close()
})
