import { afterAll, describe, expect, test } from 'bun:test'
import { appendFileSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { NotifHistory } from '../src/main/history'
import { boundedDistance, HistoryIndex, markText, snippet, type StoredEntry } from '../src/main/historyindex'
import { startHistory } from '../src/main/historyhost'
import { CODE_MASK, hideCodes, RecentCodes } from '../src/main/historyprivacy'
import type { Settings } from '../src/shared/bridge'
import type { Notif } from '../src/shared/protocol'
import { syntheticHistory } from './historyfixture'

const made: string[] = []
afterAll(() => made.forEach((dir) => rmSync(dir, { recursive: true, force: true })))

const DAY = 24 * 60 * 60_000
const phone = { id: 'p1', name: 'Pixel' }

function setup() {
  const dir = mkdtempSync(join(tmpdir(), 'calmos-history-'))
  made.push(dir)
  let now = Date.parse('2026-06-01T10:00:00Z')
  const clock = { now: () => now, advance: (ms: number) => (now += ms) }
  const open = () => {
    const history = new NotifHistory({ dir, delayMs: 5, now: clock.now })
    history.loadSync()
    return history
  }
  return { dir, clock, open, history: open() }
}

function notif(fields: Partial<Notif> & { key: string }): Notif {
  return { pkg: 'com.example.chat', appName: 'Chat', title: 'Priya', text: 'hello', time: 1_000, canReply: false, actions: [], silent: false, ...fields }
}

const texts = (history: NotifHistory, query = '') => history.search({ text: query, limit: 200 }).items.map((i) => i.text)

describe('what is kept', () => {
  test('a re-post that reads the same is kept once, even after a restart; new text is a new entry', async () => {
    const { history, open } = setup()
    history.record(phone, notif({ key: 'a', text: 'Your order is packed' }))
    history.record(phone, notif({ key: 'a', text: 'Your order is packed', time: 5_000 }))
    expect(history.count).toBe(1)
    history.record(phone, notif({ key: 'a', text: 'Your order is on the way' }))
    expect(history.count).toBe(2)
    await history.save()
    const again = open()
    again.record(phone, notif({ key: 'a', text: 'Your order is packed' }))
    expect(again.count).toBe(2)
  })

  test('the same text from another phone or under another key is its own entry', () => {
    const { history } = setup()
    history.record(phone, notif({ key: 'a', text: 'Lunch?' }))
    history.record({ id: 'p2', name: 'Work' }, notif({ key: 'a', text: 'Lunch?' }))
    history.record(phone, notif({ key: 'b', text: 'Lunch?' }))
    expect(history.count).toBe(3)
  })

  test('a conversation keeps every message once, as it grows', () => {
    const { history } = setup()
    const m1 = { sender: 'Priya', text: 'Dinner tonight?', time: 100 }
    const m2 = { sender: 'Priya', text: 'At eight', time: 200 }
    const m3 = { sender: 'Rahul', text: 'Count me in', time: 300 }
    history.record(phone, notif({ key: 'c', title: 'Friends', messages: [m1, m2] }))
    history.record(phone, notif({ key: 'c', title: 'Friends', messages: [m1, m2, m3] }))
    const items = history.search({ text: '' }).items
    expect(items.map((i) => i.text)).toEqual(['Count me in', 'At eight', 'Dinner tonight?'])
    expect(items[0].sender).toBe('Rahul')
    expect(items[0].title).toBe('Friends')
    expect(items[0].time).toBe(300)
  })

  test('a notification with neither title nor text is not kept', () => {
    const { history } = setup()
    history.record(phone, notif({ key: 'x', title: '', text: '' }))
    expect(history.count).toBe(0)
  })

  test('entries stay after the phone takes the notification away', () => {
    const { history } = setup()
    history.record(phone, notif({ key: 'gone', text: 'Deleted for everyone later' }))
    // Nothing removes entries but clearing, Keep for and deleting an app's history.
    expect(texts(history, 'deleted')).toEqual(['Deleted for everyone later'])
  })
})

describe('on disk', () => {
  test('what was kept reads back the same after a restart', async () => {
    const { history, open } = setup()
    history.record(phone, notif({ key: 'a', text: 'One' }))
    history.record(phone, notif({ key: 'b', text: 'Two', messages: [{ sender: 'Sam', text: 'Two', time: 9 }] }))
    await history.save()
    const before = history.search({ text: '' }).items
    expect(open().search({ text: '' }).items).toEqual(before)
  })

  test('a last line cut short by a crash is skipped, the rest reads', async () => {
    const { history, dir, open } = setup()
    history.record(phone, notif({ key: 'a', text: 'Kept one' }))
    history.record(phone, notif({ key: 'b', text: 'Kept two' }))
    await history.save()
    appendFileSync(join(dir, 'log.jsonl'), '{"id":"zz","p":"p1","pn":"Pix')
    const again = open()
    expect(texts(again).sort()).toEqual(['Kept one', 'Kept two'])
    // New lines after the torn one still read on the next start.
    again.record(phone, notif({ key: 'c', text: 'After the crash' }))
    await again.save()
    expect(texts(open()).sort()).toEqual(['After the crash', 'Kept one', 'Kept two'])
  })

  test('a quit flush writes what waits at once', () => {
    const { history, open } = setup()
    history.record(phone, notif({ key: 'a', text: 'Right before quitting' }))
    history.flush()
    expect(texts(open())).toEqual(['Right before quitting'])
  })

  test('compaction folds the log into the base and reads the same', async () => {
    const { history, dir, open } = setup()
    for (let i = 0; i < 20; i++) history.record(phone, notif({ key: `k${i}`, text: `Message ${i}` }))
    await history.save()
    await history.compact()
    expect(readFileSync(join(dir, 'log.jsonl'), 'utf8')).toBe('')
    expect(readFileSync(join(dir, 'base.jsonl'), 'utf8').trim().split('\n')).toHaveLength(20)
    expect(open().count).toBe(20)
    expect(readdirSync(dir).filter((name) => name.endsWith('.tmp'))).toEqual([])
  })

  test('a crash between the new base and the new log loses nothing and adds nothing', async () => {
    const { history, dir, open } = setup()
    history.record(phone, notif({ key: 'a', text: 'Before' }))
    await history.save()
    history.record(phone, notif({ key: 'b', text: 'Cleared away' }))
    await history.clear()
    history.record(phone, notif({ key: 'c', text: 'After' }))
    await history.save()
    const log = readFileSync(join(dir, 'log.jsonl'), 'utf8')
    await history.compact()
    // The old log is back, as if the crash came before it was started over.
    writeFileSync(join(dir, 'log.jsonl'), log)
    expect(texts(open())).toEqual(['After'])
  })

  test('a temp file left by a crash is ignored and removed', async () => {
    const { history, dir } = setup()
    history.record(phone, notif({ key: 'a', text: 'Real' }))
    await history.save()
    writeFileSync(join(dir, 'base.jsonl.tmp'), '{"broken')
    const again = new NotifHistory({ dir })
    await again.load()
    expect(texts(again)).toEqual(['Real'])
    expect(readdirSync(dir)).not.toContain('base.jsonl.tmp')
  })
})

describe('deleting', () => {
  test('Keep for drops what came in before it, on disk too', async () => {
    const { history, clock, open } = setup()
    history.record(phone, notif({ key: 'old', text: 'Two months ago' }))
    clock.advance(60 * DAY)
    history.record(phone, notif({ key: 'new', text: 'This week' }))
    await history.prune(30)
    expect(texts(history)).toEqual(['This week'])
    expect(texts(open())).toEqual(['This week'])
    // Forever keeps everything.
    await history.prune(0)
    expect(history.count).toBe(1)
  })

  test('Clear history empties it, in memory and on disk', async () => {
    const { history, dir, open } = setup()
    for (let i = 0; i < 5; i++) history.record(phone, notif({ key: `k${i}`, text: `Secret ${i}` }))
    await history.save()
    await history.clear()
    expect(history.count).toBe(0)
    expect(texts(history, 'secret')).toEqual([])
    expect(open().count).toBe(0)
    expect(readFileSync(join(dir, 'base.jsonl'), 'utf8')).toBe('')
    // It fills again from the next notification.
    history.record(phone, notif({ key: 'k0', text: 'Secret 0' }))
    expect(history.count).toBe(1)
  })

  test("one app's history can be deleted, the others stay", async () => {
    const { history, open } = setup()
    history.record(phone, notif({ key: 'a', pkg: 'com.example.bank', appName: 'Bank', text: 'Salary credited' }))
    history.record(phone, notif({ key: 'b', text: 'See you soon' }))
    await history.forget('com.example.bank')
    expect(texts(history)).toEqual(['See you soon'])
    expect(texts(open())).toEqual(['See you soon'])
    expect((await history.stats()).apps.map((a) => a.pkg)).toEqual(['com.example.chat'])
  })

  test('stats count entries, apps and bytes', async () => {
    const { history } = setup()
    history.record(phone, notif({ key: 'a', text: 'One' }))
    history.record(phone, notif({ key: 'b', text: 'Two' }))
    history.record(phone, notif({ key: 'c', pkg: 'com.example.mail', appName: 'Mail', text: 'Three' }))
    await history.save()
    const stats = await history.stats()
    expect(stats.count).toBe(3)
    expect(stats.bytes).toBeGreaterThan(100)
    expect(stats.apps).toEqual([
      { pkg: 'com.example.chat', appName: 'Chat', count: 2 },
      { pkg: 'com.example.mail', appName: 'Mail', count: 1 },
    ])
    expect(stats.phones).toEqual([{ id: 'p1', name: 'Pixel' }])
  })
})

function entry(id: string, fields: Partial<StoredEntry>): StoredEntry {
  return { id, p: 'p1', pn: 'Pixel', pkg: 'com.example.chat', app: 'Chat', ti: '', tx: '', t: 0, f: 0, ...fields }
}

describe('search treats both Wi-Fi spellings the same', () => {
  const index = new HistoryIndex()
  index.rebuild([
    entry('plain', { tx: 'Connected to Wi-Fi at home', t: 1 }),
    entry('nonbreaking', { tx: 'Wi\u2011Fi is off', t: 2 }),
  ])
  const ids = (text: string) => index.search({ text }).items.map((i) => i.id).sort()

  test('a search with either hyphen finds both', () => {
    expect(ids('Wi-Fi')).toEqual(['nonbreaking', 'plain'])
    expect(ids('wi\u2011fi')).toEqual(['nonbreaking', 'plain'])
  })
})

describe('search', () => {
  const index = new HistoryIndex()
  index.rebuild([
    entry('exact-old', { tx: 'dinner at eight', t: 1 }),
    entry('exact-new', { tx: 'dinner is ready', t: 5 }),
    entry('prefix', { tx: 'dinnerware on sale', t: 9 }),
    entry('typo', { tx: 'diner by the road', t: 10 }),
    entry('head', { ti: 'Dinner club', tx: 'see you', t: 2 }),
    entry('mail', { pkg: 'com.example.mail', app: 'Mail', tx: 'dinner invoice attached', t: 3 }),
    entry('other-phone', { p: 'p2', pn: 'Work', tx: 'team dinner friday', t: 4 }),
    entry('accents', { tx: 'Café crème at noon', t: 6 }),
  ])
  const ids = (text: string, extra: object = {}) => index.search({ text, ...extra }).items.map((i) => i.id)

  test('exact and prefix matches come first, newest first, then close matches with a typo', () => {
    const page = index.search({ text: 'dinner' })
    expect(page.items.map((i) => i.id)).toEqual(['prefix', 'exact-new', 'other-phone', 'mail', 'head', 'exact-old', 'typo'])
    expect(page.items.map((i) => !!i.close)).toEqual([false, false, false, false, false, false, true])
    // With two words, both must match without a typo to come first ("road" is close to "ready").
    expect(index.search({ text: 'diner road' }).items.map((i) => [i.id, !!i.close])).toEqual([
      ['typo', false],
      ['exact-new', true],
    ])
    expect(index.search({ text: 'dinner eigth' }).items.map((i) => [i.id, !!i.close])).toEqual([['exact-old', true]])
  })

  test('one typo finds the word, a swap of two letters too', () => {
    expect(ids('dinnr')).toContain('exact-new')
    expect(ids('dinenr')).toContain('exact-new')
    expect(ids('idnner')).toContain('exact-new')
  })

  test('a word typed partway finds it, also with a typo in it', () => {
    expect(ids('dinn')).toContain('exact-new')
    expect(ids('dinnre')).toContain('prefix')
  })

  test('every word must match', () => {
    expect(ids('dinner friday')).toEqual(['other-phone'])
    expect(ids('dinner nothinglikethis')).toEqual([])
  })

  test('filters by app and by phone', () => {
    expect(ids('dinner', { pkg: 'com.example.mail' })).toEqual(['mail'])
    expect(ids('dinner', { phoneId: 'p2' })).toEqual(['other-phone'])
    expect(ids('dinner', { pkg: 'com.example.none' })).toEqual([])
  })

  test('accents and case do not matter', () => {
    expect(ids('cafe creme')).toEqual(['accents'])
    expect(ids('CAFÉ')).toEqual(['accents'])
  })

  test('the matched part is marked where it shows', () => {
    const page = index.search({ text: 'dinn' })
    const item = page.items.find((i) => i.id === 'exact-new')!
    expect(item.marks?.text).toEqual([[0, 4]])
    const head = page.items.find((i) => i.id === 'head')!
    expect(head.marks?.title).toEqual([[0, 4]])
    const accent = index.search({ text: 'creme' }).items[0]
    expect(accent.text.slice(...accent.marks!.text![0])).toBe('crème')
  })

  test('pages, with the total', () => {
    const first = index.search({ text: 'dinner', limit: 2 })
    const second = index.search({ text: 'dinner', limit: 2, offset: 2 })
    expect(first.total).toBe(second.total)
    expect(first.items.map((i) => i.id)).toEqual(ids('dinner').slice(0, 2))
    expect(second.items.map((i) => i.id)).toEqual(ids('dinner').slice(2, 4))
  })

  test('an empty search lists everything newest first', () => {
    expect(ids('')).toEqual(['typo', 'prefix', 'accents', 'exact-new', 'other-phone', 'mail', 'head', 'exact-old'])
  })

  test('a dropped entry no longer shows', () => {
    const small = new HistoryIndex()
    small.rebuild([entry('a', { tx: 'apple pie', t: 1 }), entry('b', { tx: 'apple tart', t: 2 })])
    small.remove(0)
    expect(small.search({ text: 'apple' }).items.map((i) => i.id)).toEqual(['b'])
    expect(small.size).toBe(1)
  })

  test('distance counts a swap as one typo and finds the best prefix', () => {
    expect(boundedDistance('recieve', 'receive', 1).whole).toBe(1)
    expect(boundedDistance('restuar', 'restaurant', 2).prefix).toBe(1)
    expect(boundedDistance('abcdef', 'uvwxyz', 1).whole).toBe(2)
  })

  test('a long text is cut around its first match', () => {
    const text = `${'word '.repeat(200)}needle here`
    const marks = markText(text, new Map([['needle', Infinity]]))
    const cut = snippet(text, marks)
    expect(cut.text.startsWith('…')).toBe(true)
    expect(cut.text.slice(...cut.marks[0])).toBe('needle')
  })
})

describe('sign-in codes', () => {
  test('a code next to a word that announces it is hidden, the rest stays', () => {
    const { text, hid } = hideCodes('482913 is your OTP for login. Do not share it with anyone.')
    expect(hid).toBe(true)
    expect(text).toBe(`${CODE_MASK} is your OTP for login. Do not share it with anyone.`)
    expect(hideCodes('Your verification code is 482-913').text).toBe(`Your verification code is ${CODE_MASK}`)
    expect(hideCodes('Use 619204 to verify your account').text).not.toContain('619204')
    expect(hideCodes('<#> 7731 is your code. abcDEF12345').text).not.toContain('7731')
    expect(hideCodes('G-482913 is your sign-in code').text).not.toContain('482913')
  })

  test('amounts, account endings and plain numbers are left alone', () => {
    const alert = 'Rs 5000 debited from A/c XX1234 on 12 Dec. Never share your OTP.'
    expect(hideCodes(alert)).toEqual({ text: alert, hid: false })
    const order = 'Your order 123456 has shipped'
    expect(hideCodes(order)).toEqual({ text: order, hid: false })
    expect(hideCodes('Use promo code SAVE20 for 20% off').hid).toBe(false)
  })

  test('a code the phone sent is hidden in any notification, in any spacing', () => {
    expect(hideCodes('Here you go: 482913', ['482913']).text).toBe(`Here you go: ${CODE_MASK}`)
    expect(hideCodes('Here you go: 482 913', ['482913']).text).toBe(`Here you go: ${CODE_MASK}`)
    expect(hideCodes('Room 1482913 booked', ['482913']).hid).toBe(false)
  })

  test('codes from the phone are forgotten after ten minutes', () => {
    const codes = new RecentCodes()
    codes.add('1234', 0)
    expect(codes.list(60_000)).toEqual(['1234'])
    expect(codes.list(11 * 60_000)).toEqual([])
  })

  test('a code never reaches the disk, not even inside an id', async () => {
    const { history, dir } = setup()
    history.record(phone, notif({ key: 's1', pkg: 'com.example.messages', appName: 'Messages', title: 'BANK', text: '845212 is your OTP for the payment' }))
    history.record(phone, notif({ key: 's2', title: 'Sam', messages: [{ sender: 'Sam', text: 'my code is 663201, verification code for the app', time: 5 }] }))
    await history.save()
    await history.compact()
    const disk = readdirSync(dir)
      .map((name) => readFileSync(join(dir, name), 'utf8'))
      .join('')
    expect(disk).not.toContain('845212')
    expect(disk).not.toContain('663201')
    const item = history.search({ text: 'otp payment' }).items[0]
    expect(item.text).toBe(`${CODE_MASK} is your OTP for the payment`)
    expect(item.codeHidden).toBe(true)
    // The same notification again is still one entry.
    history.record(phone, notif({ key: 's1', pkg: 'com.example.messages', appName: 'Messages', title: 'BANK', text: '845212 is your OTP for the payment' }))
    expect(history.count).toBe(2)
  })

  test('a code that comes after its notification is hidden in it, and on disk once compacted', async () => {
    const { history, dir } = setup()
    history.record(phone, notif({ key: 's', title: 'AX-SHOP', text: 'Hello, 531907 lets you in' }))
    await history.save()
    expect(readFileSync(join(dir, 'log.jsonl'), 'utf8')).toContain('531907')
    history.codeSeen('531907')
    expect(texts(history)).toEqual([`Hello, ${CODE_MASK} lets you in`])
    await history.compact()
    for (const name of readdirSync(dir)) expect(readFileSync(join(dir, name), 'utf8')).not.toContain('531907')
    expect(texts(history, '531907')).toEqual([])
  })

  test('a code from the phone first is hidden in the notification that follows', () => {
    const { history } = setup()
    history.codeSeen('7781')
    history.record(phone, notif({ key: 's', title: 'Shop', text: 'Hello, 7781 lets you in' }))
    expect(texts(history)).toEqual([`Hello, ${CODE_MASK} lets you in`])
  })
})

describe('in the app', () => {
  const baseSettings = { notifHistory: true, notifHistoryDays: 0 } as Settings

  test('nothing is kept while Save notification history is off', async () => {
    const dir = mkdtempSync(join(tmpdir(), 'calmos-history-host-'))
    made.push(dir)
    let settings = { ...baseSettings, notifHistory: false }
    const host = startHistory({ dir, settings: () => settings, changed: () => {} })
    const history = host.actions
    host.start()
    while ((await history.historyStats()).loading) await new Promise((resolve) => setTimeout(resolve, 10))
    host.record(phone, notif({ key: 'a', text: 'Off' }))
    settings = { ...settings, notifHistory: true }
    host.record(phone, notif({ key: 'b', text: 'On' }))
    expect((await history.historySearch({ text: '' })).items.map((i) => i.text)).toEqual(['On'])
    expect((await history.historySearch({ text: 'x'.repeat(5000), limit: 1e9, offset: -5 } as never)).items).toEqual([])
    host.flush()
  })
})

describe('speed', () => {
  test('20,000 notifications search in a few milliseconds', () => {
    const index = new HistoryIndex()
    const { notifs } = syntheticHistory(20_000)
    index.rebuild(notifs.map((n, i) => entry(`e${i}`, { pkg: n.pkg, app: n.appName, ti: n.title, tx: n.text, t: n.time, f: n.time })))
    const queries = ['dinner', 'deli', 'paymnet', 'flight delayed', 'invocie', 'pri']
    const times: number[] = []
    for (let round = 0; round < 3; round++) {
      for (const text of queries) {
        const page = index.search({ text })
        times.push(page.ms)
        expect(page.total).toBeGreaterThan(0)
      }
    }
    times.sort((a, b) => a - b)
    // Generous for slow CI machines; scripts/history-bench.ts measures 200,000.
    expect(times[Math.floor(times.length / 2)]).toBeLessThan(25)
  })
})
