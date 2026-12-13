import { describe, expect, test } from 'bun:test'
import { BarMirror, type LiveSource } from '../src/main/barmirror'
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
  const store = new BarMirror('darwin', raw, { live: source, rates: () => null, send: (d) => void sent.push(d), save: () => void saves++, now: () => now }, 5)
  return { store, sent, saves: () => saves, setNow: (t: number) => (now = t) }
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
