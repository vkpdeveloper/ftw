import { afterAll, describe, expect, mock, test } from 'bun:test'
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'

mock.module('electron', () => ({ app: { getPath: () => tmpdir() }, nativeImage: {} }))
const { DropRun, sendDropped } = await import('../src/main/mirrordnd')
const { Transfers } = await import('../src/main/files')

const dir = mkdtempSync(join(tmpdir(), 'calmos-drop-'))
afterAll(() => rmSync(dir, { recursive: true, force: true }))
const file = (name: string) => {
  const path = join(dir, name)
  writeFileSync(path, Buffer.alloc(1024, 1))
  return path
}

/** A phone that holds each stream open until it is cancelled or let go. */
function fakePeer() {
  const sent: { t: string; stream?: number }[] = []
  const waiting = new Map<number, (ok: boolean) => void>()
  let next = 1
  const peer = {
    closed: false,
    sent,
    allocStream: () => next++,
    send: (message: { t: string; stream?: number }) => sent.push(message),
    sendStream: (stream: number) => new Promise<boolean>((resolve) => waiting.set(stream, resolve)),
    cancelOutgoing: (stream: number) => {
      sent.push({ t: 'stream.cancel', stream })
      waiting.get(stream)?.(false)
    },
    finish: (stream: number) => waiting.get(stream)?.(true),
    drop: () => {
      peer.closed = true
      for (const resolve of waiting.values()) resolve(false)
    },
  }
  return peer
}

const tick = () => new Promise((resolve) => setTimeout(resolve, 5))

describe('stopping a drop', () => {
  test('Cancel stops the file going now on the wire and sends no more', async () => {
    const peer = fakePeer()
    const run = new DropRun(peer as never)
    const done = sendDropped(peer as never, ['files'], [file('a.txt'), file('b.txt'), file('c.txt')], new Transfers(), run)
    await tick()
    peer.finish(1)
    await tick()
    run.cancel()
    const result = await done
    expect(result).toEqual({ sent: 1, failed: 2, skipped: 0, cancelled: true })
    expect(peer.sent.filter((m) => m.t === 'stream.cancel')).toEqual([{ t: 'stream.cancel', stream: 2 }])
    expect(peer.sent.filter((m) => m.t === 'file.offer').length).toBe(2)
  })

  test('a phone that goes away partway is told apart from a stop', async () => {
    const peer = fakePeer()
    const transfers = new Transfers()
    const done = sendDropped(peer as never, ['files'], [file('d.txt'), file('e.txt')], transfers, new DropRun(peer as never))
    await tick()
    peer.drop()
    const result = await done
    expect(result).toEqual({ sent: 0, failed: 2, skipped: 0, lost: true })
    expect(transfers.list[0].state).toBe('failed')
    expect(transfers.list[0].reason).toBe('the phone went away')
  })

  test('the drop knows its totals up front and follows the file going now', async () => {
    const peer = fakePeer()
    const transfers = new Transfers()
    const run = new DropRun(peer as never)
    const done = sendDropped(peer as never, ['files'], [file('g.txt'), dir, file('h.txt'), file('g.txt')], transfers, run)
    await tick()
    // The folder is left out and the repeat counted once.
    expect(run.progress(transfers.list)).toEqual({ name: 'g.txt', index: 1, count: 2, done: 0, size: 2048 })
    peer.finish(1)
    await tick()
    expect(run.progress(transfers.list)).toEqual({ name: 'h.txt', index: 2, count: 2, done: 1024, size: 2048 })
    peer.finish(2)
    expect(await done).toEqual({ sent: 2, failed: 0, skipped: 1 })
  })

  test('a stopped row says it was stopped', async () => {
    const peer = fakePeer()
    const transfers = new Transfers()
    const run = new DropRun(peer as never)
    const done = sendDropped(peer as never, ['files'], [file('f.txt')], transfers, run)
    await tick()
    run.cancel()
    await done
    expect(transfers.list[0].reason).toBe('you stopped it')
  })
})
