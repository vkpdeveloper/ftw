// Stale-while-revalidate cache for phone requests. The main process keeps the
// list answers on disk (main/cache.ts) and seeds this cache with them at
// start, so screens open on the last copy while a fresh one loads.
import type { CachedAnswer, RequestOutcome } from '../../shared/bridge'
import type { RequestParams, RequestResult, RequestType } from '../../shared/protocol'

export type Load<T> = { state: 'loading' } | { state: 'ready'; data: T } | { state: 'error'; code: string; message: string }

type Fetcher = (t: RequestType, params: unknown) => Promise<RequestOutcome<RequestType>>

interface Entry {
  phoneId: string
  t: RequestType
  params: unknown
  data?: unknown
  error?: { code: string; message: string }
  load: Load<unknown>
  /** When the last answer arrived; 0 marks it out of date. */
  at: number
  inflight: boolean
  /** Fetch once more when the current one ends: something changed while it ran. */
  again: boolean
  /** Bumps on local writes, so an answer asked for before the write cannot undo it. */
  version: number
}

export const LOADING: Load<never> = { state: 'loading' }

/** Mount and focus refreshes skip answers younger than this; pushes and actions never do. */
export const FRESH_MS = 5_000
/** Only answers in use or still arriving may exceed this many renderer entries. */
export const MAX_CACHED_REQUESTS = 256

export class RequestCache {
  private entries = new Map<string, Entry>()
  private listeners = new Map<string, Set<() => void>>()

  constructor(
    private fetcher: Fetcher,
    private now: () => number = Date.now,
  ) {}

  key<K extends RequestType>(phoneId: string, t: K, params: RequestParams<K>): string {
    return `${phoneId}\n${t}\n${JSON.stringify(params)}`
  }

  load<K extends RequestType>(key: string): Load<RequestResult<K>> {
    return (this.entries.get(key)?.load ?? LOADING) as Load<RequestResult<K>>
  }

  subscribe(key: string, listener: () => void): () => void {
    let set = this.listeners.get(key)
    if (!set) this.listeners.set(key, (set = new Set()))
    set.add(listener)
    return () => {
      set.delete(listener)
      if (!set.size) {
        this.listeners.delete(key)
        this.trim()
      }
    }
  }

  /** Fetches unless an answer is on its way or still fresh; [force] fetches anyway. */
  revalidate<K extends RequestType>(phoneId: string, t: K, params: RequestParams<K>, force = false) {
    const key = this.key(phoneId, t, params)
    let entry = this.entries.get(key)
    if (!entry) {
      entry = { phoneId, t, params, load: LOADING, at: 0, inflight: false, again: false, version: 0 }
    } else this.entries.delete(key)
    this.entries.set(key, entry)
    if (entry.inflight) {
      if (force) entry.again = true
      return
    }
    if (!force && entry.at && this.now() - entry.at < FRESH_MS) return
    this.run(key, entry)
    this.trim()
  }

  /** Refreshes what is on screen for this phone, optionally only [types]. */
  refresh(phoneId: string, types?: RequestType[], force = false) {
    for (const [key, entry] of [...this.entries]) {
      if (entry.phoneId !== phoneId || (types && !types.includes(entry.t))) continue
      if (force) entry.at = 0
      if (this.listeners.has(key)) this.revalidate(phoneId, entry.t, entry.params as never, force)
    }
  }

  /** Puts data in place right away, for changes this computer just made. */
  write<K extends RequestType>(phoneId: string, t: K, params: RequestParams<K>, update: (prev: RequestResult<K> | undefined) => RequestResult<K>) {
    const key = this.key(phoneId, t, params)
    const entry = this.entries.get(key) ?? { phoneId, t, params, load: LOADING, at: 0, inflight: false, again: false, version: 0 }
    this.entries.delete(key)
    this.entries.set(key, entry)
    entry.version++
    this.settle(key, entry, update(entry.data as RequestResult<K> | undefined), undefined)
    this.trim()
  }

  /** This phone's answers to [t] as they stand, and whether a view shows each now. */
  answers<K extends RequestType>(phoneId: string, t: K): { params: RequestParams<K>; data: RequestResult<K> | undefined; shown: boolean }[] {
    const found: { params: RequestParams<K>; data: RequestResult<K> | undefined; shown: boolean }[] = []
    for (const [key, entry] of this.entries) {
      if (entry.phoneId !== phoneId || entry.t !== t) continue
      found.push({ params: entry.params as RequestParams<K>, data: entry.data as RequestResult<K> | undefined, shown: this.listeners.has(key) })
    }
    return found
  }

  /** Answers kept from an earlier run: shown right away, and out of date so the phone is asked again. */
  seed(answers: CachedAnswer[]) {
    for (const a of answers) {
      const key = this.key(a.phoneId, a.t, a.params as never)
      if (this.entries.has(key)) continue
      this.entries.set(key, { phoneId: a.phoneId, t: a.t, params: a.params, data: a.data, load: { state: 'ready', data: a.data }, at: 0, inflight: false, again: false, version: 0 })
      this.emit(key)
    }
    this.trim()
  }

  /** Drops everything from phones no longer paired. */
  retain(phoneIds: Set<string>) {
    for (const [key, entry] of this.entries) {
      if (phoneIds.has(entry.phoneId)) continue
      this.entries.delete(key)
      this.emit(key)
    }
  }

  private run(key: string, entry: Entry) {
    entry.inflight = true
    // A retry after an error shows the last good data while it runs.
    if (entry.error && entry.data !== undefined) {
      entry.error = undefined
      entry.load = { state: 'ready', data: entry.data }
      this.emit(key)
    }
    const version = entry.version
    this.fetcher(entry.t, entry.params)
      .catch((): RequestOutcome<RequestType> => ({ ok: false, code: 'failed', msg: 'The phone did not respond' }))
      .then((outcome) => {
        entry.inflight = false
        if (this.entries.get(key) !== entry) return
        if (entry.version !== version) entry.again = true
        else if (outcome.ok) this.settle(key, entry, outcome.data, undefined)
        else this.settle(key, entry, entry.data, { code: outcome.code, message: outcome.msg })
        if (entry.again) {
          entry.again = false
          this.run(key, entry)
        } else this.trim()
      })
  }

  private settle(key: string, entry: Entry, data: unknown, error: Entry['error']) {
    entry.data = data
    entry.error = error
    entry.at = this.now()
    entry.load = error ? { state: 'error', ...error } : { state: 'ready', data }
    this.emit(key)
  }

  private trim() {
    if (this.entries.size <= MAX_CACHED_REQUESTS) return
    for (const [key, entry] of this.entries) {
      if (this.entries.size <= MAX_CACHED_REQUESTS) break
      if (!entry.inflight && !this.listeners.has(key)) this.entries.delete(key)
    }
  }

  private emit(key: string) {
    for (const listener of this.listeners.get(key) ?? []) listener()
  }
}
