import { describe, expect, test } from 'bun:test'
import { BarMirror, cleanContacts, GLANCE_FRESH_MS, type LiveSource } from '../src/main/barmirror'
import type { BarData } from '../src/shared/bar'

const NOW = Date.UTC(2026, 11, 13, 12)

function live(over: Partial<LiveSource> = {}): LiveSource {
  return {
    id: 'p1',
    name: 'Nord',
    connected: true,
    path: 'lan',
    relayed: false,
    lastSeen: NOW,
    nextTry: null,
    features: ['device', 'apps', 'sync'],
    device: { battery: 80, charging: false, ringer: 'normal', dnd: false },
    deep: null,
    media: null,
    profile: null,
    otp: null,
    call: null,
    notifications: 3,
    sync: { tasks: { items: [{ id: 't1', text: 'Milk', done: false }], at: NOW } },
    ...over,
  }
}

function mirror(source: () => LiveSource | null, raw: unknown = {}) {
  const sent: BarData[] = []
  let saves = 0
  let now = NOW
  let contactsOn = true
  const store = new BarMirror('darwin', raw, { live: source, rates: () => null, send: (d) => void sent.push(d), save: () => void saves++, contactsOn: () => contactsOn, now: () => now }, 5)
  return { store, sent, saves: () => saves, setNow: (t: number) => (now = t), setContacts: (on: boolean) => (contactsOn = on) }
}

describe('the phone mirror store', () => {
  test('one message for a burst of changes, and none when nothing changed', async () => {
    const m = mirror(() => live())
    m.store.changed()
    m.store.changed()
    m.store.changed()
    await Bun.sleep(20)
    expect(m.sent).toHaveLength(1)
    m.store.changed()
    await Bun.sleep(20)
    expect(m.sent).toHaveLength(1)
    m.store.sendNow()
    expect(m.sent).toHaveLength(2)
  })

  test('kept answers feed the rows', () => {
    const m = mirror(() => live())
    m.store.answer('p1', 'apps.list', {}, { apps: [{ pkg: 'com.x', label: 'X' }, { pkg: 3 }] })
    m.store.answer('p1', 'chats.list', {}, { chats: [{ id: 'a', title: 'Old', updated: 1 }, { id: 'b', title: 'New', updated: 2 }] })
    m.store.answer('p1', 'photos.recent', { limit: 60 }, { photos: [{ id: 'v', kind: 'video', name: 'v', time: 3 }, { id: 'p', kind: 'image', name: 'p.jpg', time: 2 }] })
    // A page further back says nothing about the newest photo.
    m.store.answer('p1', 'photos.recent', { before: 5 }, { photos: [{ id: 'q', kind: 'image', name: 'q.jpg', time: 1 }] })
    const data = m.store.data()
    expect(data.apps).toEqual([{ pkg: 'com.x', label: 'X' }])
    expect(data.chats.map((c) => c.id)).toEqual(['b', 'a'])
    expect(data.lastPhoto).toEqual({ id: 'p', name: 'p.jpg', time: 2 })
    expect(data.tasks).toEqual([{ id: 't1', text: 'Milk', done: false, date: undefined }])
    expect(data.notifications).toBe(3)
  })

  test('what the phone listed is remembered for when it is away', () => {
    let source = live()
    const m = mirror(() => source)
    m.store.data()
    expect(m.store.saved.features.p1).toEqual(['device', 'apps', 'sync'])
    // After a restart, away: the features come from the file.
    source = live({ connected: false, features: [] })
    const again = mirror(() => source, m.store.saved)
    expect(again.store.data().phone?.features).toEqual(['device', 'apps', 'sync'])
  })

  test('a sign-in code shows only while fresh', () => {
    const m = mirror(() => live({ otp: { code: '123456', appName: 'Bank', time: NOW - 60_000 } as never }))
    expect(m.store.data().otp?.code).toBe('123456')
    m.setNow(NOW + 11 * 60_000)
    expect(m.store.data().otp).toBeNull()
  })

  test('ringing shows for a while, only while connected', () => {
    let source = live()
    const m = mirror(() => source)
    m.store.setRinging(true)
    expect(m.store.data().ringing).toBe(true)
    source = live({ connected: false })
    expect(m.store.data().ringing).toBe(false)
    m.store.setRinging(false)
  })

  test('picks are kept and saved; an unpaired phone leaves nothing', () => {
    const m = mirror(() => live())
    m.store.remember({ t: 'pick', id: 'app:com.x', prefix: 'x', at: NOW })
    expect(m.saves()).toBe(1)
    expect(m.store.memory.recent.map((r) => r.id)).toEqual(['app:com.x'])
    m.store.answer('p1', 'apps.list', {}, { apps: [{ pkg: 'com.x', label: 'X' }] })
    m.store.forget('p1')
    expect(m.store.data().apps).toEqual([])
  })

  test('no phone: still data, so the bar stays typeable', () => {
    const data = mirror(() => null).store.data()
    expect(data.phone).toBeNull()
    expect(data.os).toBe('darwin')
  })
})

const LIST = {
  rev: 'r1',
  contacts: [
    { id: '1', name: 'Anna', numbers: ['111', '  '], starred: true, timesContacted: 3 },
    { id: '2', name: 'Mom', numbers: ['222'], starred: false, lastContacted: NOW - 1000 },
    { id: 3, name: 'Bad', numbers: ['333'] },
    { id: '4', name: 'No number', numbers: [] },
  ],
}

describe('the bar\'s contacts', () => {
  test('a whole list is kept with its revision, cleaned', () => {
    const m = mirror(() => live({ features: ['contacts', 'calls'] }))
    expect(m.store.contactsRev('p1')).toBeUndefined()
    m.store.answer('p1', 'contacts.list', {}, LIST)
    expect(m.store.contactsRev('p1')).toBe('r1')
    expect(m.store.data().contacts).toEqual([
      { id: '1', name: 'Anna', numbers: ['111'], starred: true, times: 3 },
      { id: '2', name: 'Mom', numbers: ['222'], starred: false, last: NOW - 1000 },
    ])
  })

  test('"unchanged" keeps the list; contacts.changed asks again only for a new revision', () => {
    const m = mirror(() => live({ features: ['contacts', 'calls'] }))
    m.store.answer('p1', 'contacts.list', {}, LIST)
    m.store.answer('p1', 'contacts.list', { rev: 'r1' }, { rev: 'r1', unchanged: true })
    expect(m.store.data().contacts).toHaveLength(2)
    expect(m.store.contactsStale('p1', 'r1')).toBe(false)
    expect(m.store.contactsStale('p1', 'r2')).toBe(true)
    m.store.answer('p1', 'contacts.list', { rev: 'r1' }, { rev: 'r2', contacts: [{ id: '9', name: 'Zed', numbers: ['999'], starred: false }] })
    expect(m.store.contactsRev('p1')).toBe('r2')
    expect(m.store.data().contacts.map((c) => c.name)).toEqual(['Zed'])
  })

  test('kept on disk and read back at launch, as other answers are', () => {
    const m = mirror(() => live({ connected: false, features: [] }), { features: { p1: ['contacts', 'calls'] } })
    m.store.seed([{ phoneId: 'p1', t: 'contacts.list', params: {}, data: LIST, at: NOW - 5000 }])
    expect(m.store.contactsRev('p1')).toBe('r1')
    expect(m.store.data().contacts).toHaveLength(2)
  })

  test('the switch off drops them and keeps none that come later', () => {
    const m = mirror(() => live({ features: ['contacts', 'calls'] }))
    m.store.answer('p1', 'contacts.list', {}, LIST)
    m.setContacts(false)
    m.store.dropContacts()
    expect(m.store.data().contacts).toEqual([])
    expect(m.store.contactsRev('p1')).toBeUndefined()
    expect(m.store.contactsStale('p1', 'r9')).toBe(false)
    m.store.answer('p1', 'contacts.list', {}, LIST)
    m.setContacts(true)
    expect(m.store.data().contacts).toEqual([])
  })

  test('an unpaired phone or a cleared cache leaves none', () => {
    const m = mirror(() => live({ features: ['contacts', 'calls'] }))
    m.store.answer('p1', 'contacts.list', {}, LIST)
    m.store.clearAnswers()
    expect(m.store.contactsRev('p1')).toBeUndefined()
    m.store.answer('p1', 'contacts.list', {}, LIST)
    m.store.forget('p1')
    expect(m.store.data().contacts).toEqual([])
  })

  test('a new list reaches the bar though the rest is the same', async () => {
    const m = mirror(() => live({ features: ['contacts', 'calls'] }))
    m.store.sendNow()
    m.store.answer('p1', 'contacts.list', {}, LIST)
    await Bun.sleep(20)
    expect(m.sent).toHaveLength(2)
    m.store.answer('p1', 'contacts.list', {}, { ...LIST, rev: 'r2', contacts: [{ ...LIST.contacts[0], name: 'Anna R' }] })
    await Bun.sleep(20)
    expect(m.sent).toHaveLength(3)
    expect(m.sent[2].contacts[0].name).toBe('Anna R')
  })

  test('past the cap, starred and often called ones stay, in the phone\'s order', () => {
    const many = Array.from({ length: 5003 }, (_, i) => ({ id: String(i), name: `P${String(i).padStart(5, '0')}`, numbers: [String(i)], starred: i === 5002, timesContacted: i === 5001 ? 9 : 0 }))
    const kept = cleanContacts(many)
    expect(kept).toHaveLength(5000)
    expect(kept.map((c) => c.id)).toContain('5002')
    expect(kept.map((c) => c.id)).toContain('5001')
    expect(kept[kept.length - 1].id).toBe('5002')
  })
})

describe('the glance and the torch', () => {
  test('device.glance is kept in memory, asked again after a minute', () => {
    const m = mirror(() => live({ features: ['glance'] }))
    expect(m.store.glanceDue('p1')).toBe(true)
    m.store.answer('p1', 'device.glance', {}, { nextAlarm: NOW + 1000, battery: 50 })
    expect(m.store.data().glance).toEqual({ nextAlarm: NOW + 1000, steps: null, at: NOW })
    expect(m.store.glanceDue('p1')).toBe(false)
    m.setNow(NOW + GLANCE_FRESH_MS + 1)
    expect(m.store.glanceDue('p1')).toBe(true)
    // Never on disk.
    expect(JSON.stringify(m.store.saved)).not.toContain('nextAlarm')
  })

  test('the torch as system.run last said, only while connected', () => {
    let source = live({ features: ['system'] })
    const m = mirror(() => source)
    expect(m.store.data().torch).toBeNull()
    m.store.answer('p1', 'system.run', { command: 'torch_toggle' }, { command: 'torch_toggle', message: 'Torch on', torch: true })
    expect(m.store.data().torch).toBe(true)
    m.store.answer('p1', 'system.run', { command: 'lock' }, { command: 'lock', message: 'Locked' })
    expect(m.store.data().torch).toBe(true)
    source = live({ connected: false, features: ['system'] })
    expect(m.store.data().torch).toBeNull()
  })
})
