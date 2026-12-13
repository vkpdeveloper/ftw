// Read state for texts, shared by Messages and the dock so they agree.
//
// Reading a conversation here marks it read on the computer at once (kept per
// phone, so it lasts across restarts) and, when the phone lists readSync, asks
// the phone to mark it read there too. Threads the phone says were read there
// show read here at once. See shared/readstate.ts.

import { useEffect, useMemo, useState, useSyncExternalStore } from 'react'
import type { RequestParams, SmsThread } from '../../shared/protocol'
import { applyReads, markRead, pruneReads, withThreadsRead, type ReadMarks } from '../../shared/readstate'
import { cache, calm, request, useRequest, useSnapshotPart, type Load } from './calm'

/** The thread list the dock, Messages and the warm-up in calm.ts ask for, so they share one answer. */
export const THREADS: RequestParams<'sms.threads'> = { limit: 60 }

const KEY = 'calmos.reads.'
const listeners = new Set<() => void>()
const stores = new Map<string, ReadMarks>()

function marksOf(phoneId: string): ReadMarks {
  let marks = stores.get(phoneId)
  if (!marks) {
    try {
      marks = JSON.parse(localStorage.getItem(KEY + phoneId) ?? '{}') as ReadMarks
    } catch {
      marks = {}
    }
    stores.set(phoneId, marks)
  }
  return marks
}

function save(phoneId: string, marks: ReadMarks) {
  if (marks === marksOf(phoneId)) return
  stores.set(phoneId, marks)
  try {
    if (Object.keys(marks).length) localStorage.setItem(KEY + phoneId, JSON.stringify(marks))
    else localStorage.removeItem(KEY + phoneId)
  } catch {
    // Storage full or off: the mark still holds until the app restarts.
  }
  listeners.forEach((listener) => listener())
}

function subscribe(listener: () => void) {
  listeners.add(listener)
  return () => {
    listeners.delete(listener)
  }
}

/** Phones that were already asked to mark a thread read, by thread and newest text, so a reopened conversation doesn't ask again. */
const asked = new Set<string>()

/** The thread was read on the computer: shown read everywhere here, and on the phone when it can. */
export function markThreadRead(phoneId: string, thread: Pick<SmsThread, 'threadId' | 'time' | 'unread'>, canSync: boolean) {
  save(phoneId, markRead(marksOf(phoneId), thread))
  const key = `${phoneId}:${thread.threadId}:${thread.time}`
  if (!canSync || asked.has(key)) return
  asked.add(key)
  // Best effort: an old phone, or one that can't reach its texting app, leaves it unread there.
  request('sms.read', { threadId: thread.threadId }).catch(() => asked.delete(key))
}

/** The phone read these threads: shown read here at once, then the list is asked for again. */
calm.onPush((event) => {
  if (event.type !== 'smsRead') return
  for (const answer of cache.answers(event.phoneId, 'sms.threads')) {
    if (!answer.data) continue
    const threads = withThreadsRead(answer.data.threads, event.threadIds)
    if (threads !== answer.data.threads) cache.write(event.phoneId, 'sms.threads', answer.params, () => ({ threads }))
  }
  cache.refresh(event.phoneId, ['sms.threads'], true)
})

/** The phone's text threads with what was read here applied. Same cache as useRequest('sms.threads'). */
export function useThreads(params: RequestParams<'sms.threads'> | null): [Load<{ threads: SmsThread[] }>, () => void] {
  const phoneId = useSnapshotPart((s) => s.phone?.id ?? null)
  const [load, reload] = useRequest('sms.threads', params)
  const marks = useSyncExternalStore(subscribe, () => (phoneId ? marksOf(phoneId) : EMPTY))
  const shown = useMemo<Load<{ threads: SmsThread[] }>>(() => {
    if (load.state !== 'ready') return load
    const threads = applyReads(load.data.threads, marks)
    return threads === load.data.threads ? load : { state: 'ready', data: { ...load.data, threads } }
  }, [load, marks])
  // Marks the phone now agrees with, or that a newer text ended, are dropped.
  useEffect(() => {
    if (phoneId && load.state === 'ready') save(phoneId, pruneReads(marksOf(phoneId), load.data.threads, Date.now()))
  }, [phoneId, load])
  return [shown, reload]
}

const EMPTY: ReadMarks = {}

/** True while this window is shown and focused, so a conversation counts as read only when it can be seen. */
export function useWindowActive(): boolean {
  const [active, setActive] = useState(isActive)
  useEffect(() => {
    const update = () => setActive(isActive())
    window.addEventListener('focus', update)
    window.addEventListener('blur', update)
    document.addEventListener('visibilitychange', update)
    return () => {
      window.removeEventListener('focus', update)
      window.removeEventListener('blur', update)
      document.removeEventListener('visibilitychange', update)
    }
  }, [])
  return active
}

const isActive = () => document.visibilityState === 'visible' && document.hasFocus()
