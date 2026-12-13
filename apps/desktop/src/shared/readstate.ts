// Which text threads were read on the computer. Pure, for the renderer and tests.
//
// The phone's own count of unread texts is the truth, but only the default
// texting app can change it. So the computer keeps its own mark when a thread
// is read here: a thread stays read while no text has come in since. A newer
// text, or the phone saying the thread is read, ends the mark.

import type { SmsThread } from './protocol'

/** Thread id to the time of its newest text when it was read here. */
export type ReadMarks = Record<string, number>

/** Marks older than this are dropped, so the store stays small. */
export const READ_MARK_DAYS = 30

/** [threads] with the ones read here shown read, unless a text came in after. Same array when nothing changes. */
export function applyReads(threads: SmsThread[], marks: ReadMarks): SmsThread[] {
  let changed = false
  const next = threads.map((thread) => {
    if (!isUnread(thread)) return thread
    const mark = marks[thread.threadId]
    if (mark === undefined || thread.time > mark) return thread
    changed = true
    return { ...thread, unread: false }
  })
  return changed ? next : threads
}

/** [marks] with [thread] read as of its newest text. */
export function markRead(marks: ReadMarks, thread: Pick<SmsThread, 'threadId' | 'time'>): ReadMarks {
  if ((marks[thread.threadId] ?? -1) >= thread.time) return marks
  return { ...marks, [thread.threadId]: thread.time }
}

/**
 * [marks] without the ones that no longer matter: the phone shows the thread
 * read (it agrees now), a newer text came in, or the mark is old.
 * Threads not in [threads] keep their mark unless it is old.
 */
export function pruneReads(marks: ReadMarks, threads: SmsThread[], now: number): ReadMarks {
  const byId = new Map(threads.map((t) => [t.threadId, t]))
  const oldest = now - READ_MARK_DAYS * 86_400_000
  let changed = false
  const next: ReadMarks = {}
  for (const [id, time] of Object.entries(marks)) {
    const thread = byId.get(id)
    const done = time < oldest || (thread !== undefined && (!isUnread(thread) || thread.time > time))
    if (done) changed = true
    else next[id] = time
  }
  return changed ? next : marks
}

/** [threads] with [threadIds] read: the phone said they were read there. Same array when nothing changes. */
export function withThreadsRead(threads: SmsThread[], threadIds: readonly string[]): SmsThread[] {
  const ids = new Set(threadIds)
  let changed = false
  const next = threads.map((thread) => {
    if (!ids.has(thread.threadId) || !isUnread(thread)) return thread
    changed = true
    return { ...thread, unread: false }
  })
  return changed ? next : threads
}

/** The phone counts unread texts; the type says boolean. */
export function isUnread(thread: Pick<SmsThread, 'unread'>): boolean {
  const unread = thread.unread as unknown
  return typeof unread === 'number' ? unread > 0 : unread === true
}
