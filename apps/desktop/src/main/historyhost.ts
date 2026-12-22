import type { Actions, Settings } from '../shared/bridge'
import { HISTORY_KEEP_DAYS, type HistoryQuery } from '../shared/history'
import type { LoggedNotif, Notif, RequestParams, RequestResult } from '../shared/protocol'
import { NotifHistory } from './history'

/** How often entries past the Keep for setting are dropped while CalmOS runs. */
const PRUNE_EVERY_MS = 6 * 60 * 60_000
/** Windows hear that the history changed at most this often. */
const TELL_EVERY_MS = 1000

export type HistoryActions = Pick<Actions, 'historySearch' | 'historyEntry' | 'historyStats' | 'historyClear' | 'historyForget'>

/** Asks a phone for more of its own log (`notif.history`). */
export type AskLog = (params: RequestParams<'notif.history'>) => Promise<RequestResult<'notif.history'>>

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
  const on = () => options.settings().notifHistory !== false
  /** Phones being asked for their log now; true when one said there is more meanwhile. */
  const taking = new Map<string, boolean>()

  const takeAll = async (phone: { id: string; name: string }, ask: AskLog) => {
    await history.load()
    for (;;) {
      if (!on()) {
        await ask({ off: true })
        return
      }
      const took = history.tookFrom(phone.id)
      const page = await ask(took ? { log: took.log, after: took.n } : {})
      if (typeof page.log !== 'string' || typeof page.last !== 'number' || !Array.isArray(page.items)) return
      // Turned off while it was on its way.
      if (!on()) continue
      // Nothing new. The asking itself told the phone that all before is kept here, so it can drop it.
      if (took?.log === page.log && page.last <= took.n) return
      if (!(await history.take(phone, page.log, page.items as LoggedNotif[], page.last))) return
    }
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
      if (!on()) return
      history.record(phone, notif)
    },
    /**
     * Takes what [phone] kept for this computer since it last asked: when it
     * connects, and when it says there is more. One round at a time for each.
     */
    async takeLog(phone: { id: string; name: string }, ask: AskLog) {
      if (taking.has(phone.id)) {
        taking.set(phone.id, true)
        return
      }
      do {
        taking.set(phone.id, false)
        // The connection went, or the phone has it off: asked again when it connects or says there is more.
        await takeAll(phone, ask).catch(() => taking.set(phone.id, false))
      } while (taking.get(phone.id))
      taking.delete(phone.id)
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
      async historyEntry(id, text) {
        return typeof id === 'string' ? history.entry(id, typeof text === 'string' ? text.slice(0, 200) : '') : null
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
