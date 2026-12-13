import { expect, jest, test } from 'bun:test'
import type { SecureChannel } from '../src/core/channel'
import { encodeStreamChunks, KIND_JSON, LIVE_ACK_EVERY, Peer, QUIET_ACK_MS } from '../src/core/peer'

function fakeChannel() {
  const acks: Array<{ stream: number; bytes: number }> = []
  const channel = {
    onMessage: (_plaintext: Buffer) => {},
    onClose: (_error?: Error) => {},
    closed: false,
    send(plaintext: Buffer) {
      if (plaintext[0] !== KIND_JSON) return
      const message = JSON.parse(plaintext.subarray(1).toString('utf8'))
      if (message.t === 'stream.ack') acks.push({ stream: message.stream, bytes: message.bytes })
    },
    close(error?: Error) {
      if (channel.closed) return
      channel.closed = true
      channel.onClose(error)
    },
    pendingBytes: 0,
  }
  const chunk = (stream: number, size: number) => {
    for (const part of encodeStreamChunks(stream, Buffer.alloc(size, 1))) channel.onMessage(part)
  }
  return { channel, acks, chunk }
}

test('a live stream that goes quiet gets what came since the last ack acked', () => {
  jest.useFakeTimers()
  try {
    const { channel, acks, chunk } = fakeChannel()
    const peer = new Peer(channel as unknown as SecureChannel, 'desktop')
    peer.acceptStream(2, { data: () => {}, end: () => {} }, { ackEvery: LIVE_ACK_EVERY })
    chunk(2, 40_000)
    chunk(2, 20_000)
    // The 32 KB step acks at once; the rest waits while frames keep coming.
    expect(acks).toEqual([{ stream: 2, bytes: 40_000 }])
    jest.advanceTimersByTime(QUIET_ACK_MS - 10)
    chunk(2, 1_000)
    jest.advanceTimersByTime(QUIET_ACK_MS - 10)
    expect(acks).toHaveLength(1)
    // A still screen: the last 21 KB are acked, not left waiting for the next change.
    jest.advanceTimersByTime(20)
    expect(acks).toEqual([
      { stream: 2, bytes: 40_000 },
      { stream: 2, bytes: 61_000 },
    ])
    // Nothing more to ack: no more acks.
    jest.advanceTimersByTime(QUIET_ACK_MS * 4)
    expect(acks).toHaveLength(2)
    peer.close()
  } finally {
    jest.useRealTimers()
  }
})

test('file streams keep their megabyte step, and an ended stream is not acked', () => {
  jest.useFakeTimers()
  try {
    const { channel, acks, chunk } = fakeChannel()
    const peer = new Peer(channel as unknown as SecureChannel, 'desktop')
    peer.acceptStream(4, { data: () => {}, end: () => {} })
    peer.acceptStream(6, { data: () => {}, end: () => {} }, { ackEvery: LIVE_ACK_EVERY })
    chunk(4, 20_000)
    chunk(6, 1_000)
    peer.cancelIncoming(6)
    jest.advanceTimersByTime(QUIET_ACK_MS * 4)
    expect(acks).toEqual([])
    peer.close()
  } finally {
    jest.useRealTimers()
  }
})
