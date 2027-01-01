import { describe, expect, test } from 'bun:test'
import { BarMirror, cleanCalls, cleanThreads, type LiveSource } from '../src/main/barmirror'
import { cleanBarAction, runBarAction, type BarRunDeps } from '../src/main/barrun'
import {
  barProviders,
  barQueryProviders,
  callRows,
  contactBoost,
  emptyBarData,
  findBarRow,
  nameFit,
  readWho,
  replyRows,
  textRows,
  threadRows,
  type BarContact,
  type BarData,
  type BarEntry,
  type BarReplyable,
} from '../src/shared/bar'
import { emptyMemory, Palette } from '../src/shared/palette'
import type { Feature } from '../src/shared/protocol'
import { words } from '../src/shared/textmatch'

const NOW = Date.UTC(2026, 11, 13, 12)
const DAY = 24 * 60 * 60_000
const FULL: Feature[] = ['device', 'calls', 'contacts', 'sms', 'calllog', 'notifications']
/** What the Play build lists: no sms, no calllog. */
const PLAY: Feature[] = ['device', 'calls', 'contacts', 'notifications']

const CONTACTS: BarContact[] = [
  { id: '1', name: 'Anna Rao', numbers: ['+91 98450 22222', '098450 22222', '080 2222 3333'], starred: true },
  { id: '2', name: 'Mom', numbers: ['+91 98450 33333'], starred: false, times: 40, last: NOW - DAY },
  { id: '3', name: 'Momin Khan', numbers: ['+91 98450 44444'], starred: false },
  { id: '4', name: 'Ankit', numbers: ['+91 98450 55555'], starred: false },
  { id: '5', name: 'Sam Lee', numbers: ['+1 555 0100'], starred: false },
  { id: '6', name: 'Sam Howard', numbers: ['+1 555 0101'], starred: false },
]

const REPLIES: BarReplyable[] = [
  { key: 'k1', pkg: 'com.chat', appName: 'Chat', title: 'Aabha', senders: [], time: NOW - 1000 },
  { key: 'k2', pkg: 'com.chat', appName: 'Chat', title: 'Family', senders: ['Aabha', 'Dad'], time: NOW - 2000 },
  { key: 'k0', pkg: 'com.chat', appName: 'Chat', title: 'Aabha', senders: [], time: NOW - 9000 },
]

function data(over: Partial<BarData> = {}, features: Feature[] = FULL, connected = true): BarData {
  return {
    ...emptyBarData('darwin'),
    phone: { id: 'p1', name: 'Nord', connected, path: connected ? 'lan' : null, relayed: false, features, lastSeen: NOW, nextTry: null },
    contacts: CONTACTS,
    replies: REPLIES,
    ...over,
  }
}

function palette(d: BarData) {
  const p = new Palette(
    barProviders(() => d, () => NOW),
    barQueryProviders(() => d, () => NOW, { locale: 'en-US' }),
  )
  p.rebuild()
  return (text: string) => p.query(text, { memory: emptyMemory(), now: NOW, phoneHere: !!d.phone?.connected, limit: 30 }).map((r) => r.entry)
}

const titles = (rows: BarEntry[]) => rows.map((r) => r.title)

describe('"text <name> <words>"', () => {
  test('one person: one row with who, the number and the words, and Enter sends', () => {
    const rows = palette(data())('text ankit on my way')
    expect(rows[0].title).toBe('Text Ankit: on my way')
    expect(rows[0].detail).toBe('+91 98450 55555')
    expect(rows[0].data.run?.action).toEqual({ do: 'sms', address: '+91 98450 55555', body: 'on my way', name: 'Ankit' })
    expect(rows.filter((r) => r.id.startsWith('q:text'))).toHaveLength(1)
  })

  test('the words keep their own spacing and case', () => {
    const [row] = textRows(data(), 'Ankit  Running LATE, sorry!', NOW)
    expect(row.data.run?.action).toMatchObject({ body: 'Running LATE, sorry!' })
  })

  test('a name that fits two people never picks one: a quiet row first, then one row each', () => {
    const rows = palette(data())('text mom running late')
    expect(rows[0].data.local).toBe('quiet')
    expect(rows[0].data.run).toBeNull()
    expect(titles(rows.slice(1, 3))).toEqual(['Text Mom: running late', 'Text Momin Khan: running late'])
  })

  test('a whole name of two words settles it; the same number written twice is one row', () => {
    const rows = textRows(data(), 'anna rao see you at 6', NOW)
    expect(rows.map((r) => r.data.local ?? 'send')).toEqual(['send', 'send'])
    expect(rows.map((r) => r.detail)).toEqual(['+91 98450 22222', '080 2222 3333'])
    expect(rows[0].title).toBe('Text Anna Rao: see you at 6')
  })

  test('words that could be part of a name keep both readings, with the quiet row first', () => {
    const rows = textRows(data(), 'sam how are you', NOW)
    expect(rows[0].data.local).toBe('quiet')
    expect(titles(rows.slice(1))).toEqual(['Text Sam Howard: are you', 'Text Sam Lee: how are you', 'Text Sam Howard: how are you'])
  })

  test('a typo in a one-word name still finds it', () => {
    expect(textRows(data(), 'ankti hi', NOW)[0].title).toBe('Text Ankit: hi')
  })

  test('a number works without contacts', () => {
    const [row] = textRows(data({ contacts: [] }), '+919845012345 hi there', NOW)
    expect(row.data.run?.action).toEqual({ do: 'sms', address: '+919845012345', body: 'hi there', name: '+919845012345' })
  })

  test('no words yet: Enter types the name, for the words to follow', () => {
    const [row] = textRows(data(), 'ankit', NOW)
    expect(row.data.local).toBe('fill')
    expect(row.fill).toBe('text Ankit ')
  })

  test('nobody by that name: a quiet row that says so', () => {
    const rows = textRows(data(), 'zed hello', NOW)
    expect(rows).toHaveLength(1)
    expect(rows[0].data.local).toBe('quiet')
    expect(rows[0].title).toBe('No contact called zed')
  })

  test('none on the Play build or with texts off for this computer', () => {
    expect(palette(data({}, PLAY))('text ankit hi').some((r) => r.id.startsWith('q:text'))).toBe(false)
  })

  test('the typed words are never remembered as a pick', () => {
    for (const row of textRows(data(), 'ankit hi', NOW)) expect(row.id).toStartWith('q:')
  })

  test('top five text recipients keep boosted rank and phone order on ties', () => {
    const contacts: BarContact[] = Array.from({ length: 300 }, (_, i) => ({
      id: String(i), name: i % 11 === 0 ? `Zoe ${i}` : `Sam Friend ${i}`,
      numbers: [String(i + 100_000)], starred: i % 17 === 0, times: i % 8,
    }))
    const expected = contacts
      .filter((c) => c.name.startsWith('Sam'))
      .sort((a, b) => contactBoost(b, NOW) - contactBoost(a, NOW))
      .slice(0, 5)
      .map((c) => c.id)
    const rows = textRows(data({ contacts }), 'sam', NOW)
    expect(rows[0].data.local).toBe('quiet')
    expect(rows.slice(1).map((r) => r.id.split(':')[2])).toEqual(expected)
  })
})

describe('reading who from typed text', () => {
  const find = (names: string[]) => (terms: string[], typos: boolean) =>
    names.flatMap((n) => {
      const fit = nameFit(words(n), terms, typos)
      return fit ? [{ item: n, exact: fit.exact }] : []
    })

  test('longest name first, the rest is the words', () => {
    expect(readWho('sam lee hi', find(['Sam Lee', 'Sam Hill']))).toEqual([{ who: 'sam lee', body: 'hi', found: ['Sam Lee'] }])
  })

  test('a start that is only part of a name keeps the shorter readings', () => {
    expect(readWho('sam hi there', find(['Sam Lee', 'Sam Hill']))).toEqual([
      { who: 'sam hi', body: 'there', found: ['Sam Hill'] },
      { who: 'sam', body: 'hi there', found: ['Sam Lee', 'Sam Hill'] },
    ])
  })

  test('typos only for one word of 4 letters or more', () => {
    expect(nameFit(['ankit'], ['ankti'], true)).toEqual({ score: 0.5, exact: false })
    expect(nameFit(['ankit'], ['ankti'], false)).toBeNull()
    expect(nameFit(['sam'], ['sma'], true)).toBeNull()
  })
})

describe('"reply <name> <words>"', () => {
  test('the newest notification from that person that takes a reply', () => {
    const rows = palette(data())('reply dad on my way')
    expect(rows[0].title).toBe('Reply to Family: on my way')
    expect(rows[0].data.run?.action).toEqual({ do: 'reply', key: 'k2', text: 'on my way', to: 'Family' })
  })

  test('a name in two conversations: a quiet row first, then the newest of each', () => {
    const rows = replyRows(data(), 'aabha on my way', NOW)
    expect(rows[0].data.local).toBe('quiet')
    expect(rows.slice(1).map((r) => (r.data.run?.action as { key: string }).key)).toEqual(['k1', 'k2'])
  })

  test('nothing to reply to: a quiet row that says so', () => {
    expect(replyRows(data(), 'zed hi', NOW).map((r) => [r.title, r.data.local])).toEqual([['Nothing from zed to reply to', 'quiet']])
    expect(replyRows(data({ replies: [] }), 'aabha hi', NOW).map((r) => r.title)).toEqual(['No notifications to reply to right now'])
  })

  test('"reply to" reads the same', () => {
    expect(palette(data())('reply to dad ok')[0].title).toBe('Reply to Family: ok')
  })
})

describe('recent calls and text threads', () => {
  test('calls: the newest per number, private numbers left out', () => {
    const calls = cleanCalls([
      { callId: '1', number: '+91 98450 55555', name: 'Ankit', type: 'missed', time: NOW - 1000, duration: 0 },
      { callId: '2', number: '09845055555', type: 'in', time: NOW - 5000, duration: 60 },
      { callId: '3', number: '', type: 'in', time: NOW - 100, duration: 1, hidden: true },
      { callId: '4', number: '+1 555 0100', type: 'out', time: NOW - DAY, duration: 9 },
    ])
    expect(calls.map((c) => [c.number, c.type])).toEqual([
      ['+91 98450 55555', 'missed'],
      ['+1 555 0100', 'out'],
    ])
  })

  test('"calls" lists them, newest first; Enter calls back; the full build only', () => {
    const d = data({ calls: cleanCalls([{ callId: '1', number: '+91 98450 55555', name: 'Ankit', type: 'missed', time: NOW - 1000, duration: 0 }, { callId: '4', number: '+1 555 0100', type: 'out', time: NOW - 2000, duration: 9 }]) })
    const rows = palette(d)('calls').filter((r) => r.kind === 'call')
    expect(titles(rows)).toEqual(['Ankit', '+1 555 0100'])
    expect(rows[0].detail).toStartWith('Missed, ')
    expect(rows[0].data.run?.action).toEqual({ do: 'dial', number: '+91 98450 55555', name: 'Ankit' })
    expect(callRows(data({ calls: d.calls }, PLAY), NOW)).toEqual([])
  })

  test('threads are found by name and by their last words, and open in Messages', () => {
    const threads = cleanThreads([
      { threadId: '7', address: '+91 98450 22222', name: 'Anna Rao', snippet: 'dinner at 8?', time: NOW - 1000, unread: true },
      { threadId: 8, address: '+1 555 0100', snippet: 'ok', time: NOW, unread: false, group: true, names: ['Sam Lee', 'Mom'], addresses: ['+1 555 0100', '+91 98450 33333'] },
    ] as unknown[])
    expect(threads.map((t) => [t.threadId, t.name])).toEqual([
      ['8', 'Sam Lee, Mom'],
      ['7', 'Anna Rao'],
    ])
    const find = palette(data({ threads }))
    const dinner = find('dinner').find((r) => r.kind === 'text')
    expect(dinner?.title).toBe('Anna Rao')
    expect(dinner?.data.run?.action).toEqual({ do: 'thread', threadId: '7', address: '+91 98450 22222', name: 'Anna Rao' })
    expect(dinner?.fill).toBe('text Anna Rao ')
    expect(threadRows(data({ threads }, PLAY), NOW)).toEqual([])
  })

  test('a row is found again by id for its global key', () => {
    const d = data({ threads: cleanThreads([{ threadId: '7', address: '1', name: 'Anna Rao', snippet: '', time: NOW, unread: false }]) })
    expect(findBarRow(d, 'thread:7', NOW)?.title).toBe('Anna Rao')
    expect(findBarRow(d, 'thread:9', NOW)).toBeUndefined()
  })
})

describe('the store keeps calls, threads and replies', () => {
  const live = (over: Partial<LiveSource> = {}): LiveSource => ({
    id: 'p1',
    name: 'Nord',
    connected: true,
    path: 'lan',
    relayed: false,
    lastSeen: NOW,
    nextTry: null,
    features: FULL,
    device: null,
    deep: null,
    media: null,
    profile: null,
    otp: null,
    call: null,
    notifications: 1,
    replies: REPLIES.slice(0, 1),
    sync: {},
    ...over,
  })

  test('only a list from the newest call on; threads as they come', () => {
    const store = new BarMirror('darwin', {}, { live: () => live(), rates: () => null, send: () => {}, save: () => {}, now: () => NOW }, 5)
    const call = { callId: '1', number: '+91 98450 55555', type: 'in', time: NOW, duration: 1 }
    store.answer('p1', 'calllog.list', { before: NOW }, { calls: [call] })
    expect(store.data().calls).toEqual([])
    store.answer('p1', 'calllog.list', { limit: 200 }, { calls: [call] })
    expect(store.data().calls).toHaveLength(1)
    store.answer('p1', 'sms.threads', { limit: 60 }, { threads: [{ threadId: '1', address: '1', snippet: 'hi', time: NOW, unread: false }] })
    expect(store.data().threads).toHaveLength(1)
    expect(store.data().replies.map((r) => r.key)).toEqual(['k1'])
  })
})

describe('sending from the bar', () => {
  function fake(reply: { ok: true } | { ok: false; code: string; msg: string } = { ok: true }) {
    const calls: unknown[][] = []
    const deps = {
      phone: () => ({ id: 'p1', name: 'Nord', connected: true, features: FULL, notifications: [] }),
      request: async (t: string, params: unknown) => {
        calls.push([t, params])
        return reply.ok ? { ok: true, data: {} } : reply
      },
      showMain: (view: string, then: unknown) => void calls.push(['main', view, then]),
    } as unknown as BarRunDeps
    return { deps, calls }
  }

  test('only well formed texts, replies and threads pass', () => {
    expect(cleanBarAction({ do: 'sms', address: '+91 98450 55555', body: 'hi', name: 'Ankit', x: 1 })).toEqual({ do: 'sms', address: '+91 98450 55555', body: 'hi', name: 'Ankit' })
    expect(cleanBarAction({ do: 'sms', address: 'nobody', body: 'hi' })).toBeNull()
    expect(cleanBarAction({ do: 'sms', address: '123', body: '   ' })).toBeNull()
    expect(cleanBarAction({ do: 'reply', key: 'k1', text: 'ok', to: 'Aabha' })).toEqual({ do: 'reply', key: 'k1', text: 'ok', to: 'Aabha' })
    expect(cleanBarAction({ do: 'reply', key: '', text: 'ok', to: 'Aabha' })).toBeNull()
    expect(cleanBarAction({ do: 'thread', threadId: '7', address: '1' })).toEqual({ do: 'thread', threadId: '7', address: '1' })
  })

  test('one Enter sends the text, and the bar stays to say who it went to', async () => {
    const f = fake()
    expect(await runBarAction({ do: 'sms', address: '+91 98450 55555', body: 'on my way', name: 'Ankit' }, f.deps)).toEqual({ ok: true, stay: true, msg: 'Sent to Ankit' })
    expect(f.calls).toEqual([['sms.send', { address: '+91 98450 55555', body: 'on my way' }]])
  })

  test("the phone's error in plain words", async () => {
    const f = fake({ ok: false, code: 'denied', msg: 'Turned off for this computer in Settings > Computers on the phone' })
    const outcome = await runBarAction({ do: 'sms', address: '1', body: 'x', name: 'Ankit' }, f.deps)
    expect(outcome).toEqual({ ok: false, stay: true, msg: 'Turn on Text messages for this computer in CalmOS on the phone' })
  })

  test('a reply goes to that notification', async () => {
    const f = fake()
    expect(await runBarAction({ do: 'reply', key: 'k1', text: 'ok', to: 'Aabha' }, f.deps)).toEqual({ ok: true, stay: true, msg: 'Replied to Aabha' })
    expect(f.calls).toEqual([['notif.reply', { key: 'k1', text: 'ok' }]])
  })

  test('a thread opens in Messages, phone or not', async () => {
    const f = fake()
    await runBarAction({ do: 'thread', threadId: '7', address: '+1 555', name: 'Sam' }, f.deps)
    expect(f.calls).toEqual([['main', 'messages', { type: 'compose', address: '+1 555', threadId: '7', name: 'Sam' }]])
  })
})
