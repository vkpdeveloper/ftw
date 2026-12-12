import type { Actions, Settings } from '../shared/bridge'
import { HISTORY_KEEP_DAYS, type HistoryQuery } from '../shared/history'
import type { Notif } from '../shared/protocol'
import { NotifHistory } from './history'

/** How often entries past the Keep for setting are dropped while CalmOS runs. */
const PRUNE_EVERY_MS = 6 * 60 * 60_000
/** Windows hear that the history changed at most this often. */
const TELL_EVERY_MS = 1000

export type HistoryActions = Pick<Actions, 'historySearch' | 'historyStats' | 'historyClear' | 'historyForget'>

/**
 * The notification history in the main process: what reaches it from the
 * phones, the Settings it follows, and the actions windows call. Nothing in
 * it leaves this computer, usage stats included.
 */
export function startHistory(options: { dir: string; settings: () => Settings; changed: () => void }) {
  let told = 0
  let telling: ReturnType<typeof setTimeout> | null = null
  const tell = () => {
    if (telling) return
    telling = setTimeout(() => {
      telling = null
      told = Date.now()
      options.changed()
    }, Math.max(0, told + TELL_EVERY_MS - Date.now()))
  }
  const history = new NotifHistory({ dir: options.dir, onChange: tell })
  const keepDays = () => {
    const days = options.settings().notifHistoryDays
    return (HISTORY_KEEP_DAYS as readonly number[]).includes(days) ? days : 0
  }
  const prune = () => void history.prune(keepDays()).catch(() => {})

  return {
    /** Reads it from disk without holding up the app, then drops what is past Keep for. */
    start() {
      void history.load().then(prune, () => {})
      setInterval(prune, PRUNE_EVERY_MS).unref?.()
    },
    /** A notification from [phone], posted or listed on connect. */
    record(phone: { id: string; name: string }, notif: Notif) {
      if (options.settings().notifHistory === false) return
      history.record(phone, notif)
    },
    /** A code the phone found in an SMS; see historyprivacy.ts. */
    codeSeen(code: string) {
      history.codeSeen(code)
    },
    settingsChanged(patch: Partial<Settings>) {
      if (patch.notifHistoryDays !== undefined) prune()
    },
    /** On quit. */
    flush() {
      history.flush()
    },
    actions: {
      async historySearch(query) {
        return history.search(cleanQuery(query))
      },
      historyStats: () => history.stats(),
      historyClear: () => history.clear(),
      historyForget: (pkg) => history.forget(typeof pkg === 'string' ? pkg : ''),
    } satisfies HistoryActions,
  }
}

/** A search from a window, with only the fields and types it may have. */
function cleanQuery(raw: unknown): HistoryQuery {
  const q = (typeof raw === 'object' && raw !== null ? raw : {}) as Record<string, unknown>
  const text = typeof q.text === 'string' ? q.text.slice(0, 200) : ''
  const query: HistoryQuery = { text }
  if (typeof q.pkg === 'string' && q.pkg) query.pkg = q.pkg
  if (typeof q.phoneId === 'string' && q.phoneId) query.phoneId = q.phoneId
  if (typeof q.offset === 'number' && Number.isFinite(q.offset)) query.offset = q.offset
  if (typeof q.limit === 'number' && Number.isFinite(q.limit)) query.limit = q.limit
  return query
}
