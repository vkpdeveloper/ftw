import type { PathKind } from '../../shared/bridge'
import { retryWait, WIFI } from '../../shared/home'

export function minutesLabel(minutes: number): string {
  if (minutes < 60) return `${minutes} min`
  const h = Math.floor(minutes / 60)
  const m = minutes % 60
  return m ? `${h} h ${m} min` : `${h} h`
}

/** Short value over a bar: "45 min", "2.1 h", nothing for an empty day. */
export function barLabel(minutes: number): string {
  if (minutes < 1) return ''
  if (minutes < 60) return `${Math.round(minutes)} min`
  return `${(minutes / 60).toFixed(1)} h`
}

/** The toast for files sent by drop or by Send files. */
export const sendingLine = (count: number, phone: string) => `Sending ${count === 1 ? '1 file' : `${count} files`} to ${phone}`

export function bytesLabel(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${Math.round(bytes / 1024)} KB`
  if (bytes < 1024 ** 3) return `${(bytes / 1024 / 1024).toFixed(1)} MB`
  return `${(bytes / 1024 ** 3).toFixed(2)} GB`
}

/** A video's length the way players show it: "0:07", "12:30", "1:02:05". */
export function durationLabel(ms: number): string {
  const total = Math.max(0, Math.round(ms / 1000))
  const h = Math.floor(total / 3600)
  const m = Math.floor((total % 3600) / 60)
  const s = String(total % 60).padStart(2, '0')
  return h ? `${h}:${String(m).padStart(2, '0')}:${s}` : `${m}:${s}`
}

export const pathLabel = (path: PathKind | null | undefined) =>
  path === 'usb' ? 'USB cable' : path === 'tailscale' ? 'Tailscale' : path === 'lan' ? `Same ${WIFI}` : path === 'relay' ? 'Relay' : 'Not connected'

/** A phone found on more than one route: "Same Wi-Fi + Tailscale + Relay", fastest first; one route reads as [pathLabel]. */
export const routesLabel = (path: PathKind, routes?: PathKind[]) => {
  const found = (['usb', 'lan', 'tailscale', 'relay'] as const).filter((r) => routes?.includes(r))
  return found.length > 1 ? found.map((r) => pathLabel(r)).join(' + ') : pathLabel(path)
}

const DAY_MS = 24 * 60 * 60_000

/** "9:00 PM" today, "Mon 9:00 PM" this past week, "Nov 10" before that. */
export function sinceLabel(time: number, now = Date.now()): string {
  const date = new Date(time)
  const clock = date.toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' })
  if (date.toDateString() === new Date(now).toDateString()) return clock
  if (now - time < 6 * DAY_MS) return `${date.toLocaleDateString([], { weekday: 'short' })} ${clock}`
  return date.toLocaleDateString([], { month: 'short', day: 'numeric' })
}

/** The one line every page shows while the phone is away. */
export function awayLine(name: string, lastSeen: number | null, nextTry: number | null, now = Date.now()): string {
  const since = lastSeen ? `${name} is away since ${sinceLabel(lastSeen, now)}.` : `${name} is away.`
  if (nextTry === null || nextTry <= now) return `${since} Trying now.`
  return `${since} Trying again in ${retryWait(nextTry - now)}.`
}

function startOfDay(time: number): number {
  const date = new Date(time)
  date.setHours(0, 0, 0, 0)
  return date.getTime()
}

/** "Today", "Yesterday", a weekday this past week, else "Nov 10" (with the year when not this one). */
export function dayLabel(time: number, now = Date.now()): string {
  const days = Math.round((startOfDay(now) - startOfDay(time)) / DAY_MS)
  if (days === 0) return 'Today'
  if (days === 1) return 'Yesterday'
  const date = new Date(time)
  if (days > 1 && days < 7) return date.toLocaleDateString([], { weekday: 'long' })
  const sameYear = date.getFullYear() === new Date(now).getFullYear()
  return date.toLocaleDateString([], sameYear ? { month: 'short', day: 'numeric' } : { month: 'short', day: 'numeric', year: 'numeric' })
}

/** For a row: "Today, 12:31 PM", "Yesterday", "Mon" this past week, else as dayLabel. */
export function shortDate(time: number, now = Date.now()): string {
  const day = dayLabel(time, now)
  if (day === 'Today') return `Today, ${new Date(time).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' })}`
  const days = Math.round((startOfDay(now) - startOfDay(time)) / DAY_MS)
  if (days > 1 && days < 7) return new Date(time).toLocaleDateString([], { weekday: 'short' })
  return day
}

/** A new run starts on a change of side, a new day or a quiet gap this long. */
const RUN_GAP_MS = 15 * 60_000

/**
 * Where a conversation gets a day label (before a message) and a time (under
 * the last bubble of each run).
 */
export function threadMarks(messages: { time: number; out: boolean }[], now = Date.now()): { day: string | null; time: string | null }[] {
  return messages.map((m, i) => {
    const prev = messages[i - 1]
    const next = messages[i + 1]
    const newDay = !prev || startOfDay(prev.time) !== startOfDay(m.time)
    const runEnds = !next || next.out !== m.out || startOfDay(next.time) !== startOfDay(m.time) || next.time - m.time >= RUN_GAP_MS
    return {
      day: newDay ? dayLabel(m.time, now) : null,
      time: runEnds ? new Date(m.time).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' }) : null,
    }
  })
}
