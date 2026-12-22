import type { Notif } from '../shared/protocol'
import type { RichNotif } from '../shared/richnotif'

/** One thing a notification said: a message of a conversation, a line of a bundled one, or the whole of a plain one. */
export interface Reading {
  title: string
  sender?: string
  text: string
  /** When it was sent, or posted. */
  time: number
  /** [time] is the message's own, so it stays the same when the app posts it again. */
  sent: boolean
  /** Written by the phone's owner. */
  me?: boolean
  /** Only says that a message was deleted ([isDeletedNote]). */
  note: boolean
  /** What makes it the same reading when it comes again; made into an id with the text as it is kept. */
  key: unknown[]
}

/** Categories whose bundled lines are messages, each kept on its own. */
const LINE_BY_LINE = new Set(['msg', 'email', 'social'])

/** Everything [notif] says, oldest first. */
export function readings(notif: Notif, now: number): Reading[] {
  const rich = notif as RichNotif
  const posted = num(notif.time) || now
  const messages = Array.isArray(notif.messages) ? notif.messages.filter((m) => m && (str(m.text) || str(m.sender))) : []
  if (messages.length) {
    const title = str((rich.conversation?.group && rich.conversation.title) || notif.title)
    const thread = str(rich.conversation?.id) || notif.key
    return messages.map((m) => {
      const text = str(m.text)
      const time = num(m.time) || posted
      const reading: Reading = { title, text, time, sent: !!num(m.time), note: isDeletedNote(text), key: ['message', thread] }
      if (str(m.sender)) reading.sender = str(m.sender)
      if ((m as { me?: boolean }).me) reading.me = true
      return reading
    })
  }
  const title = str(notif.title)
  const text = str(notif.text)
  const lines = Array.isArray(rich.lines) ? rich.lines.map(str).filter((line) => line.trim()) : []
  const plain = (line: string, key: unknown[]): Reading => ({ title, text: line, time: posted, sent: false, note: isDeletedNote(line), key })
  if (lines.length && LINE_BY_LINE.has(str(rich.category))) {
    // The same words twice are two messages: the second one's place among them tells it apart.
    const seen = new Map<string, number>()
    const out = lines.map((line) => {
      const nth = seen.get(line) ?? 0
      seen.set(line, nth + 1)
      return plain(line, ['line', notif.key, nth])
    })
    // Its own text is the newest line, or a count of them ("3 new messages"); anything else is kept too.
    if (text && !/\d/.test(text) && !lines.some((line) => line.includes(text))) out.push(plain(text, ['whole', notif.key]))
    return out
  }
  const whole = [text, ...lines.filter((line) => !text.includes(line))].filter(Boolean).join('\n')
  return title || whole ? [plain(whole, ['whole', notif.key])] : []
}

/**
 * What chat apps put in place of a message that was deleted, in the
 * languages most likely here. An app or language this does not know still
 * loses nothing: the message stays as it came, and the note is one more row.
 */
const DELETED_NOTES = [
  /^(?:this|the|a) (?:message|photo|video) (?:was|has been|is) (?:deleted|unsent|removed)(?: (?:by|for) .{1,60})?$/,
  /^(?:message|photo|video) (?:was )?(?:deleted|unsent|removed)$/,
  /^(?:you|.{1,60}) (?:deleted|unsent|removed) (?:this|a|the) (?:message|photo|video)$/,
  /^(?:यह|ये|इस) (?:मैसेज|मेसेज|संदेश|सन्देश)(?: को)? (?:डिलीट|हटा) (?:कर )?(?:दिया|किया|दी)(?: गया)?(?: (?:है|था))?$/,
  /^(?:se eliminó este mensaje|este mensaje fue eliminado|mensaje eliminado|eliminaste este mensaje)$/,
  /^(?:esta mensagem foi apagada|mensagem apagada|você apagou esta mensagem)$/,
  /^(?:ce message a été supprimé|message supprimé|vous avez supprimé ce message)$/,
  /^(?:diese nachricht wurde gelöscht|nachricht gelöscht|du hast diese nachricht gelöscht)$/,
  /^(?:questo messaggio è stato eliminato|messaggio eliminato|hai eliminato questo messaggio)$/,
  /^(?:pesan ini telah dihapus|pesan ini dihapus|anda telah menghapus pesan ini)$/,
  /^(?:данное сообщение удалено|это сообщение удалено|сообщение удалено|вы удалили данное сообщение)$/,
  /^(?:bu mesaj silindi|mesaj silindi)$/,
  /^(?:تم حذف هذه الرسالة|حُذفت هذه الرسالة)$/,
]

/** Whether [text] only says that a message was deleted: "🚫 This message was deleted", "Priya: This message was deleted". */
export function isDeletedNote(text: string): boolean {
  if (!text || text.length > 160) return false
  const bare = (s: string) =>
    s
      .replace(/^[^\p{L}\p{N}]+/u, '')
      .replace(/[^\p{L}\p{N}\p{M}]+$/u, '')
      .replace(/\s+/g, ' ')
      .toLowerCase()
  const whole = bare(text)
  const after = text.indexOf(': ')
  const said = after > 0 ? [whole, bare(text.slice(after + 2))] : [whole]
  return said.some((s) => DELETED_NOTES.some((note) => note.test(s)))
}

export const str = (value: unknown): string => (typeof value === 'string' ? value : '')
export const num = (value: unknown): number => (typeof value === 'number' && Number.isFinite(value) ? value : 0)
