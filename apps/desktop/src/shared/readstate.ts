// Which text threads were read on the computer. Pure, for the renderer and tests.
//
// The phone's own count of unread texts is the truth, but only the default
// texting app can change it. So the computer keeps its own mark when a thread
// is read here: a thread stays read while no text has come in since. A newer
// text, or the phone saying the thread is read, ends the mark.

import type { SmsThread } from './protocol'

/**
 * A thread read here: [time] is its newest text then (a newer text ends the
 * mark), [at] is when it was read here (old marks are dropped by it).
 */
export type ReadMark = { time: number; at: number }

/** Thread id, as a string, to its mark. The phone sends thread ids as numbers or strings; both are keyed as strings. */
export type ReadMarks = Record<string, ReadMark>

/** Marks older than this are dropped, so the store stays small. */
export const READ_MARK_DAYS = 30

/** [threads] with the ones read here shown read, unless a text came in after. Same array when nothing changes. */
export function applyReads(threads: SmsThread[], marks: ReadMarks): SmsThread[] {
  let changed = false
  const next = threads.map((thread) => {
    if (!isUnread(thread)) return thread
    const mark = marks[String(thread.threadId)]
    if (mark === undefined || thread.time > mark.time) return thread
    changed = true
    return { ...thread, unread: false }
  })
  return changed ? next : threads
}

/** [marks] with [thread] read as of its newest text, read [now]. */
export function markRead(marks: ReadMarks, thread: Pick<SmsThread, 'threadId' | 'time'>, now: number): ReadMarks {
  const id = String(thread.threadId)
  if ((marks[id]?.time ?? -1) >= thread.time) return marks
  return { ...marks, [id]: { time: thread.time, at: now } }
}

/**
 * [marks] without the ones that no longer matter: the phone shows the thread
 * read (it agrees now), a newer text came in, or the mark was made long ago.
 * Threads not in [threads] keep their mark unless it is old.
 */
export function pruneReads(marks: ReadMarks, threads: SmsThread[], now: number): ReadMarks {
  const byId = new Map(threads.map((t) => [String(t.threadId), t]))
  const oldest = now - READ_MARK_DAYS * 86_400_000
  let changed = false
  const next: ReadMarks = {}
  for (const [id, mark] of Object.entries(marks)) {
    const thread = byId.get(id)
    const done = mark.at < oldest || (thread !== undefined && (!isUnread(thread) || thread.time > mark.time))
    if (done) changed = true
    else next[id] = mark
  }
  return changed ? next : marks
}

/** Marks as stored; anything else in storage (an older shape, a bad value) is left out. */
export function readMarksFrom(stored: unknown): ReadMarks {
  const marks: ReadMarks = {}
  if (!stored || typeof stored !== 'object') return marks
  for (const [id, mark] of Object.entries(stored as Record<string, unknown>)) {
    const { time, at } = (mark ?? {}) as Partial<ReadMark>
    if (typeof time === 'number' && typeof at === 'number') marks[id] = { time, at }
  }
  return marks
}

/** [threads] with [threadIds] read: the phone said they were read there. Same array when nothing changes. */
export function withThreadsRead(threads: SmsThread[], threadIds: readonly (string | number)[]): SmsThread[] {
  const ids = new Set(threadIds.map(String))
  let changed = false
  const next = threads.map((thread) => {
    if (!ids.has(String(thread.threadId)) || !isUnread(thread)) return thread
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
