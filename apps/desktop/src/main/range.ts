// Videos and phone files play straight off the phone: the window's <video>
// asks calmfile:// for byte ranges, and each answer is read from the phone in
// ranged photos.get and files.get parts as the player takes it. What has come
// stays in memory for a while (StreamedFile), so the player's hops at the
// start (the first bytes, the index at the end, back to the first bytes) and
// a jump back cost no second trip to the phone.
import { open } from 'node:fs/promises'

/**
 * Most bytes one request asks for. Chromium's player gives up on a range that
 * comes back shorter than asked (a moov at the end of a camera file is then
 * never reached), so every answer runs to the end the player asked for,
 * fetched one part at a time as it reads. A long video never piles up in
 * memory, and a jump drops at most two parts on their way.
 */
export const SEGMENT = 8 * 1024 * 1024
/** The next part is asked for once this much of the one before is still to come, so the link never idles for a round trip between them. */
export const ASK_AHEAD = 512 * 1024
/** Bytes of one file kept in memory. */
export const KEEP = 64 * 1024 * 1024
/** The player reads in blocks of this size, from their starts. */
const BLOCK = 32 * 1024
const STOPPED = 'The phone stopped the file'
/** How long what the start needs keeps coming with nobody reading it, while the player is busy with the index. */
export const START_GRACE_MS = 2_000

/**
 * First and last byte of a Range header; last is null for an open end
 * (`bytes=N-`) and no header means the whole file. Null for what we do not
 * serve (suffix ranges and lists, which media players do not send).
 */
export function parseRange(header: string | null): { first: number; last: number | null } | null {
  if (!header) return { first: 0, last: null }
  const match = /^bytes=(\d+)-(\d*)$/.exec(header.trim())
  if (!match) return null
  const first = Number(match[1])
  const last = match[2] ? Number(match[2]) : null
  if (last !== null && last < first) return null
  return { first, last }
}

/** The headers of a 206 answer for bytes [first] to [last] of a [size] byte file. */
export const partialHeaders = (first: number, last: number, size: number, mime: string) => ({
  'content-type': mime,
  'content-length': String(last - first + 1),
  'content-range': `bytes ${first}-${last}/${size}`,
  'accept-ranges': 'bytes',
  'cache-control': 'no-store',
})

/**
 * Where the index (moov) of an MP4 is, read from the first bytes of the file:
 * 'front' when it comes before the media, its offset when it comes after, as
 * cameras write it. Null when these bytes don't tell.
 */
export function mp4Index(head: Uint8Array, size: number): 'front' | number | null {
  const view = new DataView(head.buffer, head.byteOffset, head.byteLength)
  let at = 0
  for (let box = 0; box < 16 && at + 16 <= head.length; box++) {
    const type = String.fromCharCode(...head.subarray(at + 4, at + 8))
    if (box === 0 && type !== 'ftyp') return null
    if (type === 'moov') return 'front'
    const short = view.getUint32(at)
    const length = short === 1 ? Number(view.getBigUint64(at + 8)) : short
    if (length < 8) return null
    at += length
    if (type === 'mdat') return at < size ? at : null
  }
  return null
}

export interface PartSink {
  data(chunk: Uint8Array): void
  /** [ok] is false for one that broke off or did not arrive as it was sent. */
  end(ok: boolean): void
}

/** What the phone says of the file as it starts sending a part of it. */
export interface PartReply {
  size: number
  mime?: string
  modified?: number
  offset?: number
  length?: number
  /** Where its bytes go. */
  take(sink: PartSink): void
  cancel(): void
}

/** Asks the phone for [length] bytes from [offset]. */
export type AskPart = (offset: number, length: number) => Promise<PartReply>

/** One part of the file, on its way or here. */
class Span {
  got = 0
  coming = true
  /** Why the phone did not send it. */
  error: Error | null = null
  cancel: (() => void) | null = null
  private readonly chunks: { at: number; bytes: Uint8Array }[] = []
  private waiting: (() => void)[] = []

  constructor(
    readonly offset: number,
    public length: number,
  ) {}

  get end() {
    return this.offset + this.length
  }

  push(bytes: Uint8Array) {
    if (!this.coming || !bytes.length) return
    const fits = bytes.subarray(0, this.length - this.got)
    this.chunks.push({ at: this.offset + this.got, bytes: fits })
    this.got += fits.length
    this.tell()
  }

  /** Nothing more comes: the part is as long as what did. */
  finish() {
    if (!this.coming) return
    this.coming = false
    this.length = this.got
    this.tell()
  }

  stop() {
    if (!this.coming) return
    this.finish()
    this.cancel?.()
  }

  /** The bytes here from [at] on, up to the end of the chunk they came in. */
  from(at: number): Uint8Array | null {
    let low = 0
    let high = this.chunks.length - 1
    while (low < high) {
      const mid = (low + high + 1) >> 1
      if (this.chunks[mid].at <= at) low = mid
      else high = mid - 1
    }
    const chunk = this.chunks[low]
    return chunk && at >= chunk.at && at < chunk.at + chunk.bytes.length ? chunk.bytes.subarray(at - chunk.at) : null
  }

  /** Something came, or nothing more will. */
  change(): Promise<void> {
    return this.coming ? new Promise((resolve) => this.waiting.push(resolve)) : Promise.resolve()
  }

  tell() {
    const waiting = this.waiting
    this.waiting = []
    for (const wake of waiting) wake()
  }
}

/** One answer the player is reading. */
interface Reader {
  at: number
}

/** One file of the phone, read in parts for a player that jumps around in it. */
export class StreamedFile {
  size = Number.POSITIVE_INFINITY
  mime = ''
  /** Why it can't be read any further. */
  failed: Error | null = null
  /** A reader came or left: for whoever keeps the files. */
  onReaders: (reading: number) => void = () => {}
  private modified: number | undefined
  private known = false
  private index: number | null = null
  private readonly spans: Span[] = []
  private readonly readers = new Set<Reader>()
  /** Past the player's first hops, so what nobody reads stops at once. */
  private started = false

  constructor(
    private readonly ask: AskPart,
    private readonly segment = SEGMENT,
    private readonly keep = KEEP,
  ) {}

  /** Bytes [first] to [last], or to the end. The file's size and type are known once this resolves. Null past the end. */
  async read(first: number, last: number | null): Promise<{ last: number; body: ReadableStream<Uint8Array> } | null> {
    if (this.failed) throw this.failed
    const reader: Reader = { at: first }
    this.enter(reader)
    try {
      if (!this.known) await this.answered(first)
    } catch (error) {
      this.leave(reader)
      throw error
    }
    if (first >= this.size) {
      this.leave(reader)
      return null
    }
    const end = Math.min(last ?? this.size - 1, this.size - 1)
    const body = new ReadableStream<Uint8Array>({
      pull: async (controller) => {
        try {
          const chunk = await this.next(reader, end)
          if (!chunk) return
          controller.enqueue(chunk)
          if (reader.at > end) {
            this.leave(reader)
            controller.close()
          }
        } catch (error) {
          this.leave(reader)
          throw error
        }
      },
      // The player moved on (a jump, or the viewer closed).
      cancel: () => this.leave(reader),
    })
    return { last: end, body }
  }

  /** Stops what is on its way and forgets the rest. */
  close() {
    this.failed ??= new Error('Closed')
    for (const span of [...this.spans]) span.stop()
    this.spans.length = 0
  }

  private covering(at: number): Span | undefined {
    return this.spans.find((span) => at >= span.offset && at < span.end)
  }

  /** The first part of a file nothing is known of yet. */
  private async answered(at: number) {
    const span = this.covering(at) ?? this.fetch(at)
    while (!this.known) {
      if (this.failed) throw this.failed
      if (!span.coming) {
        const error = span.error ?? new Error(STOPPED)
        // Asked for from further on, it may only have been past the end.
        throw at ? error : this.fail(error)
      }
      await span.change()
    }
  }

  /** The next bytes for [reader], waiting for them; null once it left. */
  private async next(reader: Reader, last: number): Promise<Uint8Array | null> {
    let asked = 0
    let span: Span | undefined
    while (this.readers.has(reader)) {
      if (this.failed) throw this.failed
      const here = this.covering(reader.at)
      // A part that broke off is asked for again from where it did, unless that brings nothing either.
      if (!here && ++asked > 2) throw this.fail(span?.error ?? new Error(STOPPED))
      span = here ?? this.fetch(reader.at)
      this.fetchAhead(reader.at, last)
      const bytes = span.from(reader.at)
      if (bytes) {
        const chunk = bytes.subarray(0, last - reader.at + 1)
        reader.at += chunk.length
        return chunk
      }
      await span.change()
    }
    return null
  }

  /** Asks for the part after what is here or coming from [at] on, once little of that is still to come. */
  private fetchAhead(at: number, last: number) {
    let end = at
    let tail: Span | undefined
    for (let span = this.covering(at); span; span = this.covering(end)) {
      tail = span
      end = span.end
    }
    if (!tail || !this.known || end > last || end - at > this.segment) return
    if (tail.coming && tail.length - tail.got > ASK_AHEAD) return
    this.fetch(end)
  }

  private fetch(offset: number): Span {
    // Up to what is already here.
    const next = this.spans.reduce((near, span) => (span.offset > offset ? Math.min(near, span.offset) : near), this.size)
    const span = new Span(offset, Math.min(this.segment, next - offset))
    this.spans.push(span)
    this.ask(offset, span.length).then(
      (reply) => {
        const length = reply.length ?? reply.size
        if (!span.coming) return reply.cancel()
        const wrong =
          (reply.offset ?? 0) !== offset || !(length > 0)
            ? 'The phone sent another part'
            : this.known && (reply.size !== this.size || reply.modified !== this.modified)
              ? 'The file changed on the phone'
              : null
        if (wrong) {
          reply.cancel()
          return void this.fail(new Error(wrong))
        }
        this.size = reply.size
        this.modified = reply.modified
        this.mime = reply.mime || this.mime
        this.known = true
        span.length = length
        span.cancel = () => reply.cancel()
        reply.take({
          data: (chunk) => {
            span.push(chunk)
            if (offset === 0 && this.index === null) this.lookForIndex(span)
          },
          end: (ok) => this.ended(span, ok),
        })
        span.tell()
      },
      (error) => {
        span.error = error instanceof Error ? error : new Error(String(error))
        this.ended(span, false)
      },
    )
    return span
  }

  /** A camera's video has its index at the end, and the player goes there next: asked for as soon as the first bytes say so. */
  private lookForIndex(head: Span) {
    const first = head.from(0)
    const found = first ? mp4Index(first, this.size) : null
    this.index = typeof found === 'number' ? found : -1
    if (found === 'front') this.started = true
    if (typeof found !== 'number') return
    const at = Math.floor(found / BLOCK) * BLOCK
    if (at >= head.end && !this.covering(at)) this.fetch(at)
  }

  private ended(span: Span, ok: boolean) {
    // All of it came, yet not as it was sent: not kept, so whoever needs it asks again.
    const wrong = !ok && span.coming && span.got === span.length
    span.finish()
    if (!span.length || wrong) this.drop(span)
    this.trim()
  }

  /** It can't be read on: every reader ends, and so does asking. */
  private fail(error: Error): Error {
    this.failed ??= error
    for (const span of [...this.spans]) span.stop()
    return this.failed
  }

  private enter(reader: Reader) {
    // A jump somewhere new, not one of the player's first hops.
    if (this.known && !this.covering(reader.at)) this.started = true
    this.readers.add(reader)
    this.sweep()
    this.onReaders(this.readers.size)
  }

  private leave(reader: Reader) {
    if (!this.readers.delete(reader)) return
    if (this.started) this.sweep()
    else setTimeout(() => this.sweep(true), START_GRACE_MS)
    this.onReaders(this.readers.size)
  }

  private wanted(span: Span): boolean {
    for (const { at } of this.readers) if (span.end > at && span.offset <= at + this.segment) return true
    return false
  }

  /** Stops the parts on their way that nobody reads, so they don't hold up the ones the player waits for. */
  private sweep(now = this.started) {
    if (!now) return
    for (const span of [...this.spans]) {
      if (!span.coming || this.wanted(span)) continue
      span.stop()
      if (!span.length) this.drop(span)
    }
  }

  private drop(span: Span) {
    const i = this.spans.indexOf(span)
    if (i >= 0) this.spans.splice(i, 1)
  }

  /** Forgets the parts furthest from where the player reads once there are too many bytes. */
  private trim() {
    let held = this.spans.reduce((sum, span) => sum + span.got, 0)
    const from = (span: Span) => Math.min(...[...this.readers].map(({ at }) => Math.abs(span.offset - at)), Number.MAX_SAFE_INTEGER)
    const spare = this.spans.filter((span) => !span.coming && !this.wanted(span)).sort((a, b) => from(b) - from(a))
    for (const span of spare) {
      if (held <= this.keep) return
      held -= span.got
      this.drop(span)
    }
  }
}

/** The files being played, each kept a while after the player left, so opening it again is quick. */
export class StreamedFiles {
  private readonly files = new Map<string, { file: StreamedFile; timer?: ReturnType<typeof setTimeout> }>()

  constructor(
    private readonly idleMs = 30_000,
    /** A file that failed keeps failing this long: the player asks again a few times before it gives up. */
    private readonly failedMs = 3_000,
  ) {}

  get(key: string, ask: () => AskPart): StreamedFile {
    const held = this.files.get(key)
    if (held) return held.file
    // One video at a time is watched: the ones before it make room.
    for (const [other, { file }] of this.files) if (!this.reading.has(file)) this.forget(other)
    const file = new StreamedFile(ask())
    const entry: { file: StreamedFile; timer?: ReturnType<typeof setTimeout> } = { file }
    file.onReaders = (reading) => {
      clearTimeout(entry.timer)
      if (reading) return void this.reading.add(file)
      this.reading.delete(file)
      entry.timer = setTimeout(() => this.files.get(key) === entry && this.forget(key), file.failed ? this.failedMs : this.idleMs)
    }
    this.files.set(key, entry)
    return file
  }

  private readonly reading = new Set<StreamedFile>()

  private forget(key: string) {
    const held = this.files.get(key)
    if (!held) return
    clearTimeout(held.timer)
    this.files.delete(key)
    held.file.close()
  }
}

/** Read only the bytes a cached file's text preview can show. */
export async function localTextPreview(path: string, limit: number): Promise<{ text: string; cut: boolean }> {
  const file = await open(path, 'r')
  try {
    const size = (await file.stat()).size
    const bytes = Buffer.allocUnsafe(Math.min(size, limit))
    let read = 0
    while (read < bytes.length) {
      const { bytesRead } = await file.read(bytes, read, bytes.length - read, read)
      if (!bytesRead) break
      read += bytesRead
    }
    return { text: bytes.toString('utf8', 0, read), cut: size > limit }
  } finally {
    await file.close()
  }
}

/** The first [length] bytes of a file, on their own. */
export async function firstPart(ask: AskPart, length: number): Promise<Buffer> {
  const reply = await ask(0, length)
  const want = Math.min(reply.length ?? reply.size, length)
  return new Promise((resolve, reject) => {
    const chunks: Uint8Array[] = []
    reply.take({
      data: (chunk) => void chunks.push(chunk),
      end: (ok) => {
        const bytes = Buffer.concat(chunks)
        if (ok && bytes.length >= want) resolve(bytes)
        else reject(new Error(STOPPED))
      },
    })
  })
}
