import { shotName, type Rect, type Size } from './mirrorframe'

/** What a recording of the phone screen is saved as. */
export type RecordingExt = 'mp4' | 'webm'

export interface RecordingType {
  mime: string
  ext: RecordingExt
  /** Whether the type carries the phone's sound too. */
  audio: boolean
}

/** Enough for a sharp phone screen, text and all, at a size that stays easy to share. */
export const RECORD_BITRATE = 8_000_000
/** The most frames a second the recording takes; the phone sends fewer when little moves. */
export const RECORD_FPS = 60
/** The recording comes off in parts this long, so a long one never sits in memory. */
export const RECORD_SLICE_MS = 1000
/** A part bigger than this is not a part of a recording. */
export const MAX_RECORD_CHUNK = 64 * 1024 * 1024

/** The video's long side, in px: never less, so a small window still records clearly, and never more. */
export const RECORD_LONG_MIN = 960
export const RECORD_LONG_MAX = 1920

/** MP4 (H.264) first, as every player opens it; WebM when MP4 can't be recorded. With sound, those with sound first. */
const WITH_AUDIO: RecordingType[] = [
  { mime: 'video/mp4;codecs=avc1,mp4a.40.2', ext: 'mp4', audio: true },
  { mime: 'video/mp4;codecs=avc1,opus', ext: 'mp4', audio: true },
  { mime: 'video/webm;codecs=vp9,opus', ext: 'webm', audio: true },
  { mime: 'video/webm;codecs=vp8,opus', ext: 'webm', audio: true },
]
const VIDEO_ONLY: RecordingType[] = [
  { mime: 'video/mp4;codecs=avc1', ext: 'mp4', audio: false },
  { mime: 'video/webm;codecs=vp9', ext: 'webm', audio: false },
  { mime: 'video/webm;codecs=vp8', ext: 'webm', audio: false },
  { mime: 'video/webm', ext: 'webm', audio: false },
]

/** The best type this computer can record, with sound when asked and possible; null when it records none. */
export function pickRecordingType(supported: (mime: string) => boolean, audio: boolean): RecordingType | null {
  for (const type of audio ? [...WITH_AUDIO, ...VIDEO_ONLY] : VIDEO_ONLY) {
    try {
      if (supported(type.mime)) return type
    } catch {}
  }
  return null
}

export const isRecordingExt = (ext: unknown): ext is RecordingExt => ext === 'mp4' || ext === 'webm'

/** "Phone screen 2026-12-12 at 17.05.32.mp4", named like screenshots, by when it started. */
export function recordingName(at: Date, ext: RecordingExt): string {
  return shotName(at).replace(/\.png$/, `.${ext}`)
}

/** 0:05, 12:34, 1:02:03. */
export function formatElapsed(ms: number): string {
  const total = Math.max(0, Math.floor((Number.isFinite(ms) ? ms : 0) / 1000))
  const h = Math.floor(total / 3600)
  const m = Math.floor((total % 3600) / 60)
  const s = total % 60
  const two = (n: number) => String(n).padStart(2, '0')
  return h > 0 ? `${h}:${two(m)}:${two(s)}` : `${m}:${two(s)}`
}

/**
 * The video's size for a picture of [shown] size: the same shape, its long
 * side kept between the bounds, both sides even as video encoders need. It
 * stays this size for the whole recording.
 */
export function recordSize(shown: Size, longMin = RECORD_LONG_MIN, longMax = RECORD_LONG_MAX): Size {
  const w = shown.width > 0 ? shown.width : 1080
  const h = shown.height > 0 ? shown.height : 2400
  const long = Math.max(w, h)
  const target = Math.min(longMax, Math.max(longMin, long))
  const k = target / long
  const even = (n: number) => Math.max(2, Math.round(n / 2) * 2)
  return { width: even(w * k), height: even(h * k) }
}

/** Where a picture of [picture] size goes in [box], as large as fits and centred; the rest stays dark. */
export function fitInside(picture: Size, box: Size): Rect {
  if (picture.width <= 0 || picture.height <= 0) return { x: 0, y: 0, width: box.width, height: box.height }
  const k = Math.min(box.width / picture.width, box.height / picture.height)
  const width = picture.width * k
  const height = picture.height * k
  return { x: (box.width - width) / 2, y: (box.height - height) / 2, width, height }
}

/**
 * Where a recording is saved: the computer's Desktop on every system, so it
 * is right there when it stops, or the home folder when there is no Desktop.
 * [desktop] is the system's own Desktop path (a moved or synced Desktop
 * included), or undefined when it has none.
 */
export function recordingFolder(
  desktop: string | undefined,
  home: string,
  exists: (dir: string) => boolean,
): { dir: string; folder: string } {
  if (desktop && exists(desktop)) return { dir: desktop, folder: 'Desktop' }
  return { dir: home, folder: 'your home folder' }
}
