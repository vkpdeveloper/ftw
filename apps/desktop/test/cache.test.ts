import { describe, expect, test } from 'bun:test'
import type { RequestOutcome } from '../src/shared/bridge'
import type { RequestType } from '../src/shared/protocol'
import { FRESH_MS, MAX_CACHED_REQUESTS, RequestCache } from '../src/renderer/lib/cache'
import { share } from '../src/renderer/lib/share'

/** A phone whose answers arrive when the test says so. */
function setup() {
  let now = 1_000_000
  const asked: { t: RequestType; params: unknown; answer: (outcome: RequestOutcome<RequestType>) => void }[] = []
  const cache = new RequestCache(
    (t, params) => new Promise((answer) => asked.push({ t, params, answer })),
    () => now,
  )
  const settle = () => new Promise((resolve) => setTimeout(resolve, 0))
  const reply = async (data: object) => {
    asked.shift()!.answer({ ok: true, data } as RequestOutcome<RequestType>)
    await settle()
  }
  const fail = async (code: string, msg: string) => {
    asked.shift()!.answer({ ok: false, code, msg })
    await settle()
  }
  return { cache, asked, reply, fail, later: (ms: number) => (now += ms) }
}

const threads = (snippet: string) => ({ threads: [{ threadId: 't1', address: '1', snippet, time: 1, unread: false }] })

describe('request cache', () => {
  test('a second visit shows the last answer at once and refreshes behind it', async () => {
    const { cache, asked, reply, later } = setup()
    const key = cache.key('p1', 'sms.threads', { limit: 60 })
    cache.revalidate('p1', 'sms.threads', { limit: 60 })
    expect(cache.load(key).state).toBe('loading')
    await reply(threads('first'))

    // Back within a few seconds: no new request.
    cache.revalidate('p1', 'sms.threads', { limit: 60 })
    expect(asked.length).toBe(0)

    later(FRESH_MS + 1)
    cache.revalidate('p1', 'sms.threads', { limit: 60 })
    expect(asked.length).toBe(1)
    expect(cache.load(key)).toEqual({ state: 'ready', data: threads('first') })
    await reply(threads('second'))
    expect(cache.load(key)).toEqual({ state: 'ready', data: threads('second') })
  })

  test('an error shows, and the last good answer comes back while retrying', async () => {
    const { cache, reply, fail } = setup()
    const key = cache.key('p1', 'apps.list', {})
    cache.revalidate('p1', 'apps.list', {})
    await reply({ apps: [{ pkg: 'a', label: 'A' }] })
    cache.revalidate('p1', 'apps.list', {}, true)
    await fail('busy', 'Phone is busy')
    expect(cache.load(key)).toEqual({ state: 'error', code: 'busy', message: 'Phone is busy' })

    cache.revalidate('p1', 'apps.list', {}, true)
    expect(cache.load(key)).toEqual({ state: 'ready', data: { apps: [{ pkg: 'a', label: 'A' }] } })
  })

  test('a change during a request asks once more instead of keeping the older answer', async () => {
    const { cache, asked, reply } = setup()
    const key = cache.key('p1', 'sms.threads', { limit: 60 })
    cache.subscribe(key, () => {})
    cache.revalidate('p1', 'sms.threads', { limit: 60 })
    // A new text arrives while the list is on its way.
    cache.refresh('p1', ['sms.threads'], true)
    cache.refresh('p1', ['sms.threads'], true)
    expect(asked.length).toBe(1)
    await reply(threads('before the text'))
    expect(asked.length).toBe(1)
    await reply(threads('the text'))
    expect(cache.load(key)).toEqual({ state: 'ready', data: threads('the text') })
  })

  test('a local write is not undone by an answer asked for before it', async () => {
    const { cache, asked, reply } = setup()
    const params = { chatId: 'c1' }
    const key = cache.key('p1', 'chats.get', params)
    cache.revalidate('p1', 'chats.get', params)
    const turn = { messages: [{ role: 'user' as const, text: 'hi', time: 1 }] }
    cache.write('p1', 'chats.get', params, () => turn)
    await reply({ messages: [] })
    expect(cache.load(key)).toEqual({ state: 'ready', data: turn })
    expect(asked.length).toBe(1)
  })

  test('refresh fetches what is on screen and leaves the rest for its next visit', async () => {
    const { cache, asked, reply } = setup()
    const shown = cache.key('p1', 'files.list', { path: '/a' })
    cache.subscribe(shown, () => {})
    cache.revalidate('p1', 'files.list', { path: '/a' })
    cache.revalidate('p1', 'files.list', { path: '/b' })
    await reply({ path: '/a', entries: [] })
    await reply({ path: '/b', entries: [] })

    cache.refresh('p1', ['files.list'], true)
    expect(asked.map((a) => a.params)).toEqual([{ path: '/a' }])
    await reply({ path: '/a', entries: [] })
    // /b was marked out of date, so its next visit asks even inside the fresh window.
    cache.revalidate('p1', 'files.list', { path: '/b' })
    expect(asked.map((a) => a.params)).toEqual([{ path: '/b' }])
  })

  test('old unshown folder answers are bounded while the current folder stays cached', () => {
    const { cache } = setup()
    const shown = cache.key('p1', 'files.list', { path: '/current' })
    const unsubscribe = cache.subscribe(shown, () => {})
    cache.write('p1', 'files.list', { path: '/current' }, () => ({ path: '/current', entries: [] }))
    for (let i = 0; i < MAX_CACHED_REQUESTS * 2; i++) {
      cache.write('p1', 'files.list', { path: `/old/${i}` }, () => ({ path: `/old/${i}`, entries: [] }))
    }
    expect(cache.answers('p1', 'files.list')).toHaveLength(MAX_CACHED_REQUESTS)
    expect(cache.load(shown)).toEqual({ state: 'ready', data: { path: '/current', entries: [] } })
    expect(cache.load(cache.key('p1', 'files.list', { path: '/old/0' }))).toBe(cache.load('missing'))
    unsubscribe()
  })

  test('revisiting an old folder keeps its answer ahead of older unused ones', () => {
    const { cache } = setup()
    for (let i = 0; i < MAX_CACHED_REQUESTS; i++) {
      cache.write('p1', 'files.list', { path: `/old/${i}` }, () => ({ path: `/old/${i}`, entries: [] }))
    }
    cache.revalidate('p1', 'files.list', { path: '/old/0' })
    cache.write('p1', 'files.list', { path: '/new' }, () => ({ path: '/new', entries: [] }))
    expect(cache.load(cache.key('p1', 'files.list', { path: '/old/0' })).state).toBe('ready')
    expect(cache.load(cache.key('p1', 'files.list', { path: '/old/1' }))).toBe(cache.load('missing'))
  })

  test('a pending answer survives eviction, then settles without displacing the visible folder', async () => {
    const { cache, asked } = setup()
    const pending = cache.key('p1', 'files.list', { path: '/pending' })
    cache.revalidate('p1', 'files.list', { path: '/pending' })
    const shown = cache.key('p1', 'files.list', { path: '/current' })
    const unsubscribe = cache.subscribe(shown, () => {})
    cache.write('p1', 'files.list', { path: '/current' }, () => ({ path: '/current', entries: [] }))
    for (let i = 0; i < MAX_CACHED_REQUESTS * 2; i++) {
      cache.write('p1', 'files.list', { path: `/old/${i}` }, () => ({ path: `/old/${i}`, entries: [] }))
    }
    expect(cache.answers('p1', 'files.list')).toHaveLength(MAX_CACHED_REQUESTS)
    asked[0].answer({ ok: true, data: { path: '/pending', entries: [] } })
    await new Promise((resolve) => setTimeout(resolve, 0))
    expect(cache.load(pending)).toEqual({ state: 'ready', data: { path: '/pending', entries: [] } })
    expect(cache.load(shown).state).toBe('ready')
    unsubscribe()
  })

  test('each phone has its own answers, and an unpaired phone loses them', async () => {
    const { cache, reply } = setup()
    cache.revalidate('p1', 'chats.list', {})
    await reply({ chats: [{ id: 'c1', title: 'Mine', updated: 1 }] })
    expect(cache.load(cache.key('p2', 'chats.list', {})).state).toBe('loading')

    let told = 0
    cache.subscribe(cache.key('p1', 'chats.list', {}), () => told++)
    cache.retain(new Set(['p2']))
    expect(cache.load(cache.key('p1', 'chats.list', {})).state).toBe('loading')
    expect(told).toBe(1)
  })
})

describe('kept answers', () => {
  test('an answer from the last run shows at once and the phone is still asked', async () => {
    const { cache, asked, reply } = setup()
    const key = cache.key('p1', 'sms.threads', { limit: 60 })
    cache.seed([{ phoneId: 'p1', t: 'sms.threads', params: { limit: 60 }, data: threads('kept'), at: 1 }])
    expect(cache.load(key)).toEqual({ state: 'ready', data: threads('kept') })

    cache.revalidate('p1', 'sms.threads', { limit: 60 })
    expect(asked.length).toBe(1)
    await reply(threads('fresh'))
    expect(cache.load(key)).toEqual({ state: 'ready', data: threads('fresh') })
  })

  test('a kept answer never replaces one this run already has', async () => {
    const { cache, reply } = setup()
    const key = cache.key('p1', 'sms.threads', { limit: 60 })
    cache.revalidate('p1', 'sms.threads', { limit: 60 })
    await reply(threads('fresh'))
    cache.seed([{ phoneId: 'p1', t: 'sms.threads', params: { limit: 60 }, data: threads('kept'), at: 1 }])
    expect(cache.load(key)).toEqual({ state: 'ready', data: threads('fresh') })
  })
})

describe('share', () => {
  test('unchanged parts keep their identity, changed parts are new', () => {
    const prev = { phone: { device: { battery: 80 }, notifications: [{ key: 'a' }] }, transfers: [] as number[] }
    const next = { phone: { device: { battery: 79 }, notifications: [{ key: 'a' }] }, transfers: [] as number[] }
    const out = share(prev, next)
    expect(out).not.toBe(prev)
    expect(out.phone.device).toEqual({ battery: 79 })
    expect(out.phone.notifications).toBe(prev.phone.notifications)
    expect(out.transfers).toBe(prev.transfers)
  })

  test('an equal snapshot comes back as the old one', () => {
    const prev = { a: [1, 2], b: { c: null as string | null } }
    expect(share(prev, { a: [1, 2], b: { c: null } })).toBe(prev)
    expect(share(prev, { a: [1], b: { c: null } }).a).toEqual([1])
  })
})
