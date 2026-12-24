import { describe, expect, test } from 'bun:test'
import {
  alarmWhen,
  barProviders,
  barQueryProviders,
  commandRows,
  CONTACT_ACTIONS,
  contactBoost,
  contactRows,
  contactSubRows,
  emptyBarData,
  matchContacts,
  phoneFileRow,
  phoneFolderText,
  type BarContact,
  type BarData,
  type BarEntry,
  type ContactAction,
} from '../src/shared/bar'
import { emptyMemory, Palette } from '../src/shared/palette'
import type { Feature } from '../src/shared/protocol'

const NOW = Date.UTC(2026, 11, 13, 12)
const DAY = 24 * 60 * 60_000
const ALL: Feature[] = ['device', 'launcher', 'screen', 'apps', 'calls', 'contacts', 'system', 'clock', 'glance']

const CONTACTS: BarContact[] = [
  { id: '1', name: 'Andrew Shah', numbers: ['+91 98450 11111'], starred: false },
  { id: '2', name: 'Anna Rao', numbers: ['+91 98450 22222', '080 2222 3333'], starred: true },
  { id: '3', name: 'Mom', numbers: ['+91 98450 33333'], starred: false, times: 40, last: NOW - DAY },
  { id: '4', name: 'Momin Khan', numbers: ['+91 98450 44444'], starred: false },
  { id: '5', name: 'Ankit', numbers: ['+91 98450 55555'], starred: false, times: 25, last: NOW - 2 * DAY },
]

function data(over: Partial<BarData> = {}, features: Feature[] = ALL, connected = true): BarData {
  return {
    ...emptyBarData('darwin'),
    phone: { id: 'p1', name: 'Nord', connected, path: connected ? 'lan' : null, relayed: false, features, lastSeen: NOW - 60_000, nextTry: null },
    contacts: CONTACTS,
    ...over,
  }
}
const ids = (rows: BarEntry[]) => rows.map((r) => r.id)

function palette(d: BarData) {
  const p = new Palette(
    barProviders(() => d, () => NOW),
    barQueryProviders(() => d, () => NOW, { locale: 'en-US' }),
  )
  p.rebuild()
  return (text: string) => p.query(text, { memory: emptyMemory(), now: NOW, phoneHere: !!d.phone?.connected, limit: 30 }).map((r) => r.entry)
}

describe('phone commands', () => {
  test('torch, lock, screenshot and the panels show only for a phone that lists system', () => {
    const shown = ids(commandRows(data(), NOW))
    for (const id of ['cmd:torch', 'cmd:lock', 'cmd:screenshot', 'cmd:system:notifications', 'cmd:system:quick_settings', 'cmd:system:recents', 'cmd:system:wifi_panel', 'cmd:system:bluetooth_panel', 'cmd:system:internet_panel', 'cmd:system:volume_panel']) {
      expect(shown).toContain(id)
    }
    const without = ids(commandRows(data({}, ['device', 'clock']), NOW))
    expect(without.some((id) => id === 'cmd:torch' || id.startsWith('cmd:system:'))).toBe(false)
  })

  test('the torch row says what Enter does when the state is known', () => {
    const torch = (on: boolean | null) => commandRows(data({ torch: on }), NOW).find((r) => r.id === 'cmd:torch')!
    expect(torch(true).title).toBe('Torch off')
    expect(torch(true).data.run?.action).toEqual({ do: 'system', command: 'torch_off' })
    expect(torch(false).data.run?.action).toEqual({ do: 'system', command: 'torch_on' })
    expect(torch(null).data.run?.action).toEqual({ do: 'system', command: 'torch_toggle' })
  })

  test('"torch on" and "flashlight off" are rows of their own', () => {
    const find = palette(data({ torch: true }))
    expect(find('torch on')[0].data.run?.action).toEqual({ do: 'system', command: 'torch_on' })
    expect(find('turn off the flashlight')[0].data.run?.action).toEqual({ do: 'system', command: 'torch_off' })
  })

  test('panels bring up the phone screen when it can show, and Alt+Enter opens them on the phone only', () => {
    const wifi = commandRows(data(), NOW).find((r) => r.id === 'cmd:system:wifi_panel')!
    expect(wifi.data.run?.action).toEqual({ do: 'system', command: 'wifi_panel', mirror: true })
    expect(wifi.data.alt?.action).toEqual({ do: 'system', command: 'wifi_panel', mirror: false })
    const find = palette(data())
    expect(find('wifi')[0].id).toBe('cmd:system:wifi_panel')
    expect(find('lock')[0].id).toBe('cmd:lock')
    expect(find('screenshot')[0].id).toBe('cmd:screenshot')
  })

  test('alarm and timer rows set exactly what they say', () => {
    const find = palette(data())
    const alarm = find('alarm 6:45 for run')[0]
    expect(alarm.title).toBe('Alarm at 6:45 AM: run')
    expect(alarm.data.run?.action).toEqual({ do: 'clock', set: { kind: 'alarm', hour: 6, minute: 45, label: 'run' } })
    expect(find('timer 10 min')[0].data.run?.action).toEqual({ do: 'clock', set: { kind: 'timer', seconds: 600 } })
    // Without clock on the phone: no row that would only fail.
    expect(palette(data({}, ['device']))('alarm 7am').some((r) => r.id === 'q:clock')).toBe(false)
    // "alarm" alone offers to type the rest.
    const start = find('alarm').find((r) => r.id === 'cmd:alarm')!
    expect(start.data.local).toBe('fill')
    expect(start.fill).toBe('alarm ')
  })
})

describe('answers from device.glance', () => {
  test('the next alarm and today’s steps', () => {
    const rows = commandRows(data({ glance: { nextAlarm: NOW + 3 * 60 * 60_000, steps: 4210, at: NOW } }), NOW)
    expect(rows.find((r) => r.id === 'answer:alarm')?.title).toStartWith('Next alarm ')
    expect(rows.find((r) => r.id === 'answer:steps')?.title).toBe(`Steps today ${(4210).toLocaleString()}`)
  })

  test('none set says so; steps the phone could not read are left out', () => {
    const rows = commandRows(data({ glance: { nextAlarm: null, steps: null, at: NOW } }), NOW)
    expect(rows.find((r) => r.id === 'answer:alarm')?.title).toBe('No alarm set')
    expect(rows.some((r) => r.id === 'answer:steps')).toBe(false)
  })

  test('while away: "as of", and an alarm time that passed is not shown', () => {
    const away = commandRows(data({ glance: { nextAlarm: NOW + 60 * 60_000, steps: 100, at: NOW - 30 * 60_000 } }, ALL, false), NOW)
    expect(away.find((r) => r.id === 'answer:steps')?.detail).toBe('Nord, as of 30 min ago')
    const passed = commandRows(data({ glance: { nextAlarm: NOW - 60_000, steps: 100, at: NOW - 2 * 60 * 60_000 } }, ALL, false), NOW)
    expect(passed.some((r) => r.id === 'answer:alarm')).toBe(false)
  })

  test('when an alarm rings, in words', () => {
    const base = new Date(2026, 11, 13, 20, 0).getTime()
    expect(alarmWhen(new Date(2026, 11, 13, 22, 30).getTime(), base, true)).toBe('10:30 PM')
    expect(alarmWhen(new Date(2026, 11, 14, 6, 45).getTime(), base, true)).toBe('tomorrow 6:45 AM')
    expect(alarmWhen(new Date(2026, 11, 14, 6, 45).getTime(), base, false)).toBe('tomorrow 06:45')
  })
})

describe('contacts', () => {
  test('starred and often called contacts come first among equal matches', () => {
    expect(contactBoost(CONTACTS[1], NOW)).toBeGreaterThan(contactBoost(CONTACTS[0], NOW))
    expect(contactBoost(CONTACTS[2], NOW)).toBeGreaterThan(contactBoost(CONTACTS[3], NOW))
    for (const c of CONTACTS) expect(contactBoost(c, NOW)).toBeLessThanOrEqual(1.3)
    const find = palette(data())
    const an = ids(find('an').filter((r) => r.kind === 'contact'))
    // Anna (starred) and Ankit (called often) above Andrew.
    expect(an.indexOf('contact:2')).toBeLessThan(an.indexOf('contact:1'))
    expect(an.indexOf('contact:5')).toBeLessThan(an.indexOf('contact:1'))
  })

  test('a better match still wins over a starred one', () => {
    const find = palette(data())
    expect(find('momin')[0].id).toBe('contact:4')
  })

  test('Enter calls the first number, Alt+Enter copies it; Tab lists every number', () => {
    const anna = contactRows(data(), NOW).find((r) => r.id === 'contact:2')!
    expect(anna.data.run?.action).toEqual({ do: 'dial', number: '+91 98450 22222', name: 'Anna Rao' })
    expect(anna.data.alt?.action).toEqual({ do: 'copy', text: '+91 98450 22222' })
    expect(anna.detail).toBe('+91 98450 22222 and 1 more')
    expect(ids(contactSubRows(anna.data.contact!, data()))).toEqual(['ca:call:2:+91 98450 22222', 'ca:copy:2:+91 98450 22222', 'ca:call:2:080 2222 3333', 'ca:copy:2:080 2222 3333'])
  })

  test('a phone without calls: contacts copy, and nothing offers a call', () => {
    const d = data({}, ['contacts'])
    const anna = contactRows(d, NOW).find((r) => r.id === 'contact:2')!
    expect(anna.data.run?.action).toEqual({ do: 'copy', text: '+91 98450 22222' })
    expect(ids(contactSubRows(anna.data.contact!, d))).toEqual(['ca:copy:2:+91 98450 22222', 'ca:copy:2:080 2222 3333'])
    expect(palette(d)('call mom').some((r) => r.id.startsWith('q:call'))).toBe(false)
  })

  test('another action slots into the Tab list per number', () => {
    const note: ContactAction = (c, number) => ({ id: `ca:note:${c.id}:${number}`, kind: 'contact', title: `Note ${number}`, onPhone: false, data: { run: null, icon: { glyph: 'note' } } })
    const rows = contactSubRows(CONTACTS[2], data(), [CONTACT_ACTIONS[0], note])
    expect(rows.map((r) => r.title)).toEqual(['Call +91 98450 33333', 'Note +91 98450 33333'])
  })

  test('Text, once per contact, types "text <name> " when the phone sends texts', () => {
    const rows = contactSubRows(CONTACTS[1], data({}, [...ALL, 'sms']))
    expect(rows.map((r) => r.title)).toEqual(['Call +91 98450 22222', 'Text Anna Rao', 'Copy +91 98450 22222', 'Call 080 2222 3333', 'Copy 080 2222 3333'])
    const text = rows[1]
    expect(text.data.local).toBe('fill')
    expect(text.fill).toBe('text Anna Rao ')
    // The Play build never lists sms: no Text.
    expect(contactSubRows(CONTACTS[1], data()).map((r) => r.title)).not.toContain('Text Anna Rao')
  })

  test('no contacts without the feature, or with the switch off (an empty list)', () => {
    expect(contactRows(data({}, ['calls']), NOW)).toEqual([])
    expect(contactRows(data({ contacts: [] }), NOW)).toEqual([])
  })
})

describe('"call <name>"', () => {
  test('dials the best match, which leads the list', () => {
    const find = palette(data())
    const first = find('call mom')[0]
    expect(first.title).toBe('Call Mom')
    expect(first.data.run?.action).toEqual({ do: 'dial', number: '+91 98450 33333', name: 'Mom' })
    // Momin fits too: a second row, below.
    expect(find('call mom')[1].title).toBe('Call Momin Khan')
  })

  test('a typo in a longer name still finds it', () => {
    expect(matchContacts(CONTACTS, 'andrw', NOW).map((m) => m.contact.id)).toEqual(['1'])
  })

  test('bounded contact matches retain rank and stable phone order', () => {
    const contacts: BarContact[] = Array.from({ length: 300 }, (_, i) => ({
      id: String(i),
      name: i % 3 === 0 ? 'Alex' : i % 3 === 1 ? 'Alexandra' : 'Old Alex',
      numbers: i % 17 === 0 ? [] : [String(i)],
      starred: i % 11 === 0,
      times: i % 7,
      last: i % 5 === 0 ? NOW - DAY : undefined,
    }))
    const sorted = matchContacts(contacts, 'alex', NOW, contacts.length)
    for (const max of [1, 2, 3, 8, 30, 300]) {
      expect(matchContacts(contacts, 'alex', NOW, max)).toEqual(sorted.slice(0, max))
    }
    expect(matchContacts(contacts, 'alex', NOW, 0)).toEqual([])
  })

  test('a number is called as typed', () => {
    const row = palette(data())('call +91 98450 12345')[0]
    expect(row.data.run?.action).toEqual({ do: 'dial', number: '+91 98450 12345' })
  })

  test('nobody fits: no call row', () => {
    expect(palette(data())('call zebra').some((r) => r.id.startsWith('q:call'))).toBe(false)
  })
})

describe('phone files', () => {
  test('a file opens here; Cmd+Enter shows it in its folder', () => {
    const row = phoneFileRow({ name: 'invoice.pdf', path: '/storage/emulated/0/Download/invoice.pdf', dir: false, size: 245_000, modified: NOW }, 'darwin', 'en-US')
    expect(row.detail).toStartWith('Download, 239 KB')
    expect(row.data.run?.action).toEqual({ do: 'phoneFile', entry: expect.objectContaining({ name: 'invoice.pdf' }), reveal: false })
    expect(row.data.third?.label).toBe('Show in Finder')
    expect(row.data.third?.action).toMatchObject({ reveal: true })
    expect(phoneFileRow({ name: 'Trip', path: '/storage/emulated/0/DCIM/Trip', dir: true, size: 0, modified: 0 }, 'win32').data.third?.label).toBe('Show in Explorer')
  })

  test('folders read as the phone shows them', () => {
    expect(phoneFolderText('/storage/emulated/0/a.txt')).toBe('Phone storage')
    expect(phoneFolderText('/storage/emulated/0/Documents/Work/a.txt')).toBe('Documents/Work')
    expect(phoneFolderText('/storage/1234-ABCD/Music/a.mp3')).toBe('1234-ABCD/Music')
  })
})
