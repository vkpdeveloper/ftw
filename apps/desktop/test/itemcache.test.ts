import { afterAll, describe, expect, mock, test } from 'bun:test'
import { existsSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import type { Peer, StreamSink } from '../src/core/peer'
import type { PhoneItem } from '../src/shared/bridge'
import type { PhoneEntry } from '../src/shared/protocol'

const home = mkdtempSync(join(tmpdir(), 'calmos-items-test-'))
mock.module('electron', () => ({ app: { getPath: () => home } }))
const { ItemCache, Transfers } = await import('../src/main/files')
const { downloadAll, uploadPaths } = await import('../src/main/phonefiles')
const { WorkList } = await import('../src/main/worklist')
const { saveFolder } = await import('../src/main/savefolder')
afterAll(() => rmSync(home, { recursive: true, force: true }))

const tick = (ms = 5) => new Promise((resolve) => setTimeout(resolve, ms))

/** A phone that sends a file only as far as the test lets it. */
function phone() {
  const sinks = new Map<number, StreamSink>()
  const cancelled: number[] = []
  const asked: string[] = []
  let stream = 0
  const peer = {
    closed: false,
    send: () => {},
    allocStream: () => (stream += 2),
    async request(t: string, params: { path?: string; photoId?: string }) {
      asked.push(`${t} ${params.path ?? params.photoId}`)
      if (t === 'files.put') return new Promise(() => {})
      return { stream: (stream += 2), name: (params.path ?? 'photo.jpg').split('/').pop(), size: 10, mime: 'text/plain' }
    },
    acceptStream: (id: number, sink: StreamSink) => void sinks.set(id, sink),
    cancelIncoming(id: number) {
      const sink = sinks.get(id)
      if (!sink) return
      sinks.delete(id)
      cancelled.push(id)
      sink.end(false)
    },
    cancelOutgoing: (id: number) => cancelled.push(id),
    sendStream: () => new Promise<boolean>((resolve) => setTimeout(() => resolve(cancelled.length === 0), 30)),
  }
  const give = (text: string, end = false) => {
    for (const [id, sink] of [...sinks]) {
      sink.data(Buffer.from(text))
      if (end) {
        sinks.delete(id)
        sink.end(true)
      }
    }
  }
  return { peer: peer as unknown as Peer, give, cancelled, asked }
}

const item = (path: string): PhoneItem => ({ kind: 'file', path, name: path.split('/').pop()!, dir: false, size: 10, modified: 1 })

describe('fetched copies', () => {
  test('a copy that joins the hover prefetch hears its progress from where it is', async () => {
    const cache = new ItemCache()
    const p = phone()
    const a = item('/s/a.txt')
    const prefetch = cache.fetch(p.peer, a)
    await tick()
    p.give('1234')
    const heard: number[] = []
    const copy = cache.fetch(p.peer, a, { progress: (done, size) => heard.push(done / size), signal: new AbortController().signal })
    p.give('56')
    p.give('7890', true)
    expect(await copy).toBe(await prefetch)
    expect(heard).toEqual([0.4, 0.6, 1])
    expect(p.asked).toHaveLength(1)
    expect(readFileSync((await copy)!, 'utf8')).toBe('1234567890')
    expect(cache.itemAt((await copy)!)).toBe(a)
    expect(cache.itemAt('/elsewhere/a.txt')).toBeNull()
  })

  test('Stop ends the fetch and leaves no half file; asking again starts over', async () => {
    const cache = new ItemCache()
    const p = phone()
    const b = item('/s/b.txt')
    const stop = new AbortController()
    const copy = cache.fetch(p.peer, b, { signal: stop.signal })
    await tick()
    p.give('123')
    stop.abort()
    expect(await copy).toBeNull()
    expect(p.cancelled).toHaveLength(1)
    const again = cache.fetch(p.peer, b)
    await tick()
    p.give('1234567890', true)
    const file = await again
    expect(readFileSync(file!, 'utf8')).toBe('1234567890')
    await tick()
    expect(cache.get(b)).toBe(file!)
  })

  test('stopping one of two leaves the other its file', async () => {
    const cache = new ItemCache()
    const p = phone()
    const c = item('/s/c.txt')
    const stop = new AbortController()
    const one = cache.fetch(p.peer, c, { signal: stop.signal })
    const two = cache.fetch(p.peer, c, { signal: new AbortController().signal })
    await tick()
    stop.abort()
    expect(await one).toBeNull()
    expect(p.cancelled).toHaveLength(0)
    p.give('1234567890', true)
    expect(await two).not.toBeNull()
  })
})

describe('Stop', () => {
  test('a download stops what is on its way and never starts the rest', async () => {
    const p = phone()
    const work = new WorkList()
    const entries = Array.from({ length: 9 }, (_, i) => ({ name: `f${i}`, path: `/s/f${i}`, dir: false, size: 10, modified: 0 }) as PhoneEntry)
    const run = work.start('download', entries.map((e) => e.name), 'Downloads')
    const transfers = new Transfers()
    const done = downloadAll(p.peer, entries, transfers, run)
    await tick()
    p.give('12345')
    expect(work.list[0].progress).toBeGreaterThan(0)
    work.stop(run.id)
    expect(await done).toEqual([])
    expect(p.asked).toHaveLength(4)
    expect(transfers.list.map((t) => t.reason)).toEqual(Array(4).fill('you stopped it'))
    const { dir } = saveFolder()
    expect(existsSync(dir) ? readdirSync(dir) : []).toEqual([])
  })

  test('an upload stops too, and says so', async () => {
    const p = phone()
    const work = new WorkList()
    const paths = ['a', 'b'].map((name) => join(home, name))
    for (const path of paths) writeFileSync(path, 'x')
    const run = work.start('upload', paths, 'Download')
    const transfers = new Transfers()
    const done = uploadPaths(p.peer, '/s', paths, transfers, run)
    await tick()
    work.stop(run.id)
    expect(await done).toBe(0)
    expect(p.cancelled).toHaveLength(2)
    expect(transfers.list.every((t) => t.state === 'failed' && t.reason === 'you stopped it')).toBe(true)
  })
})
