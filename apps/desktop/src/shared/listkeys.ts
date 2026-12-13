import type { OpenWhere } from './richnotif'

/**
 * The arrow keys on a list: the next or previous of [keys] from [current],
 * stopping at the ends. With nothing picked yet, down picks the first and up the last.
 */
export function stepKey(keys: readonly string[], current: string | null, delta: 1 | -1): string | null {
  if (!keys.length) return null
  const at = current === null ? -1 : keys.indexOf(current)
  if (at < 0) return delta > 0 ? keys[0] : keys[keys.length - 1]
  return keys[Math.min(keys.length - 1, Math.max(0, at + delta))]
}

/** Which key to pick once [gone] leaves the list: the one after it, else the one before, else none. */
export function keyAfter(keys: readonly string[], gone: string): string | null {
  const at = keys.indexOf(gone)
  if (at < 0) return null
  return keys[at + 1] ?? keys[at - 1] ?? null
}

/**
 * What Enter does on a notification: open it in its app on this computer,
 * else on the phone, else its link, else start a reply.
 */
export function enterAction(can: { app: boolean; phone: boolean; link: boolean; reply: boolean }): OpenWhere | 'reply' | null {
  if (can.app) return 'app'
  if (can.phone) return 'phone'
  if (can.link) return 'link'
  if (can.reply) return 'reply'
  return null
}

/** The find shortcut: Cmd F on a Mac, Ctrl F elsewhere, with no other modifier. */
export function isFindKey(event: { key: string; metaKey: boolean; ctrlKey: boolean; altKey: boolean; shiftKey: boolean }, mac: boolean): boolean {
  if (event.key.toLowerCase() !== 'f' || event.altKey || event.shiftKey) return false
  return mac ? event.metaKey && !event.ctrlKey : event.ctrlKey && !event.metaKey
}
