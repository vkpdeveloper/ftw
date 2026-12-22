import { afterAll, describe, expect, mock, test } from 'bun:test'
import { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import type { Peer, StreamSink } from '../src/core/peer'
import type { PhoneItem } from '../src/shared/bridge'
import type { PhoneEntry } from '../src/shared/protocol'

const home = mkdtempSync(join(tmpdir(), 'calmos-dragout-test-'))
mock.module('electron', () => ({ app: { getPath: () => home, isPackaged: false, getAppPath: () => home } }))
const { ItemCache, Transfers, takePlace } = await import('../src/main/files')
const { downloadAll, fetchFolder, saveEntry, uploadPaths } = await import('../src/main/phonefiles')
const { DropWork, dragEnd, webCustomData } = await import('../src/main/dragout')
const { WorkList } = await import('../src/main/worklist')
const { saveFolder } = await import('../src/main/savefolder')
afterAll(() => rmSync(home, { recursive: true, force: true }))

const tick = (ms = 2) => new Promise((resolve) => setTimeout(resolve, ms))
let n = 0
/** A folder of its own for each test. */
const place = () => {
  const dir = join(home, `t${++n}`)
  mkdirSync(dir)
  return dir
}

/** A phone with [tree]: folders list their names, files are their own path as bytes. [hold] stops every file halfway. */
function phone(tree: Record<string, string[]>, { broken = [] as string[], hold = false } = {}) {
  const sent: { stream: number; text: string }[] = []
  const sinks = new Map<number, StreamSink>()
  let stream = 0
  const entry = (path: string): PhoneEntry => ({ name: path.split('/').pop()!, path, dir: path in tree, size: path in tree ? 0 : path.length, modified: 1 })
  const peer = {
    closed: false,
    send: () => {},
    async request(t: string, { path }: { path: string }) {
      await tick()
      if (broken.includes(path)) throw new Error('gone')
      if (t === 'files.list') return { path, entries: tree[path].map((name) => entry(`${path}/${name}`)) }
      sent.push({ stream: (stream += 2), text: path })
      return { stream, name: entry(path).name, size: path.length, mime: 'text/plain' }
    },
    acceptStream(id: number, sink: StreamSink) {
      sinks.set(id, sink)
      const { text } = sent.find((s) => s.stream === id)!
      sink.data(Buffer.from(text.slice(0, 2)))
      if (!hold) {
        sink.data(Buffer.from(text.slice(2)))
        sinks.delete(id)
        sink.end(true)
      }
    },
    cancelIncoming(id: number) {
      const sink = sinks.get(id)
      sinks.delete(id)
      sink?.end(false)
    },
  }
  return { peer: peer as unknown as Peer, entry }
}

const TREE = { '/s/Trips': ['Goa', 'a.txt', 'Empty'], '/s/Trips/Goa': ['b.txt'], '/s/Trips/Empty': [] }

describe('a drop', () => {
  const run = (list: InstanceType<typeof WorkList>, p: ReturnType<typeof phone>, entries: PhoneEntry[], later?: (run: () => void) => void) =>
    new DropWork(entries, { start: (names, to) => list.start('download', names, to), save: (e, target, r, part) => saveEntry(p.peer, e, target, new Transfers(), { run: r, part, exact: true }), why: () => 'why', later })

  test('writes a folder and a file right where Finder said, as one piece of work', async () => {
    const desk = place()
    const p = phone(TREE)
    const list = new WorkList()
    const drop = run(list, p, [p.entry('/s/Trips'), p.entry('/s/big.mp4')])
    const done = Promise.all([drop.write(1, join(desk, 'big 2.mp4')), drop.write(0, join(desk, 'Trips'))])
    expect(list.list).toHaveLength(1)
    expect(list.list[0]).toMatchObject({ state: 'running', count: 2, to: desk.split('/').pop() })
    expect(await done).toEqual([true, true])
    expect(readFileSync(join(desk, 'big 2.mp4'), 'utf8')).toBe('/s/big.mp4')
    expect(readFileSync(join(desk, 'Trips/Goa/b.txt'), 'utf8')).toBe('/s/Trips/Goa/b.txt')
    expect(readdirSync(join(desk, 'Trips')).sort()).toEqual(['Empty', 'Goa', 'a.txt'])
    expect(list.list[0]).toMatchObject({ state: 'done', failed: 0 })
  })

  test('Stop ends it all and leaves no half file where it was going', async () => {
    const desk = place()
    const p = phone({}, { hold: true })
    const list = new WorkList()
    const drop = run(list, p, [p.entry('/s/a'), p.entry('/s/b')])
    const done = Promise.all([drop.write(0, join(desk, 'a')), drop.write(1, join(desk, 'b'))])
    await tick(20)
    // No .part beside it: macOS lets CalmOS write only the path it gave.
    expect(readdirSync(desk).sort()).toEqual(['a', 'b'])
    list.stop(list.list[0].id)
    expect(await done).toEqual([false, false])
    expect(readdirSync(desk)).toEqual([])
  })

  test('one that asks for only some of the files still ends', async () => {
    const p = phone({})
    const list = new WorkList()
    const waits: (() => void)[] = []
    const drop = run(list, p, [p.entry('/s/a'), p.entry('/s/b')], (f) => waits.push(f))
    expect(await drop.write(0, join(place(), 'a'))).toBe(true)
    expect(list.list[0].state).toBe('running')
    for (const f of waits) f()
    expect(list.list[0].state).toBe('done')
  })

  test('a place that can not be written is a failure, not a crash', async () => {
    const p = phone({})
    const list = new WorkList()
    const drop = run(list, p, [p.entry('/s/a')])
    expect(await drop.write(0, join(home, 'no such folder', 'a'))).toBe(false)
    expect(list.list[0].state).toBe('failed')
  })

  test('knows a drop on CalmOS itself from one nothing took', () => {
    expect([dragEnd(1, false), dragEnd(0, false), dragEnd(16, true), dragEnd(0, true)]).toEqual(['dropped', 'nowhere', 'inside', 'inside'])
  })

  test('marks the drag the way Chromium reads it', () => {
    // {"a/bcd": "7"}: size, one entry, 5 characters padded to 12 bytes, 1 character padded to 4.
    expect(webCustomData({ 'a/bcd': '7' }).toString('hex')).toBe('1c000000' + '01000000' + '05000000' + '61002f006200630064000000' + '01000000' + '37000000')
  })
})

describe('a folder fetched to be dragged', () => {
  const item = (e: PhoneEntry): PhoneItem => ({ kind: 'file', ...e })

  test('comes whole, says how far it is and is known when it comes back', async () => {
    const p = phone(TREE)
    const cache = new ItemCache(fetchFolder)
    const trips = item(p.entry('/s/Trips'))
    const heard: number[] = []
    const path = (await cache.fetch(p.peer, trips, { phone: 'one', progress: (done, size) => heard.push(done / size) }))!
    expect(path.endsWith('/Trips')).toBe(true)
    expect(readFileSync(join(path, 'Goa/b.txt'), 'utf8')).toBe('/s/Trips/Goa/b.txt')
    expect(heard.at(-1)).toBe(1)
    expect(cache.get(trips)).toBe(path)
    expect(cache.itemAt(path, 'one')).toBe(trips)
  })

  test('one that does not come whole is not dragged at all', async () => {
    const p = phone(TREE, { broken: ['/s/Trips/a.txt'] })
    const cache = new ItemCache(fetchFolder)
    expect(await cache.fetch(p.peer, item(p.entry('/s/Trips')))).toBeNull()
  })
})

describe('replacing on this computer', () => {
  const trashing = () => {
    const bin = place()
    return { bin, toTrash: async (path: string) => void (await import('node:fs')).renameSync(path, join(bin, path.split('/').pop()!)) }
  }

  test('a download takes the name once it is whole, and the old one is in the Trash', async () => {
    const { dir } = saveFolder()
    const p = phone(TREE)
    const { bin, toTrash } = trashing()
    mkdirSync(join(dir, 'Trips'))
    writeFileSync(join(dir, 'Trips', 'old.txt'), 'old')
    writeFileSync(join(dir, 'x'), 'old x')
    const transfers = new Transfers()
    const saved = await downloadAll(p.peer, [p.entry('/s/Trips'), p.entry('/s/x')], transfers, undefined, { paths: new Set(['/s/Trips', '/s/x']), kept: () => {}, toTrash })
    expect(saved).toEqual([join(dir, 'Trips'), join(dir, 'x')])
    expect(readdirSync(join(dir, 'Trips')).sort()).toEqual(['Empty', 'Goa', 'a.txt'])
    expect(readFileSync(join(dir, 'x'), 'utf8')).toBe('/s/x')
    expect(readdirSync(dir).sort()).toEqual(['Trips', 'x'])
    expect(readFileSync(join(bin, 'Trips/old.txt'), 'utf8')).toBe('old')
    expect(readFileSync(join(bin, 'x'), 'utf8')).toBe('old x')
    expect(transfers.list.map((t) => t.path).sort()).toEqual([join(dir, 'Trips'), join(dir, 'x')])
    rmSync(dir, { recursive: true })
  })

  test('one that fails leaves the old one untouched', async () => {
    const { dir } = saveFolder()
    const p = phone(TREE, { broken: ['/s/x', '/s/Trips/Goa/b.txt'] })
    const { bin, toTrash } = trashing()
    writeFileSync(join(dir, 'x'), 'old x')
    mkdirSync(join(dir, 'Trips'))
    expect(await downloadAll(p.peer, [p.entry('/s/x'), p.entry('/s/Trips')], new Transfers(), undefined, { paths: new Set(['/s/x', '/s/Trips']), kept: () => {}, toTrash })).toEqual([])
    expect(readFileSync(join(dir, 'x'), 'utf8')).toBe('old x')
    expect(readdirSync(join(dir, 'Trips'))).toEqual([])
    expect(readdirSync(bin)).toEqual([])
    rmSync(dir, { recursive: true })
  })

  test('with no Trash to put it in, both are kept', async () => {
    const dir = place()
    writeFileSync(join(dir, 'a'), 'old')
    writeFileSync(join(dir, 'a (1)'), 'new')
    const none = async () => {
      throw new Error('no Trash here')
    }
    expect(await takePlace(join(dir, 'a (1)'), join(dir, 'a'), none)).toBe(false)
    expect(readFileSync(join(dir, 'a'), 'utf8')).toBe('old')
    expect(existsSync(join(dir, 'a (1)'))).toBe(true)
  })
})

describe('replacing on the phone', () => {
  /** A phone that takes files into [there], a map of path to text. */
  function taking(there: Map<string, string>, { fail = false } = {}) {
    const asked: string[] = []
    const puts = new Map<number, { path: string; answer: (ok: boolean) => void }>()
    let stream = 1
    const free = (path: string) => {
      let at = path
      for (let i = 1; there.has(at); i++) at = `${path} (${i})`
      return at
    }
    const { PeerError } = require('../src/core/peer') as typeof import('../src/core/peer')
    const peer = {
      closed: false,
      send: () => {},
      allocStream: () => (stream += 2),
      cancelOutgoing: () => {},
      request(t: string, params: { path: string; name: string; stream: number }) {
        asked.push(`${t} ${params.path} ${params.name}`)
        if (t === 'files.mkdir') {
          const path = `${params.path}/${params.name}`
          if (there.has(path)) return Promise.reject(new PeerError('busy', 'taken'))
          there.set(path, 'dir')
          return Promise.resolve({ entry: { path } })
        }
        if (t === 'files.replace') return Promise.resolve({ entry: {} })
        const path = free(`${params.path}/${params.name}`)
        return new Promise((resolve, reject) => puts.set(params.stream, { path, answer: (ok) => (ok ? (there.set(path, 'new'), resolve({ entry: { path } })) : reject(new Error('no'))) }))
      },
      async sendStream(id: number) {
        await tick()
        puts.get(id)!.answer(!fail)
        return true
      },
    }
    return { peer: peer as unknown as Peer, asked, replaced: () => asked.filter((a) => a.startsWith('files.replace')) }
  }
  const local = () => {
    const dir = place()
    mkdirSync(join(dir, 'Pics'))
    writeFileSync(join(dir, 'Pics', '1'), 'x')
    writeFileSync(join(dir, 'a'), 'x')
    return [join(dir, 'Pics'), join(dir, 'a')]
  }

  test('a file and a folder land under free names, then take the old ones’ place', async () => {
    const paths = local()
    const p = taking(new Map([['/s/a', 'old'], ['/s/Pics', 'dir']]))
    expect(await uploadPaths(p.peer, '/s', paths, new Transfers(), undefined, { paths: new Set(paths), kept: () => {} })).toBe(2)
    expect(p.replaced().sort()).toEqual(['files.replace /s/Pics (1) Pics', 'files.replace /s/a (1) a'])
  })

  test('Keep both makes a second folder and never mixes the two', async () => {
    const paths = local()
    const there = new Map([['/s/Pics', 'dir'], ['/s/Pics/1', 'old']])
    const p = taking(there)
    await uploadPaths(p.peer, '/s', paths, new Transfers())
    expect([...there.keys()].sort()).toEqual(['/s/Pics', '/s/Pics (1)', '/s/Pics (1)/1', '/s/Pics/1', '/s/a'])
    expect(p.replaced()).toEqual([])
  })

  test('one the phone did not take whole replaces nothing', async () => {
    const paths = local()
    const p = taking(new Map([['/s/a', 'old'], ['/s/Pics', 'dir']]), { fail: true })
    expect(await uploadPaths(p.peer, '/s', paths, new Transfers(), undefined, { paths: new Set(paths), kept: () => {} })).toBe(0)
    expect(p.replaced()).toEqual([])
  })
})
