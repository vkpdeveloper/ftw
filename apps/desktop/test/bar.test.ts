import { describe, expect, test } from 'bun:test'
import { appRows, barProviders, barQueryProviders, commandRows, emptyBarData, emptyRows, itemRows, pageRows, ponshiRow, type BarData, type BarEntry } from '../src/shared/bar'
import { BarTimes, timedAction } from '../src/shared/bartiming'
import { changeMemory, emptyMemory, Palette } from '../src/shared/palette'
import type { Feature } from '../src/shared/protocol'

const NOW = Date.UTC(2026, 11, 13, 12)
const ALL: Feature[] = ['device', 'launcher', 'deep', 'camera', 'media', 'profiles', 'screen', 'files', 'links', 'otp', 'photos', 'screentime', 'notifications', 'apps', 'sync', 'assistant', 'chats', 'calls']

function data(over: Partial<BarData> = {}, features: Feature[] = ALL, connected = true): BarData {
  return {
    ...emptyBarData('darwin'),
    phone: { id: 'p1', name: 'Nord', connected, path: connected ? 'lan' : null, relayed: false, features, lastSeen: NOW - 60_000, nextTry: null },
    device: { battery: 82, charging: false, ringer: 'normal', dnd: false },
    deviceAt: NOW - 12 * 60_000,
    apps: [
      { pkg: 'com.whatsapp', label: 'WhatsApp' },
      { pkg: 'com.instagram.android', label: 'Instagram' },
    ],
    tasks: [
      { id: 't1', text: 'Buy milk', done: false },
      { id: 't2', text: 'Old task', done: true },
    ],
    notes: [{ id: 'n1', text: 'Packing list\nsocks' }],
    habits: [{ id: 'h1', name: 'Read', doneToday: false }],
    chats: [{ id: 'c1', title: 'Trip to Goa', updated: NOW }],
    ...over,
  }
}
const idsOf = (rows: BarEntry[]) => rows.map((r) => r.id)

describe('rows follow what the phone lists', () => {
  test('a phone that lists everything', () => {
    const ids = idsOf(commandRows(data(), NOW))
    for (const id of ['cmd:ring', 'cmd:dnd', 'cmd:ringer:silent', 'answer:battery', 'cmd:volume:up', 'cmd:deep:25', 'cmd:photo', 'cmd:scan', 'cmd:media:play', 'cmd:mirror', 'cmd:sendClipboard', 'cmd:sendFinder', 'cmd:clipLink', 'cmd:copyCode', 'cmd:lastPhoto']) {
      expect(ids).toContain(id)
    }
  })

  test('rows for features the phone does not list are hidden', () => {
    const ids = idsOf(commandRows(data({}, ['device']), NOW))
    expect(ids).toContain('cmd:ring')
    for (const id of ['cmd:deep:25', 'cmd:photo', 'cmd:media:play', 'cmd:mirror', 'cmd:clipLink', 'cmd:volume:up']) expect(ids).not.toContain(id)
    expect(appRows(data({}, ['device']))).toEqual([])
    expect(idsOf(pageRows(data({}, ['device']))).some((id) => id.startsWith('launcher:'))).toBe(false)
  })

  test('the Finder selection is a Mac row', () => {
    expect(idsOf(commandRows({ ...data(), os: 'win32' }, NOW))).not.toContain('cmd:sendFinder')
    expect(idsOf(commandRows({ ...data(), os: 'linux' }, NOW))).not.toContain('cmd:sendFinder')
  })

  test('deep mode running offers End, with the time left and goal', () => {
    const rows = commandRows(data({ deep: { active: true, goal: 'Write', endsAt: NOW + 20 * 60_000 } }), NOW)
    const end = rows.find((r) => r.id === 'cmd:deepEnd')!
    expect(end.detail).toBe('20 min left, Write')
    expect(idsOf(rows)).not.toContain('cmd:deep:25')
  })

  test('while away, answers say how old they are', () => {
    const battery = commandRows(data({}, ALL, false), NOW).find((r) => r.id === 'answer:battery')!
    expect(battery.title).toBe('Battery 82%')
    expect(battery.detail).toBe('Nord, as of 12 min ago')
    expect(battery.onPhone).toBe(false)
  })

  test('apps open with the phone screen, Alt+Enter on the phone only', () => {
    const [wa] = appRows(data())
    expect(wa.data.run?.action).toEqual({ do: 'app', pkg: 'com.whatsapp', mirror: true })
    expect(wa.data.alt?.action).toEqual({ do: 'app', pkg: 'com.whatsapp', mirror: false })
    expect(wa.data.shortcuts).toEqual({ pkg: 'com.whatsapp', label: 'WhatsApp' })
    const noScreen = appRows(data({}, ['apps']))[0]
    expect(noScreen.data.run?.action).toEqual({ do: 'app', pkg: 'com.whatsapp', mirror: false })
    expect(noScreen.data.alt).toBeUndefined()
  })

  test('open tasks, notes and chats; done tasks are left out', () => {
    const ids = idsOf(itemRows(data()))
    expect(ids).toEqual(['task:t1', 'note:n1', 'chat:c1'])
    expect(itemRows(data())[1].title).toBe('Packing list')
  })

  test('CalmOS pages work with no phone', () => {
    const rows = pageRows({ ...emptyBarData('darwin') })
    expect(rows.find((r) => r.id === 'page:settings')?.onPhone).toBe(false)
  })
})

describe('rows made from the text', () => {
  const query = (text: string, d = data()) =>
    barQueryProviders(() => d, () => NOW, { parseTask: (t) => ({ text: t.replace(/ tomorrow$/, ''), date: t.endsWith('tomorrow') ? '2026-12-14' : undefined }), today: () => '2026-12-13', locale: 'en-US' }).flatMap((p) => p.rows(text))

  test('a sum', () => {
    const [row] = query('18% of 2450')
    expect(row).toMatchObject({ id: 'q:calc', title: '441', onPhone: false })
    expect(row.data.run?.action).toEqual({ do: 'copy', text: '441' })
  })

  test('deep mode with a goal', () => {
    expect(query('deep 50 finish the deck')[0].data.run?.action).toEqual({ do: 'deepStart', minutes: 50, goal: 'finish the deck' })
  })

  test('add a task, with its day', () => {
    expect(query('add task call the bank tomorrow')[0].data.run?.action).toEqual({ do: 'task', text: 'call the bank', date: '2026-12-14' })
    expect(query('todo water plants')[0].data.run?.action).toEqual({ do: 'task', text: 'water plants', date: '2026-12-13' })
  })

  test('a spend, and a habit done', () => {
    expect(query('spent 250 on lunch')[0].data.run?.action).toEqual({ do: 'spend', amount: 250, note: 'lunch' })
    expect(query('done read')[0].data.run?.action).toEqual({ do: 'habit', id: 'h1' })
  })

  test('no list rows for a phone without lists', () => {
    expect(query('spent 250 on lunch', data({}, ['device']))).toEqual([])
  })
})

describe('Ponshi', () => {
  test('its row runs nothing by itself and says why it cannot', () => {
    const row = ponshiRow('what is on today', false, 'Nord is away')
    expect(row).toMatchObject({ id: 'q:ponshi', title: 'Ask Ponshi: what is on today', detail: 'Nord is away' })
    expect(row.data.run).toBeNull()
    expect(row.data.local).toBe('ponshi')
  })

  test('the palette never ranks it: the bar adds it last', () => {
    const d = data()
    const palette = new Palette(barProviders(() => d, () => NOW), barQueryProviders(() => d, () => NOW))
    palette.rebuild()
    const ids = palette.query('what is the weather?', { memory: emptyMemory(), now: NOW, phoneHere: true }).map((r) => r.entry.id)
    expect(ids).not.toContain('q:ponshi')
  })
})

describe('the empty bar', () => {
  const build = (d: BarData) => {
    const palette = new Palette(barProviders(() => d, () => NOW))
    palette.rebuild()
    return idsOf(emptyRows(d, (id) => palette.find(id), NOW))
  }

  test('pinned first, then live rows, then recent', () => {
    let memory = changeMemory(emptyMemory(), { t: 'pick', id: 'app:com.whatsapp', prefix: 'wh', at: NOW - 5000 })
    memory = changeMemory(memory, { t: 'pin', id: 'cmd:mirror', on: true })
    const ids = build(data({ memory, deep: { active: true, endsAt: NOW + 60_000 }, otp: { code: '123456', appName: 'Bank', time: NOW - 60_000 } }))
    expect(ids.slice(0, 4)).toEqual(['cmd:mirror', 'cmd:copyCode', 'cmd:deepEnd', 'app:com.whatsapp'])
  })

  test('at most two live rows, and at most 9 in all', () => {
    let memory = emptyMemory()
    for (const id of ['cmd:dnd', 'cmd:photo', 'cmd:scan', 'cmd:media:play', 'cmd:mirror', 'cmd:clipLink', 'cmd:lastPhoto', 'answer:battery', 'page:home', 'page:files']) {
      memory = changeMemory(memory, { t: 'pin', id, on: true })
    }
    expect(build(data({ memory })).length).toBe(9)
    const live = build(data({ ringing: true, deep: { active: true }, otp: { code: '1', appName: 'x', time: NOW } }))
    // The code and deep mode lead; Stop ringing waits its turn as a suggestion.
    expect(live.slice(0, 2)).toEqual(['cmd:copyCode', 'cmd:deepEnd'])
  })

  test('a first open still suggests something', () => {
    expect(build(data()).length).toBeGreaterThan(0)
  })

  test('hidden rows stay out', () => {
    const memory = changeMemory(changeMemory(emptyMemory(), { t: 'pin', id: 'cmd:mirror', on: true }), { t: 'hide', id: 'cmd:mirror' })
    expect(build(data({ memory }))).not.toContain('cmd:mirror')
  })
})

describe('bar timings', () => {
  test('median and p95 per step, for Copy stats', () => {
    const times = new BarTimes()
    expect(times.text()).toBe('')
    times.add([...Array.from({ length: 20 }, (_, i) => ({ kind: 'key', ms: i + 1 })), { kind: 'open', ms: 40 }, { kind: 'nope', ms: 1 }, { kind: 'key', ms: -1 }])
    const stats = times.stats()
    expect(stats.key.count).toBe(20)
    expect(stats.open.count).toBe(1)
    expect(stats.reply.count).toBe(0)
    const text = times.text()
    expect(text.startsWith('Bar')).toBe(true)
    expect(text).toContain('Keystroke to rows painted')
    expect(text).toContain('Shortcut to bar on screen')
  })

  test("Ponshi's first words apart from rows, and the slowest row named", () => {
    const times = new BarTimes()
    times.add([
      { kind: 'reply', ms: 180, what: 'app' },
      { kind: 'reply', ms: 240, what: 'ring' },
      { kind: 'reply', ms: 8_183, what: 'system' },
      { kind: 'reply', ms: 200, what: 'not a name!' },
      { kind: 'ponshi', ms: 2_400 },
    ])
    const stats = times.stats()
    expect(stats.reply.count).toBe(4)
    expect(stats.ponshi.count).toBe(1)
    expect(stats.reply.slowest).toEqual({ ms: 8_183, what: 'system' })
    const text = times.text()
    expect(text).toContain('Enter to reply: 200 ms median, 8183 ms p95 (4), slowest 8183 ms (system)')
    expect(text).toContain("Enter to Ponshi's first words: 2400 ms median, 2400 ms p95 (1)")
  })

  test('rows that wait on the person or a transfer are not timed', () => {
    expect(timedAction('app')).toBe(true)
    expect(timedAction('ring')).toBe(true)
    for (const what of ['camera', 'lastPhoto', 'phoneFile', 'sendFinder', 'sendClipboard']) expect(timedAction(what)).toBe(false)
  })
})
