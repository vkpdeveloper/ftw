import { describe, expect, test } from 'bun:test'
import type { SecureChannel } from '../src/core/channel'
import { encodeJson, LIVE_ACK_EVERY, LIVE_QUEUED_STREAM_BYTES, MAX_QUEUED_STREAM_BYTES, MAX_STREAM_CHUNK, Peer } from '../src/core/peer'

/** A channel whose socket buffer only empties when the test says so. */
class FakeChannel {
  onMessage: (plaintext: Buffer) => void = () => {}
  onClose: (error?: Error) => void = () => {}
  pendingBytes = 0
  sent: Buffer[] = []
  private waiters: (() => void)[] = []

  send(plaintext: Buffer) {
    this.sent.push(plaintext)
    this.pendingBytes += plaintext.length
  }

  waitForRoom(limit: number): Promise<void> {
    if (this.pendingBytes <= limit) return Promise.resolve()
    return new Promise((resolve) => this.waiters.push(resolve))
  }

  /** The socket wrote everything out ('drain'). */
  drain() {
    this.pendingBytes = 0
    const waiters = this.waiters
    this.waiters = []
    for (const wake of waiters) wake()
  }

  close() {
    this.onClose(new Error('closed'))
  }

  /** The phone said something. */
  hear(message: object) {
    for (const part of encodeJson(message as never)) this.onMessage(part)
  }
}

const tick = () => new Promise((resolve) => setTimeout(resolve, 0))

function setup() {
  const channel = new FakeChannel()
  const peer = new Peer(channel as unknown as SecureChannel, 'desktop')
  return { channel, peer }
}

/** Starts a file of [chunks] full chunks and lets it run until it waits for room. */
async function startFile(peer: Peer, chunks: number) {
  const stream = peer.allocStream()
  const done = peer.sendStream(stream, [Buffer.alloc(chunks * MAX_STREAM_CHUNK, 1)])
  await tick()
  return { stream, done }
}

const chunkBytes = (channel: FakeChannel) => channel.sent.filter((p) => p[0] === 0x02).reduce((n, p) => n + p.length, 0)

describe('stream bytes queued in the socket', () => {
  test('a lone file keeps up to 512 KB queued', async () => {
    const { channel, peer } = setup()
    const { done } = await startFile(peer, 20)
    expect(peer.streamRoom()).toBe(MAX_QUEUED_STREAM_BYTES)
    expect(channel.pendingBytes).toBeGreaterThan(MAX_QUEUED_STREAM_BYTES)
    expect(channel.pendingBytes).toBeLessThanOrEqual(MAX_QUEUED_STREAM_BYTES + MAX_STREAM_CHUNK + 5)
    while (channel.pendingBytes > 0) {
      channel.drain()
      await tick()
    }
    expect(await done).toBe(true)
    expect(chunkBytes(channel)).toBe(20 * (MAX_STREAM_CHUNK + 5))
    peer.close()
  })

  test('while a screen share comes in, a file keeps at most about 64 KB queued', async () => {
    const { channel, peer } = setup()
    peer.acceptStream(2, { data: () => {}, end: () => {} }, { ackEvery: LIVE_ACK_EVERY })
    expect(peer.streamRoom()).toBe(LIVE_QUEUED_STREAM_BYTES)
    const { done } = await startFile(peer, 20)
    expect(channel.pendingBytes).toBeLessThanOrEqual(LIVE_QUEUED_STREAM_BYTES + MAX_STREAM_CHUNK + 5)
    // A touch goes out behind only that much.
    peer.send({ t: 'control.tap', x: 1, y: 2 })
    const touchAt = channel.sent.findIndex((p) => p[0] === 0x01 && p.toString('utf8', 1).includes('control.tap'))
    const ahead = channel.sent.slice(0, touchAt).filter((p) => p[0] === 0x02).reduce((n, p) => n + p.length, 0)
    expect(ahead).toBeLessThanOrEqual(LIVE_QUEUED_STREAM_BYTES + MAX_STREAM_CHUNK + 5)
    // The share ends: the file goes back to the larger queue and still finishes whole.
    channel.hear({ t: 'stream.end', stream: 2 })
    expect(peer.streamRoom()).toBe(MAX_QUEUED_STREAM_BYTES)
    while (channel.pendingBytes > 0) {
      channel.drain()
      await tick()
    }
    expect(await done).toBe(true)
    expect(chunkBytes(channel)).toBe(20 * (MAX_STREAM_CHUNK + 5))
    peer.close()
  })

  test('a share that starts mid-file tightens the queue from the next refill', async () => {
    const { channel, peer } = setup()
    const { done } = await startFile(peer, 30)
    expect(channel.pendingBytes).toBeGreaterThan(MAX_QUEUED_STREAM_BYTES)
    peer.acceptStream(4, { data: () => {}, end: () => {} }, { live: true })
    channel.drain()
    await tick()
    expect(channel.pendingBytes).toBeLessThanOrEqual(LIVE_QUEUED_STREAM_BYTES + MAX_STREAM_CHUNK + 5)
    peer.cancelIncoming(4)
    while (channel.pendingBytes > 0) {
      channel.drain()
      await tick()
    }
    expect(await done).toBe(true)
    peer.close()
  })

  test('a request waiting for its answer tightens it; one that only names a stream does not', async () => {
    const { channel, peer } = setup()
    const put = peer.request('files.put', { path: '/x', name: 'a', size: 1, stream: 3 })
    put.catch(() => {})
    expect(peer.streamRoom()).toBe(MAX_QUEUED_STREAM_BYTES)
    const list = peer.request('files.list', { path: '/' })
    expect(peer.streamRoom()).toBe(LIVE_QUEUED_STREAM_BYTES)
    const id = JSON.parse(channel.sent.at(-1)!.toString('utf8', 1)).id
    channel.hear({ t: 'ok', re: id })
    await list
    expect(peer.streamRoom()).toBe(MAX_QUEUED_STREAM_BYTES)
    peer.close()
  })

  test('other incoming streams, such as a file from the phone, do not count as live', () => {
    const { peer } = setup()
    peer.acceptStream(2, { data: () => {}, end: () => {} })
    expect(peer.streamRoom()).toBe(MAX_QUEUED_STREAM_BYTES)
    peer.close()
  })
})
