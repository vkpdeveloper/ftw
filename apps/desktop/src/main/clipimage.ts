import { createHash } from 'node:crypto'

/** Longest side sent to the phone; bigger images are scaled down. */
export const MAX_EDGE = 4096
/** Bigger images are neither sent nor taken. Matches the phone. */
export const MAX_BYTES = 40 * 1024 * 1024

const RAW_PREFIX = 'electron application/osclipboard;format='

/**
 * The platform's own image format among a clipboard item's types, read as
 * stored bytes. `image/png` itself is re-encoded on every read, which costs
 * milliseconds per megabyte, so the 1 s watch fingerprints this instead.
 */
export function rawImageType(types: readonly string[]): string | null {
  const raw = types.filter((t) => t.startsWith(RAW_PREFIX))
  return raw.find((t) => /png/i.test(t)) ?? raw.find((t) => /tiff|bmp|dib|jpe?g|gif|image/i.test(t)) ?? null
}

/**
 * Tells one image from the next without hashing all of it: the length plus
 * up to 64 KB sampled evenly across the bytes. Raw formats are compressed
 * (PNG first), so a different image almost always differs in length or in
 * every sampled window after the first changed pixel.
 */
export function sampledHash(bytes: Uint8Array): string {
  const hash = createHash('sha1').update(String(bytes.length))
  const sample = 64
  const count = 1024
  if (bytes.length <= sample * count) {
    hash.update(bytes)
  } else {
    const step = Math.floor((bytes.length - sample) / (count - 1))
    for (let i = 0; i < count; i++) hash.update(bytes.subarray(i * step, i * step + sample))
  }
  return hash.digest('hex')
}

/** The size to scale to so the long side is at most [max], or null when it already fits. */
export function fitWithin(width: number, height: number, max = MAX_EDGE): { width: number; height: number } | null {
  const long = Math.max(width, height)
  if (long <= max) return null
  const scale = max / long
  return { width: Math.max(1, Math.round(width * scale)), height: Math.max(1, Math.round(height * scale)) }
}

const PNG_SIGNATURE = [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]

/** Whether [bytes] start like a PNG file. */
export const isPng = (bytes: Uint8Array) => bytes.length >= 8 && PNG_SIGNATURE.every((b, i) => bytes[i] === b)

/** A copy lands on the clipboard a moment after its key press: input this close before the last look still counts as new. */
export const INPUT_SLACK_MS = 2000
/** With nobody at the keys the clipboard is still looked at this often, for copies no input here made. */
export const IDLE_LOOK_MS = 30_000
/** An image whose clipboard formats did not change is read again at most this often after fresh input, and every [IDLE_LOOK_MS] without. */
export const IMAGE_RECHECK_MS = 5000

/**
 * Whether there may have been keyboard or mouse input since [since], given
 * the system idle time [idleS] (whole seconds, rounded down, so the last
 * input was at most `now - idleS * 1000`).
 */
export function inputSince(now: number, idleS: number, since: number, slackMs = INPUT_SLACK_MS): boolean {
  return now - idleS * 1000 > since - slackMs
}

/** Whether the clipboard watch looks now: after fresh input, or now and then without any. */
export function clipLookDue(now: number, idleS: number, lastLookAt: number): boolean {
  return inputSince(now, idleS, lastLookAt) || now - lastLookAt >= IDLE_LOOK_MS
}

/**
 * Whether to read the image bytes: when the cheap signals (formats, text)
 * changed, or when an image with the same formats has sat there a while and
 * the person has been at the keys since it was last read (a second
 * screenshot keeps the first one's formats), or, with nobody at the keys,
 * once per idle look, for an image another app put there.
 */
export function imageReadDue(s: { signalsChanged: boolean; hasImage: boolean; now: number; idleS: number; lastReadAt: number }): boolean {
  if (s.signalsChanged) return true
  if (!s.hasImage) return false
  const since = s.now - s.lastReadAt
  return (since >= IMAGE_RECHECK_MS && inputSince(s.now, s.idleS, s.lastReadAt)) || since >= IDLE_LOOK_MS
}
