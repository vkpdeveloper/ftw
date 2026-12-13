// When the Notifications page was last open, so the dock's dot shows only
// what came after it (shared/notifseen.ts). Kept across restarts.

import { useSyncExternalStore } from 'react'
import type { Notif } from '../../shared/protocol'
import { readSeenMark, seenMark } from '../../shared/notifseen'

const KEY = 'calmos.notifSeenAt'
const listeners = new Set<() => void>()

function load(): number {
  try {
    return readSeenMark(localStorage.getItem(KEY))
  } catch {
    return 0
  }
}

let seenAt = load()

/** The Notifications page is open now, showing [items]. */
export function markNotifsSeen(items: readonly Notif[]) {
  const next = seenMark(items, Date.now())
  if (next <= seenAt) return
  seenAt = next
  try {
    localStorage.setItem(KEY, String(seenAt))
  } catch {
    // Storage full or off: the mark still holds until the app restarts.
  }
  for (const listener of listeners) listener()
}

export function useNotifsSeenAt(): number {
  return useSyncExternalStore(
    (listener) => {
      listeners.add(listener)
      return () => listeners.delete(listener)
    },
    () => seenAt,
  )
}
