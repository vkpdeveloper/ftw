import { useCallback, useEffect, useRef, useState, useSyncExternalStore } from 'react'
import type { CalmBridge, PushEvent, RequestOutcome, Snapshot } from '../../shared/bridge'
import type { Contact, Feature, RequestParams, RequestResult, RequestType, SmsMessage } from '../../shared/protocol'
import { imageUrl, type ImageKind } from '../../shared/items'
import { LOADING, RequestCache, type Load } from './cache'
import { callWindowStart, mergeCalls, messagesWith, sameThread, threadsWith } from './patch'
import { share } from './share'

export type { Load }

declare global {
  interface Window {
    calm: CalmBridge
  }
}

export const calm = window.calm

/** Phone answers by phone, request and params; see cache.ts. */
export const cache = new RequestCache((t, params) => calm.invoke('request', t, params as never))

/** Lists most views open with, fetched shortly after the phone connects. Params match the views. */
const WARM: { feature: Feature; warm: (phoneId: string) => void }[] = [
  { feature: 'apps', warm: (id) => cache.revalidate(id, 'apps.list', {}) },
  { feature: 'chats', warm: (id) => cache.revalidate(id, 'chats.list', {}) },
  { feature: 'sms', warm: (id) => cache.revalidate(id, 'sms.threads', { limit: 60 }) },
  { feature: 'photos', warm: (id) => cache.revalidate(id, 'photos.recent', { limit: 60 }) },
  { feature: 'phonefiles', warm: (id) => cache.revalidate(id, 'files.roots', {}) },
]
// After main's own burst of requests on connect.
const WARM_DELAY_MS = 1500

let current: Snapshot | null = null
const listeners = new Set<() => void>()
calm.onState((incoming) => {
  const snapshot = current ? share(current, incoming) : incoming
  if (snapshot === current) return
  const before = current?.phone
  current = snapshot
  cache.retain(new Set(snapshot.phones.map((p) => p.id)))
  const phone = snapshot.phone
  if (calm.windowKind === 'main' && phone?.connected && !(before?.id === phone.id && before.connected)) {
    setTimeout(() => {
      const now = current?.phone
      if (now?.id !== phone.id || !now.connected) return
      for (const item of WARM) if (now.features.includes(item.feature)) item.warm(now.id)
    }, WARM_DELAY_MS)
  }
  for (const listener of listeners) listener()
})

/** The phone the windows show now, for work that began a moment ago for one and must not end on another. */
export const phoneNow = () => current?.phone?.id ?? ''

/** Refreshes cached answers on screen, only while the phone that gave them is connected. */
function refreshShown(types?: RequestType[], force = false) {
  const phone = current?.phone
  if (phone?.connected) cache.refresh(phone.id, types, force)
}
window.addEventListener('focus', () => refreshShown())
document.addEventListener('visibilitychange', () => document.visibilityState === 'visible' && refreshShown())
calm.onPush((event) => {
  if (event.type === 'sms') onText(event.phoneId, event.message)
  if (event.type === 'calllog') callLogRun = callLogRun.then(onCallLog, onCallLog)
})

/** A new text goes into the thread list and its open conversation in place; what it cannot place is asked for again. */
function onText(phoneId: string | undefined, message: SmsMessage | undefined) {
  const phone = current?.phone
  if (!phone?.connected) return
  if (!message || phoneId !== phone.id || !placeText(phone.id, message)) refreshShown(['sms.threads', 'sms.messages'], true)
}

function placeText(phoneId: string, message: SmsMessage): boolean {
  const lists = cache.answers(phoneId, 'sms.threads').flatMap((a) => (a.data ? [{ params: a.params, data: a.data }] : []))
  const open = cache
    .answers(phoneId, 'sms.messages')
    .flatMap((a) => (a.data && !a.params.before && sameThread(a.params.threadId, message.threadId) ? [{ params: a.params, data: a.data }] : []))
  if (!lists.length) return false
  const threads = lists.map((a) => threadsWith(a.data.threads, message))
  const messages = open.map((a) => messagesWith(a.data.messages, message, a.params.limit ?? 50))
  if (threads.includes(null) || messages.includes(null)) return false
  lists.forEach((a, i) => cache.write(phoneId, 'sms.threads', a.params, () => ({ threads: threads[i]! })))
  open.forEach((a, i) => cache.write(phoneId, 'sms.messages', a.params, () => ({ messages: messages[i]! })))
  return true
}

let callLogRun: Promise<void> = Promise.resolve()

/**
 * The call log changed: asks the phone only for its newest calls and merges
 * them into the list on screen. Falls back to the whole list when that can't
 * say what changed, or nothing shows one.
 */
async function onCallLog() {
  const phone = current?.phone
  if (!phone?.connected) return
  const shown = cache.answers(phone.id, 'calllog.list').find((a) => a.shown && a.data && !a.params.before && !a.params.after)
  const after = shown?.data ? callWindowStart(shown.data.calls) : null
  if (!shown || after === null) return refreshShown(['calllog.list'], true)
  const limit = shown.params.limit ?? 100
  try {
    const fresh = await request('calllog.list', { after, limit })
    const now = cache.load<'calllog.list'>(cache.key(phone.id, 'calllog.list', shown.params))
    const merged = now.state === 'ready' ? mergeCalls(now.data.calls, fresh.calls, after, limit) : null
    if (!merged) return refreshShown(['calllog.list'], true)
    cache.write(phone.id, 'calllog.list', shown.params, () => ({ calls: merged }))
  } catch {
    refreshShown(['calllog.list'], true)
  }
}

/**
 * The whole snapshot: renders again on every change, transfer progress
 * included, many times a second. Prefer useSnapshotPart.
 */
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

/**
 * One part of the snapshot, for a component that should not render again when
 * the rest changes. [select] returns a primitive or a part of the snapshot as
 * is: unchanged parts keep their identity (see share.ts).
 */
export function useSnapshotPart<T>(select: (snap: Snapshot) => T): T {
  return useSyncExternalStore(subscribeSnapshot, () => {
    if (!current) throw new Error('no snapshot yet')
    return select(current)
  })
}

function subscribeSnapshot(listener: () => void) {
  listeners.add(listener)
  return () => {
    listeners.delete(listener)
  }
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

/**
 * A phone request's answer, cached per phone. Shows the last answer right
 * away and fetches a fresh one when the view mounts, the phone reconnects or
 * the window comes back. [reload] fetches again even if the answer is fresh.
 */
export function useRequest<K extends RequestType>(t: K, params: RequestParams<K> | null): [Load<RequestResult<K>>, () => void] {
  const phoneId = useSnapshotPart((s) => s.phone?.id ?? null)
  const connected = useSnapshotPart((s) => s.phone?.connected ?? false)
  const key = phoneId && params !== null ? cache.key(phoneId, t, params) : null
  const paramsRef = useRef(params)
  paramsRef.current = params
  const subscribe = useCallback((listener: () => void) => (key ? cache.subscribe(key, listener) : () => {}), [key])
  const load = useSyncExternalStore(subscribe, () => (key ? cache.load<K>(key) : LOADING))
  const ask = useCallback(
    (force: boolean) => {
      const asked = paramsRef.current
      if (phoneId && asked !== null && current?.phone?.id === phoneId && current.phone.connected) cache.revalidate(phoneId, t, asked, force)
    },
    [phoneId, t],
  )
  useEffect(() => {
    if (connected && key) ask(false)
  }, [key, connected, ask])
  const reload = useCallback(() => ask(true), [ask])
  return [load, reload]
}

export function useHasFeature(feature: Feature): boolean {
  return useSnapshotPart((s) => !!s.phone?.connected && s.phone.features.includes(feature))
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

/** A thumbnail or icon of the focused phone; see shared/items.ts. Null with no phone. */
export function useImageUrl(kind: ImageKind, id: string | undefined): string | null {
  const phoneId = useSnapshotPart((s) => s.phone?.id)
  return phoneId && id ? imageUrl(kind, phoneId, id) : null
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

export function useNow(intervalMs: number | null): number {
  const [now, setNow] = useState(Date.now())
  useEffect(() => {
    if (intervalMs === null) return
    // Nothing is redrawn while the window is out of sight; it catches up when it shows again.
    let timer: ReturnType<typeof setInterval> | null = null
    const run = () => {
      if (timer) clearInterval(timer)
      timer = null
      if (document.visibilityState === 'hidden') return
      setNow(Date.now())
      timer = setInterval(() => setNow(Date.now()), intervalMs)
    }
    run()
    document.addEventListener('visibilitychange', run)
    return () => {
      if (timer) clearInterval(timer)
      document.removeEventListener('visibilitychange', run)
    }
  }, [intervalMs])
  return now
}
