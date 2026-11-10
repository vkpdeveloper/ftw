import { useCallback, useEffect, useRef, useState, useSyncExternalStore } from 'react'
import type { CalmBridge, PushEvent, RequestOutcome, Snapshot } from '../../shared/bridge'
import type { Contact, Feature, RequestParams, RequestResult, RequestType } from '../../shared/protocol'

declare global {
  interface Window {
    calm: CalmBridge
  }
}

export const calm = window.calm

let current: Snapshot | null = null
const listeners = new Set<() => void>()
calm.onState((snapshot) => {
  current = snapshot
  for (const listener of listeners) listener()
})

export function useSnapshot(): Snapshot {
  const snap = useSyncExternalStore(
    (listener) => {
      listeners.add(listener)
      return () => listeners.delete(listener)
    },
    () => current,
  )
  if (!snap) throw new Error('no snapshot yet')
  return snap
}

export function usePush(listener: (event: PushEvent) => void) {
  const ref = useRef(listener)
  ref.current = listener
  useEffect(() => calm.onPush((event) => ref.current(event)), [])
}

export class RequestError extends Error {
  constructor(
    readonly code: string,
    message: string,
  ) {
    super(message)
  }
}

/** Sends a request to the phone. Throws RequestError with the phone's code. */
export async function request<K extends RequestType>(t: K, params: RequestParams<K>, tag?: string): Promise<RequestResult<K>> {
  const outcome = (await calm.invoke('request', t, params as never, tag)) as RequestOutcome<K>
  if (!outcome.ok) throw new RequestError(outcome.code, outcome.msg)
  return outcome.data
}

export type Load<T> = { state: 'loading' } | { state: 'ready'; data: T } | { state: 'error'; code: string; message: string }

/** Loads a request when the phone is connected, and again when [deps] change. */
export function useRequest<K extends RequestType>(
  t: K,
  params: RequestParams<K> | null,
  deps: unknown[] = [],
): [Load<RequestResult<K>>, () => void] {
  const connected = useSnapshot().phone?.connected ?? false
  const [load, setLoad] = useState<Load<RequestResult<K>>>({ state: 'loading' })
  const [tick, setTick] = useState(0)
  const key = JSON.stringify(params)
  useEffect(() => {
    if (!connected || params === null) return
    let alive = true
    request(t, params)
      .then((data) => alive && setLoad({ state: 'ready', data }))
      .catch((error: RequestError) => alive && setLoad({ state: 'error', code: error.code, message: error.message }))
    return () => {
      alive = false
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [t, key, connected, tick, ...deps])
  const reload = useCallback(() => setTick((n) => n + 1), [])
  return [load, reload]
}

export function useHasFeature(feature: Feature): boolean {
  const phone = useSnapshot().phone
  return !!phone?.connected && phone.features.includes(feature)
}

/** Phone contacts matching a name or number as the user types. null until there is something to search. */
export function useContactSearch(query: string, enabled = true): { contacts: Contact[] | null; denied: boolean } {
  const [contacts, setContacts] = useState<Contact[] | null>(null)
  const [denied, setDenied] = useState(false)
  useEffect(() => {
    const q = query.trim()
    if (!enabled || !q) {
      setContacts(null)
      return
    }
    let alive = true
    const timer = setTimeout(() => {
      request('contacts.search', { q })
        .then((r) => {
          if (!alive) return
          setContacts(r.contacts)
          setDenied(false)
        })
        .catch((e: unknown) => {
          if (!alive) return
          setContacts([])
          setDenied(e instanceof RequestError && e.code === 'denied')
        })
    }, 220)
    return () => {
      alive = false
      clearTimeout(timer)
    }
  }, [query, enabled])
  return { contacts, denied }
}

/** Data URL of a phone app's icon, cached for the session. */
const iconCache = new Map<string, Promise<string | null>>()
export function useAppIcon(pkg: string | undefined): string | null {
  const [src, setSrc] = useState<string | null>(null)
  useEffect(() => {
    if (!pkg) return
    let alive = true
    let job = iconCache.get(pkg)
    if (!job) {
      job = calm.invoke('appIcon', pkg)
      iconCache.set(pkg, job)
    }
    void job.then((data) => alive && setSrc(data ? `data:image/png;base64,${data}` : null))
    return () => {
      alive = false
    }
  }, [pkg])
  return src
}

export function timeAgo(time: number | null | undefined, now = Date.now()): string {
  if (!time) return 'Never'
  const minutes = Math.round((now - time) / 60_000)
  if (minutes < 1) return 'Just now'
  if (minutes < 60) return `${minutes} min ago`
  const hours = Math.round(minutes / 60)
  if (hours < 24) return `${hours} h ago`
  const days = Math.round(hours / 24)
  return days === 1 ? 'Yesterday' : `${days} days ago`
}

export function clock(time: number): string {
  const date = new Date(time)
  const today = new Date()
  const sameDay = date.toDateString() === today.toDateString()
  return sameDay
    ? date.toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' })
    : date.toLocaleDateString([], { day: 'numeric', month: 'short' })
}

export function useNow(intervalMs: number): number {
  const [now, setNow] = useState(Date.now())
  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), intervalMs)
    return () => clearInterval(timer)
  }, [intervalMs])
  return now
}
