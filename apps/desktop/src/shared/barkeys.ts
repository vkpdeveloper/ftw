// Keys given to bar rows (Cmd or Ctrl+K, Set shortcut): which row, the key,
// and what the row did when the key was set, for when the row can't be made
// again from the bar's data. Kept with the bar's memory in userData/bar.json
// and cleared with it. Pure, so main and tests share it.

import type { BarAction } from './bar'
import { remembered } from './palette'
import type { BarShortcut } from './shortcuts'

export interface BarKey extends BarShortcut {
  /** What the row ran when the key was set; the row as it is now wins when it is still there. */
  action?: BarAction
  /** For a row that types into the bar (Set an alarm): what it types. */
  fill?: string
}

/** At most this many rows have keys. */
export const MAX_BAR_KEYS = 40
const MAX_ID = 300
const MAX_TITLE = 200

/** A row can have a key when the bar remembers it by id: not a row made from the typed text. */
export const keyable = (id: string) => remembered(id) && id.length <= MAX_ID

/** One key from the bar or from disk, with only the fields it may have; null for anything else. */
export function cleanBarKey(raw: unknown, cleanAction: (raw: unknown) => BarAction | null): BarKey | null {
  if (!raw || typeof raw !== 'object') return null
  const k = raw as Record<string, unknown>
  if (typeof k.id !== 'string' || !keyable(k.id)) return null
  if (typeof k.accelerator !== 'string' || !k.accelerator.trim() || k.accelerator.length > 100) return null
  if (typeof k.title !== 'string' || !k.title.trim()) return null
  const action = k.action === undefined ? null : cleanAction(k.action)
  const fill = typeof k.fill === 'string' && k.fill.trim() ? k.fill.slice(0, MAX_TITLE) : undefined
  if (!action && !fill) return null
  return { id: k.id, title: k.title.trim().slice(0, MAX_TITLE), accelerator: k.accelerator.trim(), ...(action ? { action } : {}), ...(fill ? { fill } : {}) }
}

/** The keys kept on disk: the ones that read, a row once, at most [MAX_BAR_KEYS]. */
export function cleanBarKeys(raw: unknown, cleanAction: (raw: unknown) => BarAction | null): BarKey[] {
  if (!Array.isArray(raw)) return []
  const out: BarKey[] = []
  const seen = new Set<string>()
  for (const item of raw) {
    const key = cleanBarKey(item, cleanAction)
    if (!key || seen.has(key.id)) continue
    seen.add(key.id)
    out.push(key)
    if (out.length >= MAX_BAR_KEYS) break
  }
  return out
}

/** [list] with [key] in its row's place, or added last; null when a new row would pass the cap. */
export function withBarKey(list: readonly BarKey[], key: BarKey): BarKey[] | null {
  const at = list.findIndex((k) => k.id === key.id)
  if (at >= 0) return list.map((k, i) => (i === at ? key : k))
  if (list.length >= MAX_BAR_KEYS) return null
  return [...list, key]
}

export const withoutBarKey = (list: readonly BarKey[], id: string): BarKey[] => list.filter((k) => k.id !== id)

/**
 * What pressing a row's key does: run the row as it is now, or, when the
 * bar's data no longer makes that row, what it ran when the key was set; a
 * row that types into the bar opens the bar with its words.
 */
export function keyPress(key: BarKey, now: { action?: BarAction | null; fill?: string; local?: string } | null): { run: BarAction } | { open: string } {
  if (now) {
    if (now.local === 'fill') return { open: now.fill ?? key.fill ?? key.title }
    if (now.action) return { run: now.action }
  }
  if (key.action) return { run: key.action }
  return { open: key.fill ?? key.title }
}
