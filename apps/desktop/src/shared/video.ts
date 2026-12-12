/** Same limit as a protocol stream chunk. */
const MAX_STREAM_CHUNK = 60_000

// Screen video chunks: 1 byte flags, 7 bytes big-endian presentation time in
// microseconds, then H.264 Annex-B bytes. A long access unit continues in the
// next chunks with flag bit 7 set.
export const FLAG_KEY = 0x01
export const FLAG_CONFIG = 0x02
export const FLAG_CONTINUED = 0x80
const HEADER = 8
const ROOM = MAX_STREAM_CHUNK - HEADER
/** Most bytes held for one access unit; a phone that keeps continuing past this gets the unit dropped. */
export const MAX_ACCESS_UNIT = 8 * 1024 * 1024

export interface AccessUnit {
  key: boolean
  config: boolean
  ptsUs: number
  data: Uint8Array
}

function header(flags: number, ptsUs: number): Uint8Array {
  const out = new Uint8Array(HEADER)
  out[0] = flags
  const high = Math.floor(ptsUs / 2 ** 32)
  const low = ptsUs >>> 0
  out[1] = (high >>> 16) & 0xff
  out[2] = (high >>> 8) & 0xff
  out[3] = high & 0xff
  new DataView(out.buffer).setUint32(4, low)
  return out
}

/** Splits one access unit into stream chunks, each filled to the limit before the next. */
export function packAccessUnit(data: Uint8Array, flags: number, ptsUs: number): Uint8Array[] {
  const chunks: Uint8Array[] = []
  for (let offset = 0; offset < data.length || offset === 0; offset += ROOM) {
    const part = data.subarray(offset, offset + ROOM)
    const chunk = new Uint8Array(HEADER + part.length)
    chunk.set(header(offset === 0 ? flags : flags | FLAG_CONTINUED, ptsUs))
    chunk.set(part, HEADER)
    chunks.push(chunk)
    if (data.length === 0) break
  }
  return chunks
}

/**
 * Rebuilds access units from chunks. A chunk shorter than the limit ends its
 * unit right away; a full one waits for either a continuation or the next unit.
 */
export class AccessUnitAssembler {
  private parts: Uint8Array[] = []
  private held = 0
  private flags = 0
  private ptsUs = 0

  push(chunk: Uint8Array): AccessUnit[] {
    if (chunk.length < HEADER) return []
    const flags = chunk[0]
    const view = new DataView(chunk.buffer, chunk.byteOffset, chunk.byteLength)
    const ptsUs = ((chunk[1] << 16) | (chunk[2] << 8) | chunk[3]) * 2 ** 32 + view.getUint32(4)
    const body = chunk.subarray(HEADER)
    const out: AccessUnit[] = []
    if (flags & FLAG_CONTINUED) {
      if (!this.parts.length) return out // lost the start; drop it
    } else {
      const held = this.flush()
      if (held) out.push(held)
      this.flags = flags
      this.ptsUs = ptsUs
    }
    if (this.held + body.length > MAX_ACCESS_UNIT) {
      this.drop() // too big for any frame; its later continuations drop too
      return out
    }
    this.parts.push(body)
    this.held += body.length
    if (body.length < ROOM) {
      const done = this.flush()
      if (done) out.push(done)
    }
    return out
  }

  private drop(): void {
    this.parts = []
    this.held = 0
  }

  private flush(): AccessUnit | null {
    if (!this.parts.length) return null
    const data = new Uint8Array(this.held)
    let offset = 0
    for (const part of this.parts) {
      data.set(part, offset)
      offset += part.length
    }
    this.drop()
    return {
      key: (this.flags & FLAG_KEY) !== 0,
      config: (this.flags & FLAG_CONFIG) !== 0,
      ptsUs: this.ptsUs,
      data,
    }
  }
}

/** `avc1.PPCCLL` from the first SPS NAL in Annex-B bytes, for VideoDecoder.configure. */
export function avcCodecString(annexB: Uint8Array): string | null {
  for (let i = 0; i + 4 < annexB.length; i++) {
    const startCode = annexB[i] === 0 && annexB[i + 1] === 0 && annexB[i + 2] === 1
    if (!startCode) continue
    const nal = annexB[i + 3]
    if ((nal & 0x1f) === 7 && i + 6 < annexB.length) {
      const hex = (n: number) => n.toString(16).padStart(2, '0')
      return `avc1.${hex(annexB[i + 4])}${hex(annexB[i + 5])}${hex(annexB[i + 6])}`
    }
  }
  return null
}

export interface Nal {
  type: number
  /** Offset of the start code. */
  start: number
  /** Offset of the first byte after the start code. */
  body: number
  end: number
}

/** NAL units in Annex-B bytes, split on 3- and 4-byte start codes. */
export function nalUnits(annexB: Uint8Array): Nal[] {
  const starts: { start: number; body: number }[] = []
  for (let i = 0; i + 3 <= annexB.length; i++) {
    if (annexB[i] !== 0 || annexB[i + 1] !== 0 || annexB[i + 2] !== 1) continue
    starts.push({ start: i > 0 && annexB[i - 1] === 0 ? i - 1 : i, body: i + 3 })
    i += 2
  }
  return starts
    .filter((s) => s.body < annexB.length)
    .map((s, n) => ({ type: annexB[s.body] & 0x1f, start: s.start, body: s.body, end: n + 1 < starts.length ? starts[n + 1].start : annexB.length }))
}

/** Just the SPS and PPS NAL units, each behind a 4-byte start code. */
export function parameterSets(annexB: Uint8Array): Uint8Array | null {
  const parts = nalUnits(annexB).filter((n) => n.type === 7 || n.type === 8)
  if (!parts.length) return null
  const out = new Uint8Array(parts.reduce((sum, n) => sum + 4 + n.end - n.body, 0))
  let offset = 0
  for (const n of parts) {
    out.set([0, 0, 0, 1], offset)
    out.set(annexB.subarray(n.body, n.end), offset + 4)
    offset += 4 + n.end - n.body
  }
  return out
}

/** Whether two byte runs are the same, such as the parameter sets before and after a key frame. */
export function sameBytes(a: Uint8Array, b: Uint8Array): boolean {
  if (a.length !== b.length) return false
  for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) return false
  return true
}

/**
 * Asks the phone for a key frame while a decoder waits for one: at once,
 * then at most once per [gapMs], so a slow decoder never floods the phone.
 */
export class KeyFrameAsker {
  private last = -Infinity

  constructor(
    private readonly send: () => void,
    private readonly gapMs = 1000,
    private readonly now: () => number = () => Date.now(),
  ) {}

  ask(): void {
    const t = this.now()
    if (t - this.last < this.gapMs) return
    this.last = t
    this.send()
  }
}
