import { describe, expect, test } from 'bun:test'
import type { RequestOutcome } from '../src/shared/bridge'
import { imageFromUrl, imageUrl } from '../src/shared/items'
import type { CallLogEntry, RequestType, SmsMessage, SmsThread } from '../src/shared/protocol'
import { RequestCache } from '../src/renderer/lib/cache'
import { CALL_WINDOW, callWindowStart, mergeCalls, messagesWith, snippetOf, threadsWith } from '../src/renderer/lib/patch'

// The phone sends thread ids as numbers and unread as a count; the types say string and boolean.
const thread = (id: number, time: number, fields: Partial<SmsThread> = {}) =>
  ({ threadId: id, address: `+1 555 010${id}`, snippet: `old ${id}`, time, unread: 0, ...fields }) as unknown as SmsThread
const text = (fields: Omit<Partial<SmsMessage>, 'threadId'> & { threadId?: unknown }) =>
  ({ id: '900', threadId: 2, address: '+1 555 0102', body: 'hello', time: 500, out: false, ...fields }) as SmsMessage

describe('a new text in the thread list', () => {
  const list = [thread(1, 400), thread(2, 300, { unread: 1 as never }), thread(3, 200)]

  test('moves its thread to the top with the new words and one more unread', () => {
    const next = threadsWith(list, text({}))!
    expect(next.map((t) => t.threadId)).toEqual([2, 1, 3] as never)
    expect(next[0]).toMatchObject({ snippet: 'hello', time: 500, unread: 2 })
    expect(next[0].address).toBe(list[1].address)
    expect(list[0].threadId).toBe(1 as never)
  })

  test('lands in time order when it is not the newest of all', () => {
    const next = threadsWith(list, text({ threadId: 3, time: 350 }))!
    expect(next.map((t) => t.threadId)).toEqual([1, 3, 2] as never)
  })

  test('matches a thread id sent as a string or a number', () => {
    expect(threadsWith(list, text({ threadId: '2' }))?.[0].threadId).toBe(2 as never)
  })

  test('keeps a boolean unread a boolean', () => {
    const next = threadsWith([thread(2, 300, { unread: false })], text({}))!
    expect(next[0].unread).toBe(true)
  })

  test('gives up when the list needs the phone', () => {
    // A thread the list does not have yet: a new conversation.
    expect(threadsWith(list, text({ threadId: 9 }))).toBeNull()
    // Not stored yet on the phone, or from a phone that leaves the id out.
    expect(threadsWith(list, text({ id: '', threadId: 0 }))).toBeNull()
    expect(threadsWith(list, text({ id: undefined as never }))).toBeNull()
    // Already in the list, or older than what it shows.
    expect(threadsWith(list, text({ time: 300 }))).toBeNull()
  })
})

describe('a new text in an open conversation', () => {
  const messages = [text({ id: '3', time: 300 }), text({ id: '2', time: 200 }), text({ id: '1', time: 100 })]

  test('goes in newest first, within the page size', () => {
    const next = messagesWith(messages, text({ id: '4', time: 400 }), 3)!
    expect(next.map((m) => m.id)).toEqual(['4', '3', '2'])
  })

  test('inserts between messages and keeps existing messages ahead on a time tie', () => {
    expect(messagesWith(messages, text({ id: '4', time: 250 }), 3)?.map((m) => m.id)).toEqual(['3', '4', '2'])
    expect(messagesWith(messages, text({ id: '4', time: 200 }), 4)?.map((m) => m.id)).toEqual(['3', '2', '4', '1'])
    expect(messagesWith(messages, text({ id: '4', time: 50 }), 3)?.map((m) => m.id)).toEqual(['3', '2', '1'])
    expect(messages.map((m) => m.id)).toEqual(['3', '2', '1'])
  })

  test('is not added twice', () => {
    expect(messagesWith(messages, text({ id: '3', time: 300 }), 50)).toBe(messages)
  })

  test('needs a stored message', () => {
    expect(messagesWith(messages, text({ id: '' }), 50)).toBeNull()
  })
})

test('a picture text shows what it carries when it has no words', () => {
  expect(snippetOf(text({ body: 'x'.repeat(300) }))).toHaveLength(200)
  expect(snippetOf(text({ mms: true, body: '', parts: [{ partId: '1', mime: 'image/jpeg' }] }))).toBe('Photo')
  expect(snippetOf(text({ mms: true, body: ' ', parts: [{ partId: '1', mime: 'video/mp4' }] }))).toBe('Video')
  expect(snippetOf(text({ mms: true, body: '', parts: [{ partId: '1', mime: 'text/x-vcard' }] }))).toBe('Contact')
  expect(snippetOf(text({ mms: true, body: '', parts: [{ partId: '1', mime: 'application/pdf' }] }))).toBe('Attachment')
  expect(snippetOf(text({ mms: true, body: '', waiting: true }))).toBe('Picture message')
  expect(snippetOf(text({ mms: true, body: 'Look' }))).toBe('Look')
})

describe('call log updates', () => {
  const call = (id: number, time: number, fields: Partial<CallLogEntry> = {}): CallLogEntry => ({
    callId: String(id),
    number: '555',
    type: 'in',
    time,
    duration: 0,
    ...fields,
  })
  // Newest first, like the phone sends them: ids 30..1 at times 3000..100.
  const kept = Array.from({ length: 30 }, (_, i) => call(30 - i, (30 - i) * 100))
  const after = callWindowStart(kept)!

  test('ask for the newest few calls again', () => {
    expect(after).toBe(kept[CALL_WINDOW - 1].time)
    expect(callWindowStart(kept.slice(0, 3))).toBe(2800)
    expect(callWindowStart([])).toBeNull()
  })

  test('a new call joins the top and the rest stay', () => {
    const fresh = [call(31, 3100), ...kept.filter((c) => c.time >= after)]
    const merged = mergeCalls(kept, fresh, after, 200)!
    expect(merged).toHaveLength(31)
    expect(merged[0].callId).toBe('31')
    expect(merged.at(-1)?.callId).toBe('1')
  })

  test('a call seen or deleted in the window changes in place', () => {
    const window = kept.filter((c) => c.time >= after)
    const fresh = window.filter((c) => c.callId !== '29').map((c) => (c.callId === '30' ? { ...c, new: true } : c))
    const merged = mergeCalls(kept, fresh, after, 200)!
    expect(merged.find((c) => c.callId === '29')).toBeUndefined()
    expect(merged[0]).toMatchObject({ callId: '30', new: true })
    expect(merged).toHaveLength(29)
  })

  test('the list is kept to its size', () => {
    const fresh = [call(32, 3200), call(31, 3100), ...kept.filter((c) => c.time >= after)]
    expect(mergeCalls(kept, fresh, after, 30)!.map((c) => c.callId).slice(-2)).toEqual(['4', '3'])
  })

  test('nothing new in the window means an older call changed: ask for everything', () => {
    expect(mergeCalls(kept, kept.filter((c) => c.time >= after), after, 200)).toBeNull()
  })

  test('an empty or full window asks for everything', () => {
    expect(mergeCalls(kept, [], after, 200)).toBeNull()
    expect(mergeCalls(kept, kept.slice(0, 5).map((c, i) => ({ ...c, callId: `n${i}`, time: 5000 + i })), after, 5)).toBeNull()
  })

  test('a phone that ignores after sends its whole list, which stands, once per call', () => {
    const whole = [call(31, 3100), ...kept.filter((c) => c.callId !== '5'), call(31, 3100)]
    const merged = mergeCalls(kept, whole, after, 200)!
    expect(merged).toHaveLength(30)
    expect(merged.find((c) => c.callId === '5')).toBeUndefined()
    expect(merged.filter((c) => c.callId === '31')).toHaveLength(1)
  })
})

test('the cache lists its answers to one request type for a phone', async () => {
  const cache = new RequestCache(async () => ({ ok: true, data: { threads: [] } }) as RequestOutcome<RequestType>)
  cache.revalidate('p1', 'sms.threads', { limit: 60 })
  cache.revalidate('p2', 'sms.threads', { limit: 60 })
  await new Promise((resolve) => setTimeout(resolve, 0))
  const stop = cache.subscribe(cache.key('p1', 'sms.threads', { limit: 60 }), () => {})
  expect(cache.answers('p1', 'sms.threads')).toEqual([{ params: { limit: 60 }, data: { threads: [] }, shown: true }])
  stop()
  expect(cache.answers('p1', 'sms.threads')[0].shown).toBe(false)
  expect(cache.answers('p1', 'calllog.list')).toEqual([])
})

test('picture text thumbnails have image URLs of their own', () => {
  expect(imageFromUrl(imageUrl('mms', 'phone 1', '42'))).toEqual({ kind: 'mms', phoneId: 'phone 1', id: '42' })
})
