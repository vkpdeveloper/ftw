// Drag and drop on the phone screen window: files dropped on it go to the
// phone through the usual file sending (file.offer), and the picture drags
// out as a PNG. Pure, so the window and the tests share it.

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
}

const files = (n: number) => (n === 1 ? '1 file' : `${n} files`)

/** The line shown once a send is over. */
export function dropResultLine(result: DropResult, phoneName?: string): string {
  if (result.reason) return result.reason
  const name = phoneName?.trim() || 'the phone'
  const total = result.sent + result.failed
  if (total === 0) return result.skipped ? 'Folders cannot be sent, only files.' : 'Nothing to send.'
  let line = result.failed === 0 ? `Sent ${files(result.sent)} to ${name}` : result.sent === 0 ? `${total === 1 ? 'The file' : 'The files'} could not be sent` : `Sent ${result.sent} of ${total} files to ${name}`
  if (result.skipped) line += result.skipped === 1 ? '. A folder was left out.' : `. ${result.skipped} folders were left out.`
  return line
}

/** The line while files are on their way, with how far along when known. */
export function sendingNote(count: number, share: number | null): string {
  const head = `Sending ${files(count)}`
  return share === null ? head : `${head}, ${Math.round(Math.max(0, Math.min(1, share)) * 100)}%`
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
 * Whether a press on the screen may drag the picture out: the main button,
 * with Alt (Option on a Mac) held while [controlling], where a plain drag is
 * a swipe on the phone. View only, a plain drag will do.
 */
export const startsShotDrag = (e: { altKey: boolean; button: number; ctrlKey?: boolean; metaKey?: boolean }, controlling: boolean): boolean =>
  e.button === 0 && !e.ctrlKey && !e.metaKey && (e.altKey || !controlling)

/**
 * Whether a drop is the window's own screenshot coming back: a drag out that
 * is let go over the window again. [draggingOut] is set while one may be on.
 */
export const ownShotDrop = (names: readonly string[], draggingOut: boolean): boolean =>
  draggingOut && names.length === 1 && /^Phone screen .*\.png$/i.test(names[0])
