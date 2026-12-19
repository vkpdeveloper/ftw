// Drag and drop on the phone screen window: files dropped on it go to the
// phone through the usual file sending (file.offer), and the handle beside
// Options drags the picture out as a PNG. The screen itself never drags out.
// Pure, so the window and the tests share it.

import type { Transfer } from './bridge'
import type { Rect } from './mirrorframe'

/** What the window knows of the phone a drop would go to. */
export interface DropPhone {
  name?: string
  connected: boolean
  /** The phone lists `files`: it takes file.offer from this computer. It drops it when its access switch is off. */
  files: boolean
}

/** What a drag of files over the window would do: send, or a short reason it can't. */
export type DropVerdict = { ok: true; title: string } | { ok: false; title: string; line: string }

/** Whether a drag carries files from the computer, rather than text or a link. */
export const carriesFiles = (types: readonly string[] | null | undefined): boolean => !!types && types.includes('Files')

export function dropVerdict(phone: DropPhone | null): DropVerdict {
  const name = phone?.name?.trim() || 'the phone'
  if (!phone?.connected) return { ok: false, title: 'Phone is not connected', line: 'Connect it to send files.' }
  if (!phone.files) return { ok: false, title: 'Sending files is off', line: 'Turn on Send files and links for this computer in Settings > Computers on the phone.' }
  return { ok: true, title: `Drop to send to ${name}` }
}

/** How a send of dropped files went. */
export interface DropResult {
  sent: number
  failed: number
  /** Folders and anything else that is not a plain file: never sent. */
  skipped: number
  /** Set when nothing could go at all. */
  reason?: string
  /** Stopped with Cancel before every file went. */
  cancelled?: boolean
  /** The phone went away partway; what was left did not go. */
  lost?: boolean
}

const files = (n: number) => (n === 1 ? '1 file' : `${n} files`)

/** The line shown once a send is over. */
export function dropResultLine(result: DropResult, phoneName?: string): string {
  if (result.reason) return result.reason
  const name = phoneName?.trim() || 'the phone'
  const total = result.sent + result.failed
  if (result.cancelled) return result.sent === 0 ? 'Stopped. Nothing was copied.' : `Stopped. Copied ${result.sent} of ${total} files to ${name}`
  if (result.lost) return result.sent === 0 ? 'The phone went away. Nothing was copied.' : `The phone went away. Copied ${result.sent} of ${total} files to ${name}`
  if (total === 0) return result.skipped ? 'Folders cannot be sent, only files.' : 'Nothing to send.'
  let line = result.failed === 0 ? `Sent ${files(result.sent)} to ${name}` : result.sent === 0 ? `${total === 1 ? 'The file' : 'The files'} could not be sent` : `Sent ${result.sent} of ${total} files to ${name}`
  if (result.skipped) line += result.skipped === 1 ? '. A folder was left out.' : `. ${result.skipped} folders were left out.`
  return line
}

const percent = (share: number) => `${Math.round(Math.max(0, Math.min(1, share)) * 100)}%`

/** The line while files are on their way, with how far along when known. */
export function sendingNote(count: number, share: number | null, now?: DropNow | null): string {
  if (now) return count === 1 ? `Copying ${now.name}` : `Copying ${now.name} (${now.index} of ${count})`
  const head = `Sending ${files(count)}`
  return share === null ? head : `${head}, ${percent(share)}`
}

/** Bytes as a person reads them: "820 KB", "12.4 MB", "1.2 GB". */
export function sizeText(bytes: number): string {
  const b = Math.max(0, bytes)
  if (b >= 1024 ** 3) return `${(b / 1024 ** 3).toFixed(1)} GB`
  if (b >= 1024 ** 2) return `${(b / 1024 ** 2).toFixed(1)} MB`
  return `${Math.round(b / 1024)} KB`
}

/** The second line under the bar: "45%, 12.4 MB of 27.6 MB". */
export function sentLine(share: number | null, now: DropNow | null): string | null {
  if (share === null || !now) return null
  return `${percent(share)}, ${sizeText(now.doneAll)} of ${sizeText(now.sizeAll)}`
}

/** The file of a drop on its way now, and the bytes of the whole drop so far. */
export interface DropNow {
  name: string
  /** Its place in the drop, from 1. */
  index: number
  doneAll: number
  sizeAll: number
}

/**
 * The file going now: the newest running outgoing row for one of [paths] that
 * came after the drop, else the last finished one. Null until any row shows.
 */
export function dropNow(transfers: readonly Transfer[], paths: readonly string[], before: ReadonlySet<string>): DropNow | null {
  const unique = [...new Set(paths)]
  let doneAll = 0
  let sizeAll = 0
  let current: { name: string; index: number } | null = null
  let last: { name: string; index: number } | null = null
  for (const [i, path] of unique.entries()) {
    const row = transfers.find((t) => t.direction === 'out' && t.path === path && !before.has(t.id))
    if (!row) continue
    sizeAll += row.size
    doneAll += row.state === 'done' ? row.size : Math.min(row.done, row.size)
    if (row.state === 'running' && !current) current = { name: row.name, index: i + 1 }
    last = { name: row.name, index: i + 1 }
  }
  const pick: { name: string; index: number } | null = current ?? last
  return pick ? { ...pick, doneAll, sizeAll } : null
}

/**
 * The banner on this computer once a drop is over, or null when there is
 * nothing to say there: nothing went, or it was stopped by hand.
 */
export function doneNotice(result: DropResult, phoneName?: string): { title: string; body: string } | null {
  if (result.reason || result.cancelled || result.sent === 0) return null
  const name = phoneName?.trim() || 'the phone'
  const total = result.sent + result.failed
  const title = result.failed === 0 ? `Copied to ${name}` : `Copied ${result.sent} of ${total} files to ${name}`
  const what = result.failed === 0 ? (result.sent === 1 ? 'The file is' : `All ${result.sent} files are`) : 'They are'
  return { title, body: `${what} in Downloads/CalmOS on the phone.` }
}

/**
 * How far along the sends for [paths] are, from the transfers list: the
 * newest outgoing row for each path that was not there before the drop
 * ([before] holds the ids seen then). Null until any row shows.
 */
export function dropShare(transfers: readonly Transfer[], paths: readonly string[], before: ReadonlySet<string>): number | null {
  let size = 0
  let done = 0
  let rows = 0
  for (const path of new Set(paths)) {
    const row = transfers.find((t) => t.direction === 'out' && t.path === path && !before.has(t.id))
    if (!row) continue
    rows++
    size += row.size
    done += row.state === 'done' ? row.size : Math.min(row.done, row.size)
  }
  if (!rows) return null
  return size > 0 ? done / size : 1
}

/** The drag handle beside the Options chip, on the title's side of it, [gap] px apart. */
export function dragHandleRect(options: Rect, mac: boolean, gap = 6): Rect {
  const x = mac ? options.x - options.width - gap : options.x + options.width + gap
  return { x, y: options.y, width: options.width, height: options.height }
}

/** The title, narrowed on both sides so it stays centred and clear of the handle. */
export function titleBeside(title: Rect, handle: Rect, gap = 6): Rect {
  const by = handle.width + gap
  return { ...title, x: title.x + by, width: Math.max(0, title.width - 2 * by) }
}

/** How far the pointer moves with the button down before a drag starts, in px. */
export const DRAG_SLOP = 4

export const draggedFar = (from: { x: number; y: number }, to: { x: number; y: number }): boolean =>
  Math.hypot(to.x - from.x, to.y - from.y) >= DRAG_SLOP

/**
 * Whether a drop is the window's own screenshot coming back: a drag out that
 * is let go over the window again. [draggingOut] is set while one may be on.
 */
export const ownShotDrop = (names: readonly string[], draggingOut: boolean): boolean =>
  draggingOut && names.length === 1 && /^Phone screen .*\.png$/i.test(names[0])
