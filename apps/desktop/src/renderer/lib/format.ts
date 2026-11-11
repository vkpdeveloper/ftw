export function minutesLabel(minutes: number): string {
  if (minutes < 60) return `${minutes} min`
  const h = Math.floor(minutes / 60)
  const m = minutes % 60
  return m ? `${h} h ${m} min` : `${h} h`
}

export function bytesLabel(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${Math.round(bytes / 1024)} KB`
  if (bytes < 1024 ** 3) return `${(bytes / 1024 / 1024).toFixed(1)} MB`
  return `${(bytes / 1024 ** 3).toFixed(2)} GB`
}

export const pathLabel = (path: 'lan' | 'tailscale' | null | undefined) =>
  path === 'tailscale' ? 'Tailscale' : path === 'lan' ? 'Same Wi-Fi' : 'Not connected'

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
  return `${since} Trying again in ${Math.ceil((nextTry - now) / 1000)} s.`
}
