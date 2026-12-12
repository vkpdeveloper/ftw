// Videos from Photos play straight off the phone: the window's <video> asks
// calmfile:// for byte ranges, and each answer is read from the phone in
// ranged photos.get segments as the player takes it.

/**
 * Most bytes one photos.get asks for. Chromium's player gives up on a range
 * that comes back shorter than asked (a moov at the end of a camera file is
 * then never reached), so every answer runs to the end the player asked for,
 * fetched one segment at a time as it reads. A long video never piles up in
 * memory, and a seek drops at most one segment.
 */
export const SEGMENT = 8 * 1024 * 1024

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

/** One segment's bytes as they come from the phone, held until the player reads them. */
export class SegmentBytes {
  private chunks: Uint8Array[] = []
  private ended: boolean | null = null
  private wake: (() => void) | null = null

  push(chunk: Uint8Array) {
    this.chunks.push(chunk)
    this.wake?.()
  }

  end(ok: boolean) {
    this.ended = ok
    this.wake?.()
  }

  /** Hands every chunk to [take] in order, as it comes; rejects if the phone stopped it. */
  async drain(take: (chunk: Uint8Array) => void): Promise<void> {
    for (;;) {
      while (this.chunks.length > 0) take(this.chunks.shift() as Uint8Array)
      if (this.ended === true) return
      if (this.ended === false) throw new Error('The phone stopped the video')
      await new Promise<void>((resolve) => (this.wake = resolve))
      this.wake = null
    }
  }
}

export interface Segment {
  /** Bytes this segment covers. */
  length: number
  bytes: SegmentBytes
  cancel(): void
}

/**
 * Reads up to byte [last] a segment at a time. Once a segment has all
 * arrived, the next is asked for straight away, so it comes while the player
 * plays this one instead of after: at most one segment waits ahead, and a
 * seek or close cancels it.
 */
export class SegmentReader {
  private ahead: Promise<Segment> | null
  private current: Segment | null = null
  private stopped = false

  constructor(
    first: Segment,
    private next: number,
    private readonly last: number,
    private readonly open: (offset: number, length: number) => Promise<Segment>,
    private readonly size = SEGMENT,
  ) {
    this.ahead = Promise.resolve(first)
  }

  /** The next segment, chunk by chunk, into [take]. True once the last byte went; never true after [stop]. */
  async pull(take: (chunk: Uint8Array) => void): Promise<boolean> {
    const pending = this.ahead ?? this.ask(this.next)
    this.ahead = null
    const segment = await pending
    if (this.stopped) {
      segment.cancel()
      return false
    }
    if (!(segment.length > 0)) throw new Error('The phone sent nothing')
    this.current = segment
    this.next += segment.length
    await segment.bytes.drain(take)
    this.current = null
    if (this.next > this.last) return true
    if (!this.stopped) this.ahead = this.ask(this.next)
    return false
  }

  /** The player let go: stop the segment coming in and the one asked for ahead. */
  stop() {
    this.stopped = true
    this.current?.cancel()
    const ahead = this.ahead
    this.ahead = null
    void ahead?.then(
      (segment) => segment.cancel(),
      () => {},
    )
  }

  private ask(offset: number): Promise<Segment> {
    const asked = this.open(offset, Math.min(this.size, this.last - offset + 1))
    asked.catch(() => {})
    return asked
  }
}
