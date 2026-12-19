// A MOV movie of still JPEG pictures, for a run's step film: each picture is one sample that
// shows for its own time. Nothing is decoded or encoded here; the pictures go in as they are, and every one is a key
// frame. The Mac's own video player and most others open it.

/** The movie's clock: 1000 ticks a second, so durations are in ms. */
export const MOV_TIMESCALE = 1000

export interface MovFrame {
  /** One baseline JPEG, the movie's size. */
  jpeg: Uint8Array
  /** How long it shows, in ms. */
  ms: number
}

const u8 = (n: number) => Uint8Array.of(n & 0xff)
const u16 = (n: number) => Uint8Array.of((n >>> 8) & 0xff, n & 0xff)
const u32 = (n: number) => Uint8Array.of((n >>> 24) & 0xff, (n >>> 16) & 0xff, (n >>> 8) & 0xff, n & 0xff)
const ascii = (s: string) => Uint8Array.from(s, (c) => c.charCodeAt(0) & 0xff)
const zeros = (n: number) => new Uint8Array(n)

function cat(parts: Uint8Array[]): Uint8Array {
  const out = new Uint8Array(parts.reduce((sum, p) => sum + p.length, 0))
  let at = 0
  for (const p of parts) {
    out.set(p, at)
    at += p.length
  }
  return out
}

function box(type: string, ...parts: Uint8Array[]): Uint8Array {
  const body = cat(parts)
  return cat([u32(body.length + 8), ascii(type), body])
}

/** A full box: version and flags first. */
const full = (type: string, version: number, flags: number, ...parts: Uint8Array[]) => box(type, u8(version), Uint8Array.of((flags >>> 16) & 0xff, (flags >>> 8) & 0xff, flags & 0xff), ...parts)

/** The unity matrix every track and movie header carries. */
const MATRIX = cat([u32(0x00010000), u32(0), u32(0), u32(0), u32(0x00010000), u32(0), u32(0), u32(0), u32(0x40000000)])

/** A Pascal string padded to [size] bytes, as MOV names its compressors. */
function pascal(s: string, size: number): Uint8Array {
  const text = ascii(s.slice(0, size - 1))
  const out = zeros(size)
  out[0] = text.length
  out.set(text, 1)
  return out
}

/** Whether [bytes] starts as a JPEG does. */
export const isJpeg = (bytes: Uint8Array) => bytes.length > 4 && bytes[0] === 0xff && bytes[1] === 0xd8 && bytes[2] === 0xff

/**
 * The movie: ftyp, then the pictures in mdat, then moov, which says where each one is and how long it shows. Every
 * frame must be a JPEG of [width]×[height]; one that isn't throws. Under 4 GB, which a step film never nears.
 */
export function jpegMov(frames: MovFrame[], width: number, height: number): Uint8Array {
  if (!frames.length) throw new Error('A movie needs a picture')
  if (frames.some((f) => !isJpeg(f.jpeg))) throw new Error('Every picture must be a JPEG')
  const ftyp = box('ftyp', ascii('qt  '), u32(0x200), ascii('qt  '))
  const dataSize = frames.reduce((sum, f) => sum + f.jpeg.length, 0)
  if (dataSize + ftyp.length + 8 > 0xffff_ffff) throw new Error('Too big for one movie')
  const mdat = cat([u32(dataSize + 8), ascii('mdat'), ...frames.map((f) => f.jpeg)])
  const offsets: number[] = []
  let at = ftyp.length + 8
  for (const f of frames) {
    offsets.push(at)
    at += f.jpeg.length
  }
  const durations = frames.map((f) => Math.max(1, Math.round(f.ms)))
  const total = durations.reduce((sum, d) => sum + d, 0)

  // Runs of equal durations, as stts keeps them.
  const runs: { count: number; ms: number }[] = []
  for (const d of durations) {
    const last = runs[runs.length - 1]
    if (last && last.ms === d) last.count++
    else runs.push({ count: 1, ms: d })
  }

  const mvhd = full('mvhd', 0, 0, u32(0), u32(0), u32(MOV_TIMESCALE), u32(total), u32(0x00010000), u16(0x0100), zeros(10), MATRIX, zeros(24), u32(2))
  // Enabled, in the movie and in its preview.
  const tkhd = full('tkhd', 0, 0x7, u32(0), u32(0), u32(1), u32(0), u32(total), zeros(8), u16(0), u16(0), u16(0), u16(0), MATRIX, u32(width * 0x10000), u32(height * 0x10000))
  const mdhd = full('mdhd', 0, 0, u32(0), u32(0), u32(MOV_TIMESCALE), u32(total), u16(0x7fff), u16(0))
  const hdlr = full('hdlr', 0, 0, ascii('mhlr'), ascii('vide'), u32(0), u32(0), u32(0), pascal('VideoHandler', 13))
  const vmhd = full('vmhd', 0, 1, u16(0), u16(0), u16(0), u16(0))
  const dhlr = full('hdlr', 0, 0, ascii('dhlr'), ascii('alis'), u32(0), u32(0), u32(0), pascal('DataHandler', 12))
  // One data reference: this file itself.
  const dinf = box('dinf', full('dref', 0, 0, u32(1), full('alis', 0, 1)))
  const jpeg = box(
    'jpeg',
    zeros(6),
    u16(1), // data reference
    u16(0),
    u16(0), // version, revision
    u32(0), // vendor
    u32(0), // temporal quality
    u32(0x200), // spatial quality: normal
    u16(width),
    u16(height),
    u32(72 * 0x10000),
    u32(72 * 0x10000),
    u32(0),
    u16(1), // frames per sample
    pascal('Photo - JPEG', 32),
    u16(24),
    u16(0xffff), // no colour table
  )
  const stsd = full('stsd', 0, 0, u32(1), jpeg)
  const stts = full('stts', 0, 0, u32(runs.length), ...runs.flatMap((r) => [u32(r.count), u32(r.ms)]))
  // Each picture is a chunk of its own.
  const stsc = full('stsc', 0, 0, u32(1), u32(1), u32(1), u32(1))
  const stsz = full('stsz', 0, 0, u32(0), u32(frames.length), ...frames.map((f) => u32(f.jpeg.length)))
  const stco = full('stco', 0, 0, u32(offsets.length), ...offsets.map(u32))
  const stbl = box('stbl', stsd, stts, stsc, stsz, stco)
  const minf = box('minf', vmhd, dhlr, dinf, stbl)
  const mdia = box('mdia', mdhd, hdlr, minf)
  const trak = box('trak', tkhd, mdia)
  const moov = box('moov', mvhd, trak)
  return cat([ftyp, mdat, moov])
}

/** A JPEG's size from its start-of-frame marker, or null when it has none. */
export function jpegSize(bytes: Uint8Array): { width: number; height: number } | null {
  if (!isJpeg(bytes)) return null
  let i = 2
  while (i + 9 < bytes.length) {
    if (bytes[i] !== 0xff) return null
    const marker = bytes[i + 1] as number
    if (marker === 0xd8 || marker === 0x01 || (marker >= 0xd0 && marker <= 0xd7)) {
      i += 2
      continue
    }
    const length = ((bytes[i + 2] as number) << 8) | (bytes[i + 3] as number)
    // Start of frame: baseline, extended, progressive or lossless (not DHT, JPG or DAC).
    if (marker >= 0xc0 && marker <= 0xcf && marker !== 0xc4 && marker !== 0xc8 && marker !== 0xcc) {
      return { height: ((bytes[i + 5] as number) << 8) | (bytes[i + 6] as number), width: ((bytes[i + 7] as number) << 8) | (bytes[i + 8] as number) }
    }
    i += 2 + length
  }
  return null
}
