import { expect, test } from 'bun:test'
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { type AskPart, ASK_AHEAD, firstPart, localTextPreview, mp4Index, parseRange, partialHeaders, type PartSink, StreamedFile, StreamedFiles } from '../src/main/range'

test('a cached file preview reads only its first bytes and marks the rest as cut', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'calmos-preview-'))
  const file = join(dir, 'text.txt')
  try {
    const content = Buffer.concat([Buffer.from('hi€'), Buffer.alloc(1024 * 1024, 97)])
    writeFileSync(file, content)
    expect(await localTextPreview(file, 4)).toEqual({ text: content.subarray(0, 4).toString('utf8'), cut: true })
    expect(await localTextPreview(file, content.length)).toEqual({ text: content.toString('utf8'), cut: false })
    writeFileSync(file, '')
    expect(await localTextPreview(file, 4)).toEqual({ text: '', cut: false })
  } finally {
    rmSync(dir, { recursive: true, force: true })
  }
})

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

const box = (type: string, size: number, wide = false) => {
  const head = Buffer.alloc(wide ? 16 : 8)
  head.writeUInt32BE(wide ? 1 : size, 0)
  head.write(type, 4, 'latin1')
  if (wide) head.writeBigUInt64BE(BigInt(size), 8)
  return head
}
const padded = (bytes: Buffer, size: number) => Buffer.concat([bytes, Buffer.alloc(size - bytes.length)])

test("a camera's video says where its index is", () => {
  const start = Buffer.concat([padded(box('ftyp', 24), 24), box('free', 8)])
  const big = 3_000_000_000
  expect(mp4Index(padded(Buffer.concat([start, box('mdat', big, true)]), 100), big + 500_032)).toBe(big + 32)
  expect(mp4Index(padded(Buffer.concat([start, box('mdat', 1000)]), 100), 2032)).toBe(1032)
  expect(mp4Index(padded(Buffer.concat([start, box('moov', 1000)]), 100), 2032)).toBe('front')
  // Not over yet, not an MP4, or nothing after the media.
  expect(mp4Index(padded(start, 40), 2032)).toBeNull()
  expect(mp4Index(Buffer.alloc(100, 7), 2032)).toBeNull()
  expect(mp4Index(padded(Buffer.concat([start, box('mdat', 2000)]), 100), 2032)).toBeNull()
})

/** A phone with one file, whose parts come when the test says so. */
function phone(content: Uint8Array) {
  const asked: { offset: number; length: number; cancelled: boolean; send(bytes?: number): void; stop(): void }[] = []
  const state = { size: content.length, modified: 1, gone: false }
  const ask: AskPart = async (offset, length) => {
    if (state.gone) throw new Error('That file is gone')
    let sink: PartSink | null = null
    let sent = 0
    const record = {
      offset,
      length,
      cancelled: false,
      send(bytes = length - sent) {
        if (record.cancelled) return
        sink?.data(content.subarray(offset + sent, offset + sent + bytes))
        sent += bytes
        if (sent >= length) sink?.end(true)
      },
      stop: () => sink?.end(false),
    }
    asked.push(record)
    return { ...state, mime: 'video/mp4', offset, length, take: (to) => (sink = to), cancel: () => (record.cancelled = true) }
  }
  return { ask, asked, state, ranges: () => asked.map((a) => [a.offset, a.length]) }
}
const settle = () => new Promise((resolve) => setTimeout(resolve, 1))
const numbered = (size: number) => Uint8Array.from({ length: size }, (_, i) => i % 251)
const MB = 1024 * 1024

async function readAll(body: ReadableStream<Uint8Array>): Promise<Buffer> {
  const chunks: Uint8Array[] = []
  for await (const chunk of body as unknown as AsyncIterable<Uint8Array>) chunks.push(chunk)
  return Buffer.concat(chunks)
}


async function open(file: StreamedFile, first: number, last: number | null = null) {
  const got = await file.read(first, last)
  if (!got) throw new Error('past the end')
  return got
}

test('a file is read a part at a time, the next asked for before the one before is all here', async () => {
  const content = numbered(5 * MB)
  const p = phone(content)
  const file = new StreamedFile(p.ask, 2 * MB)
  const { last, body } = await open(file, 0)
  expect(last).toBe(5 * MB - 1)
  expect(file.mime).toBe('video/mp4')
  const all = readAll(body)
  await settle()
  expect(p.ranges()).toEqual([[0, 2 * MB]])
  p.asked[0].send(2 * MB - ASK_AHEAD - 1)
  await settle()
  expect(p.asked.length).toBe(1)
  p.asked[0].send(1)
  await settle()
  expect(p.ranges()[1]).toEqual([2 * MB, 2 * MB])
  p.asked[0].send()
  p.asked[1].send()
  await settle()
  expect(p.ranges()[2]).toEqual([4 * MB, MB])
  p.asked[2].send()
  expect((await all).equals(Buffer.from(content))).toBe(true)
  expect(p.asked.length).toBe(3)
})

test('with the index at the end it is asked for at once, and the first bytes keep coming meanwhile', async () => {
  const media = 6 * MB
  const content = numbered(media + 300_000)
  content.set(padded(Buffer.concat([padded(box('ftyp', 24), 24), box('mdat', media - 24)]), 48))
  const p = phone(content)
  const file = new StreamedFile(p.ask, 4 * MB)
  const start = await open(file, 0)
  const reading = start.body.getReader()
  p.asked[0].send(60_000)
  await reading.read()
  await settle()
  // From the start of the player's block the index begins in.
  const block = Math.floor(media / 32_768) * 32_768
  expect(p.ranges()).toEqual([
    [0, 4 * MB],
    [block, content.length - block],
  ])
  // The player hops to the index, then back: nothing is stopped or asked for twice.
  await reading.cancel()
  const index = await open(file, block)
  p.asked[1].send()
  expect((await readAll(index.body)).equals(Buffer.from(content.subarray(block)))).toBe(true)
  const back = await open(file, 32_768)
  const again = back.body.getReader()
  expect((await again.read()).value?.length).toBe(60_000 - 32_768)
  expect(p.asked.length).toBe(2)
  expect(p.asked.some((a) => a.cancelled)).toBe(false)
  await again.cancel()
  file.close()
})

test('a jump stops what is on its way and asks from there; a jump back is served from memory', async () => {
  const p = phone(numbered(40 * MB))
  const file = new StreamedFile(p.ask, 8 * MB)
  const first = (await open(file, 0)).body.getReader()
  p.asked[0].send(MB)
  await first.read()
  await first.cancel()
  const second = (await open(file, 20 * MB)).body.getReader()
  await settle()
  expect(p.asked[0].cancelled).toBe(true)
  expect(p.ranges()[1]).toEqual([20 * MB, 8 * MB])
  p.asked[1].send(MB)
  await second.read()
  await second.cancel()
  expect(p.asked[1].cancelled).toBe(true)
  const third = (await open(file, 0)).body.getReader()
  expect((await third.read()).value?.length).toBe(MB)
  file.close()
})

test('a part that breaks off is asked for again from where it did', async () => {
  const content = numbered(MB)
  const p = phone(content)
  const file = new StreamedFile(p.ask)
  const all = readAll((await open(file, 0)).body)
  p.asked[0].send(1000)
  p.asked[0].stop()
  await settle()
  expect(p.asked[1]).toMatchObject({ offset: 1000 })
  p.asked[1].send()
  expect((await all).equals(Buffer.from(content))).toBe(true)
})

test('a file that went away or changed ends the read, and asking again fails at once', async () => {
  for (const happens of [(s: { gone: boolean }) => (s.gone = true), (s: { modified: number }) => (s.modified = 2)]) {
    const p = phone(numbered(MB))
    const file = new StreamedFile(p.ask)
    const all = readAll((await open(file, 0)).body)
    p.asked[0].send(1000)
    happens(p.state)
    p.asked[0].stop()
    await expect(all).rejects.toThrow()
    const asked = p.asked.length
    await expect(file.read(0, null)).rejects.toThrow()
    expect(p.asked.length).toBe(asked)
  }
})

test('a file that is not there fails the first read', async () => {
  const p = phone(numbered(MB))
  p.state.gone = true
  await expect(new StreamedFile(p.ask).read(0, null)).rejects.toThrow('That file is gone')
})

test('a first read past the end leaves the file to the next one', async () => {
  const p = phone(numbered(MB))
  const file = new StreamedFile(p.ask)
  p.state.gone = true
  await expect(file.read(2 * MB, null)).rejects.toThrow()
  p.state.gone = false
  await (await open(file, 0)).body.cancel()
})

test('past the end there is nothing to read', async () => {
  const p = phone(numbered(MB))
  const file = new StreamedFile(p.ask)
  await (await open(file, 0)).body.cancel()
  expect(await file.read(MB, null)).toBeNull()
})

test('only so many bytes stay in memory, those nearest the player', async () => {
  const p = phone(numbered(12 * MB))
  const file = new StreamedFile(p.ask, MB, 4 * MB)
  const all = readAll((await open(file, 0)).body)
  for (let i = 0; i < 12; i++) {
    await settle()
    p.asked[i].send()
  }
  await all
  const asked = p.asked.length
  await (await open(file, 11 * MB)).body.cancel()
  expect(p.asked.length).toBe(asked)
  await (await open(file, 0)).body.cancel()
  expect(p.asked.length).toBe(asked + 1)
})

test('another file being opened lets go of the one before, and a failed one is asked for afresh after a while', async () => {
  const files = new StreamedFiles(1000, 5)
  const a = phone(numbered(MB))
  const b = phone(numbered(MB))
  const first = files.get('a', () => a.ask)
  await (await open(first, 0)).body.cancel()
  expect(files.get('a', () => a.ask)).toBe(first)
  files.get('b', () => b.ask)
  expect(first.failed).not.toBeNull()
  const gone = phone(numbered(MB))
  gone.state.gone = true
  const failed = files.get('c', () => gone.ask)
  await expect(failed.read(0, null)).rejects.toThrow()
  expect(files.get('c', () => gone.ask)).toBe(failed)
  await new Promise((resolve) => setTimeout(resolve, 20))
  expect(files.get('c', () => gone.ask)).not.toBe(failed)
})

test('the start of a file comes on its own', async () => {
  const content = numbered(MB)
  const p = phone(content)
  const start = firstPart(p.ask, 1000)
  await settle()
  p.asked[0].send()
  expect((await start).equals(Buffer.from(content.subarray(0, 1000)))).toBe(true)
  const cut = firstPart(p.ask, 1000)
  await settle()
  p.asked[1].send(10)
  p.asked[1].stop()
  await expect(cut).rejects.toThrow()
})
