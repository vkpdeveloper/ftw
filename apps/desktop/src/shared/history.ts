// Notification history: every phone notification this computer received,
// kept on this computer only (main/history.ts) and searched in the main
// process (main/historyindex.ts). Types only, so the renderer can import it.

/** How long history is kept, in days; 0 keeps it forever. */
export const HISTORY_KEEP_DAYS = [0, 365, 90, 30] as const
export type HistoryKeepDays = (typeof HISTORY_KEEP_DAYS)[number]

/** What a new history keeps. */
export const HISTORY_DEFAULT_DAYS: HistoryKeepDays = 90

/**
 * The note shown once, on the first visit to History: how long it is kept,
 * as Settings has it now. "Kept on this computer for 90 days. Change in Settings."
 */
export function historyKeptNote(days: number): string {
  const span = days === 365 ? 'for 1 year' : days > 0 ? `for ${days} days` : 'until you clear it'
  return `Kept on this computer ${span}. Change in Settings.`
}

/** A stretch of a field that matched the search, as [start, end) in that field's text. */
export type HistoryMark = [start: number, end: number]

/** One notification, or one message of a conversation, as the history shows it. */
export interface HistoryItem {
  id: string
  phoneId: string
  phoneName: string
  pkg: string
  appName: string
  /** The notification's title, or the conversation's name. */
  title: string
  /** Who wrote it, for a message in a conversation. */
  sender?: string
  /** The text, cut around the first match when it is long. */
  text: string
  /** When the phone says it was posted or sent. */
  time: number
  /** When this computer first got it. */
  firstSeen: number
  /** A sign-in code in it was hidden before it was kept. */
  codeHidden?: boolean
  /** The app put a "This message was deleted" in its place later, or took it out of its notification. */
  gone?: 'deleted' | 'removed'
  /** The app's own small line beside the title, such as the mail account. */
  subText?: string
  /** [text] is only a part; `historyEntry` has all of it. */
  cut?: boolean
  /** Found only with a typo forgiven; these come after the rest. */
  close?: boolean
  marks?: { title?: HistoryMark[]; sender?: HistoryMark[]; text?: HistoryMark[]; appName?: HistoryMark[]; subText?: HistoryMark[] }
}

export interface HistoryQuery {
  text: string
  /** Only this app (its package). */
  pkg?: string
  /** Only this phone. */
  phoneId?: string
  offset?: number
  limit?: number
}

export interface HistoryPage {
  items: HistoryItem[]
  /** Everything that matched, for "Load more" and the count. */
  total: number
  /** How long the search took in the main process, in ms. */
  ms: number
}

export interface HistoryStats {
  count: number
  /** Bytes on disk. */
  bytes: number
  /** Apps in the history, most entries first, for the app filter. */
  apps: { pkg: string; appName: string; count: number }[]
  phones: { id: string; name: string }[]
  /** Still reading the history from disk after a start. */
  loading: boolean
}
