import { expect, mock, test } from 'bun:test'
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import type { Peer, StreamSink } from '../src/core/peer'
import type { PhoneEntry } from '../src/shared/protocol'

mock.module('electron', () => ({ app: { getPath: () => tmpdir() } }))
const { app } = await import('electron')
const { Transfers } = await import('../src/main/files')
const { downloadEntries, fetchFolder, lanes, uploadPaths } = await import('../src/main/phonefiles')

const later = () => new Promise((resolve) => setTimeout(resolve, 2))

/** A phone with a few folders: lists them, and streams each file's name as its bytes. */
function fakePhone(tree: Record<string, string[]>, broken: Set<string> = new Set()) {
  let inFlight = 0
  let most = 0
  let nextStream = 2
  const contents = new Map<number, string>()
  const entry = (path: string): PhoneEntry => {
    const name = path.slice(path.lastIndexOf('/') + 1)
    const dir = path in tree
    return { name, path, dir, size: dir ? 0 : Buffer.byteLength(path), modified: 0 } as PhoneEntry
  }
  const peer = {
    send: () => {},
    cancelIncoming: () => {},
    async request(t: string, params: { path: string }) {
      await later()
      if (broken.has(params.path)) throw new Error('gone')
      if (t === 'files.list') return { path: params.path, entries: tree[params.path].map((name) => entry(`${params.path}/${name}`)) }
      if (t === 'files.get') {
        const stream = (nextStream += 2)
        contents.set(stream, params.path)
        inFlight++
        most = Math.max(most, inFlight)
        return { stream, name: entry(params.path).name, size: Buffer.byteLength(params.path), mime: 'text/plain' }
      }
      throw new Error(`unexpected ${t}`)
    },
    acceptStream(stream: number, sink: StreamSink) {
      const body = contents.get(stream) as string
      void later().then(async () => {
        sink.data(Buffer.from(body.slice(0, 3)))
        await later()
        sink.data(Buffer.from(body.slice(3)))
        inFlight--
        sink.end(true)
      })
    },
  }
  return { peer: peer as unknown as Peer, most: () => most }
}

test('a large folder keeps only four transfer jobs pending', async () => {
  const root = `/storage/emulated/0/S${Date.now()}`
  const files = Array.from({ length: 120 }, (_, i) => `f${i}.txt`)
  const phone = fakePhone({ [root]: files })
  const temp = mkdtempSync(join(tmpdir(), 'calmos-folder-'))
  const shared = lanes()
  const original = shared.fetching
  let pending = 0
  let most = 0
  const fetching = <T>(task: () => Promise<T>): Promise<T> => {
    pending++
    most = Math.max(most, pending)
    return original(task).finally(() => { pending-- })
  }
  try {
    const target = join(temp, 'folder')
    const came = await fetchFolder(phone.peer, root, target, { lanes: { ...shared, fetching } })
    expect(came.ok).toBe(true)
    expect(most).toBeLessThanOrEqual(4)
    expect(readFileSync(join(target, files[0]), 'utf8')).toBe(`${root}/${files[0]}`)
    expect(readFileSync(join(target, files.at(-1)!), 'utf8')).toBe(`${root}/${files.at(-1)!}`)
  } finally {
    rmSync(temp, { recursive: true, force: true })
  }
})

test('same-named files in one folder get distinct destinations', async () => {
  const root = `/storage/emulated/0/D${Date.now()}`
  const phone = fakePhone({ [root]: ['same.txt', 'same.txt'] })
  const temp = mkdtempSync(join(tmpdir(), 'calmos-dupes-'))
  try {
    const target = join(temp, 'folder')
    const came = await fetchFolder(phone.peer, root, target, {})
    expect(came.ok).toBe(true)
    expect(readFileSync(join(target, 'same.txt'), 'utf8')).toBe(`${root}/same.txt`)
    expect(readFileSync(join(target, 'same (1).txt'), 'utf8')).toBe(`${root}/same.txt`)
  } finally {
    rmSync(temp, { recursive: true, force: true })
  }
})

test('a folder comes down a few files at a time, whole and in place', async () => {
  const root = `/storage/emulated/0/T${Date.now()}`
  const files = Array.from({ length: 12 }, (_, i) => `f${i}.txt`)
  const tree = { [root]: ['sub', ...files], [`${root}/sub`]: ['a.txt', 'deeper'], [`${root}/sub/deeper`]: ['b.txt'] }
  const phone = fakePhone(tree)
  const transfers = new Transfers()
  const downloads = join(app.getPath('downloads'), 'CalmOS')
  const target = join(downloads, root.slice(root.lastIndexOf('/') + 1))
  try {
    const saved = await downloadEntries(phone.peer, [{ name: target.slice(downloads.length + 1), path: root, dir: true, size: 0 } as PhoneEntry], transfers)
    expect(saved).toBe(1)
    expect(phone.most()).toBeGreaterThan(1)
    expect(phone.most()).toBeLessThanOrEqual(4)
    for (const name of files) expect(readFileSync(join(target, name), 'utf8')).toBe(`${root}/${name}`)
    expect(readFileSync(join(target, 'sub', 'deeper', 'b.txt'), 'utf8')).toBe(`${root}/sub/deeper/b.txt`)
    const row = transfers.list[0]
    expect(row.state).toBe('done')
    expect(row.size).toBe(row.done)
  } finally {
    rmSync(target, { recursive: true, force: true })
  }
})

test('two picked files with one name both arrive, and a file that fails only fails itself', async () => {
  const stamp = Date.now()
  const a = `/storage/emulated/0/A/same${stamp}.txt`
  const b = `/storage/emulated/0/B/same${stamp}.txt`
  const gone = `/storage/emulated/0/C/gone${stamp}.txt`
  const phone = fakePhone({}, new Set([gone]))
  const transfers = new Transfers()
  const downloads = join(app.getPath('downloads'), 'CalmOS')
  const pick = (path: string) => ({ name: path.slice(path.lastIndexOf('/') + 1), path, dir: false, size: Buffer.byteLength(path) }) as PhoneEntry
  const first = join(downloads, `same${stamp}.txt`)
  const second = join(downloads, `same${stamp} (1).txt`)
  try {
    expect(await downloadEntries(phone.peer, [pick(a), pick(b), pick(gone)], transfers)).toBe(2)
    expect(readFileSync(first, 'utf8')).toBe(a)
    expect(readFileSync(second, 'utf8')).toBe(b)
    expect(existsSync(join(downloads, `gone${stamp}.txt`))).toBe(false)
    expect(transfers.list.filter((t) => t.state === 'failed').length).toBe(1)
  } finally {
    rmSync(first, { force: true })
    rmSync(second, { force: true })
  }
})

test('a folder whose listing fails is one failed row and nothing is written', async () => {
  const root = `/storage/emulated/0/L${Date.now()}`
  const phone = fakePhone({ [root]: ['ok', 'sub'], [`${root}/ok`]: ['x.txt'], [`${root}/sub`]: [] }, new Set([`${root}/sub`]))
  const transfers = new Transfers()
  const name = `L${Date.now()}`
  expect(await downloadEntries(phone.peer, [{ name, path: root, dir: true, size: 0 } as PhoneEntry], transfers)).toBe(0)
  expect(transfers.list.length).toBe(1)
  expect(transfers.list[0].state).toBe('failed')
  expect(existsSync(join(app.getPath('downloads'), 'CalmOS', name))).toBe(false)
})

test('a computer folder goes up with its folders made first and a few files at a time', async () => {
  const local = mkdtempSync(join(tmpdir(), 'calmos-up-'))
  const top = join(local, 'Pics')
  mkdirSync(join(top, 'inner'), { recursive: true })
  for (let i = 0; i < 9; i++) writeFileSync(join(top, `p${i}.jpg`), `photo ${i}`)
  writeFileSync(join(top, 'inner', 'deep.jpg'), 'deep')
  const made: string[] = []
  const received = new Map<string, string>()
  const waiting = new Map<number, { folder: string; name: string; resolve: (v: unknown) => void }>()
  let inFlight = 0
  let most = 0
  let streams = 1
  const peer = {
    send: () => {},
    allocStream: () => (streams += 2),
    cancelOutgoing: () => {},
    request(t: string, params: { path: string; name: string; stream: number }) {
      if (t === 'files.mkdir') {
        made.push(`${params.path}/${params.name}`)
        return later().then(() => ({ entry: { path: `${params.path}/${params.name}` } }))
      }
      if (t === 'files.put') {
        expect(made).toContain(params.path)
        return new Promise((resolve) => waiting.set(params.stream, { folder: params.path, name: params.name, resolve }))
      }
      return Promise.reject(new Error(`unexpected ${t}`))
    },
    async sendStream(stream: number, source: AsyncIterable<Buffer>) {
      inFlight++
      most = Math.max(most, inFlight)
      const chunks: Buffer[] = []
      for await (const chunk of source) chunks.push(chunk)
      await later()
      inFlight--
      const put = waiting.get(stream)
      if (!put) return false
      received.set(`${put.folder}/${put.name}`, Buffer.concat(chunks).toString())
      put.resolve({ entry: {} })
      return true
    },
  }
  try {
    const sent = await uploadPaths(peer as unknown as Peer, '/storage/emulated/0/Download', [top], new Transfers())
    expect(sent).toBe(1)
    expect(made).toEqual(['/storage/emulated/0/Download/Pics', '/storage/emulated/0/Download/Pics/inner'])
    expect(received.size).toBe(10)
    expect(received.get('/storage/emulated/0/Download/Pics/inner/deep.jpg')).toBe('deep')
    expect(received.get('/storage/emulated/0/Download/Pics/p3.jpg')).toBe('photo 3')
    expect(most).toBeGreaterThan(1)
    expect(most).toBeLessThanOrEqual(4)
  } finally {
    rmSync(local, { recursive: true, force: true })
  }
})
