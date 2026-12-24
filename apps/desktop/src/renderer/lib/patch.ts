// Putting what the phone pushes into lists already on screen, so a new text or
// call does not mean asking the phone for the whole list again. Each returns
// null when it cannot be sure, and the caller then asks the phone.
import type { CallLogEntry, SmsMessage, SmsThread } from '../../shared/protocol'

/** The phone sends thread ids as numbers, though the types say string. */
export const sameThread = (a: unknown, b: unknown) => String(a) === String(b)

/** A stored message: one the phone has an id and a thread for. A text it could not find in its store yet has neither. */
function stored(message: SmsMessage): boolean {
  const thread = String(message.threadId ?? '')
  return typeof message.id === 'string' && message.id !== '' && thread !== '' && thread !== '0' && typeof message.time === 'number'
}

/** What the phone's thread list shows for a message: its words, else what it carries. */
export function snippetOf(message: SmsMessage): string {
  if (!message.mms) return (message.body ?? '').slice(0, 200)
  if (message.body?.trim()) return message.body.slice(0, 200)
  if (message.waiting) return 'Picture message'
  const mime = message.parts?.[0]?.mime ?? ''
  if (!mime) return 'Picture message'
  if (mime.startsWith('image/')) return 'Photo'
  if (mime.startsWith('video/')) return 'Video'
  if (mime.startsWith('audio/')) return 'Audio'
  if (mime.includes('vcard')) return 'Contact'
  return 'Attachment'
}

/** The thread list with [message] as its thread's newest, moved up to its place. */
export function threadsWith(threads: SmsThread[], message: SmsMessage): SmsThread[] | null {
  if (!stored(message)) return null
  const index = threads.findIndex((t) => sameThread(t.threadId, message.threadId))
  if (index < 0) return null
  const thread = threads[index]
  // Not newer than what the list has: already in it, or an MMS downloaded late.
  if (message.time <= thread.time) return null
  // The phone counts unread texts; the type says boolean.
  const count = thread.unread as unknown
  const unread = message.out ? thread.unread : ((typeof count === 'number' ? count + 1 : true) as SmsThread['unread'])
  const updated: SmsThread = { ...thread, snippet: snippetOf(message), time: message.time, unread }
  const rest = threads.filter((_, i) => i !== index)
  const at = rest.findIndex((t) => t.time <= message.time)
  rest.splice(at < 0 ? rest.length : at, 0, updated)
  return rest
}

/** One thread's newest messages with [message] in, newest first, at most [limit]. */
export function messagesWith(messages: SmsMessage[], message: SmsMessage, limit: number): SmsMessage[] | null {
  if (!stored(message)) return null
  if (messages.some((m) => m.id === message.id)) return messages
  const at = messages.findIndex((m) => m.time < message.time)
  const next = [...messages]
  next.splice(at < 0 ? next.length : at, 0, message)
  return next.slice(0, limit)
}

/** How many of the newest calls an update asks for again, to catch ones seen or deleted since. */
export const CALL_WINDOW = 20

/** The time an update asks `calllog.list` from: that of the [CALL_WINDOW]th newest call. Null with none to go by. */
export function callWindowStart(calls: CallLogEntry[]): number | null {
  if (!calls.length) return null
  const start = Math.min(...calls.slice(0, CALL_WINDOW).map((c) => c.time))
  return Number.isFinite(start) && start > 0 ? start : null
}

const byCallId = (calls: CallLogEntry[]) => new Map(calls.map((c) => [c.callId, JSON.stringify(c)]))

function dedupe(calls: CallLogEntry[]): CallLogEntry[] {
  const seen = new Set<string>()
  return calls.filter((c) => {
    if (seen.has(c.callId)) return false
    seen.add(c.callId)
    return true
  })
}

/**
 * The kept call list with the phone's answer to `calllog.list` from [after]
 * in place of its calls from then on. A phone that does not know `after` sends
 * its whole list, which then stands as is. Null when the answer cannot say what
 * changed (nothing in the window changed, so it was an older call; or the window
 * is empty or full), and the whole list should be asked for.
 */
export function mergeCalls(kept: CallLogEntry[], fresh: CallLogEntry[], after: number, limit: number): CallLogEntry[] | null {
  if (fresh.some((c) => c.time < after)) return dedupe([...fresh].sort((a, b) => b.time - a.time)).slice(0, limit)
  if (!fresh.length || fresh.length >= limit) return null
  const window = byCallId(kept.filter((c) => c.time >= after))
  const answer = byCallId(fresh)
  if (window.size === answer.size && [...answer].every(([id, json]) => window.get(id) === json)) return null
  const older = kept.filter((c) => c.time < after && !answer.has(c.callId))
  return dedupe([...fresh, ...older].sort((a, b) => b.time - a.time)).slice(0, limit)
}
