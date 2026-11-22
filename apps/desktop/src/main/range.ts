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
