import { describe, expect, test } from 'bun:test'
import { cleanBarAction, runBarAction, type BarRunDeps } from '../src/main/barrun'
import type { Feature, Notif } from '../src/shared/protocol'

type Call = [string, ...unknown[]]

function fake(over: Partial<BarRunDeps> = {}, phone: { connected?: boolean; features?: Feature[]; notifications?: Notif[] } | null = {}) {
  const calls: Call[] = []
  const note = (...c: Call) => void calls.push(c)
  const deps: BarRunDeps = {
    phone: () => (phone ? { id: 'p1', name: 'Nord', connected: phone.connected ?? true, features: phone.features ?? ['screen', 'device'], notifications: phone.notifications ?? [] } : null),
    request: async (t, params) => {
      note('request', t, params)
      return t === 'photos.recent' ? ({ ok: true, data: { photos: [{ id: 'v', kind: 'video', name: 'a.mp4', time: 2 }, { id: 'ph', kind: 'image', name: 'b.jpg', time: 1 }] } } as never) : ({ ok: true, data: {} } as never)
    },
    direct: async (t, params) => {
      note('direct', t, params)
      return { ok: true, data: {} } as never
    },
    ringing: (on) => note('ringing', on),
    dndOn: () => false,
    toggleDnd: async () => note('toggleDnd'),
    setRinger: async (mode) => note('setRinger', mode),
    cameraShot: async (mode) => (note('camera', mode), { ok: true, name: 'x.jpg' }),
    showMirror: () => note('mirror'),
    showMain: (view, then) => note('main', view, then),
    sendClipboard: async () => note('sendClipboard'),
    finderSelection: async () => ['/Users/me/a.pdf'],
    sendPaths: (paths) => note('sendPaths', paths),
    copyCode: () => note('copyCode'),
    savePhoto: async (photo) => (note('savePhoto', photo.id), true),
    readClipboard: async () => ' https://example.org/a ',
    sendLink: (url) => note('sendLink', url),
    copy: (text) => note('copy', text),
    openNotif: async (phoneId, key) => (note('openNotif', phoneId, key), true),
    used: (what) => note('used', what),
    ...over,
  }
  return { deps, calls }
}

describe('actions from the bar window are checked', () => {
  test('good ones pass, cleaned', () => {
    expect(cleanBarAction({ do: 'deepStart', minutes: 25, goal: '  write  ', extra: 1 })).toEqual({ do: 'deepStart', minutes: 25, goal: 'write' })
    expect(cleanBarAction({ do: 'app', pkg: 'com.x', mirror: true })).toEqual({ do: 'app', pkg: 'com.x', mirror: true })
    expect(cleanBarAction({ do: 'launcher', screen: 'apps' })).toEqual({ do: 'launcher', screen: 'apps' })
    expect(cleanBarAction({ do: 'task', text: 'milk', date: '2026-12-13', time: '09:00' })).toEqual({ do: 'task', text: 'milk', date: '2026-12-13', time: '09:00' })
  })

  test('anything else is null', () => {
    for (const bad of [null, 'ring', { do: 'nope' }, { do: 'deepStart', minutes: 30 }, { do: 'ringer', mode: 'loud' }, { do: 'view', view: 'evil' }, { do: 'spend', amount: -5 }, { do: 'task', text: 'x', date: 'tomorrow' }, { do: 'app', pkg: '' }]) {
      expect(cleanBarAction(bad)).toBeNull()
    }
  })
})

describe('running a row', () => {
  test('an app opens on the phone and brings up its screen; Alt+Enter only on the phone', async () => {
    const a = fake()
    expect(await runBarAction({ do: 'app', pkg: 'com.x', mirror: true }, a.deps)).toEqual({ ok: true })
    expect(a.calls).toEqual([['request', 'app.open', { pkg: 'com.x' }], ['mirror']])
    const b = fake()
    await runBarAction({ do: 'app', pkg: 'com.x', shortcutId: 's1', mirror: false }, b.deps)
    expect(b.calls).toEqual([['request', 'app.open', { pkg: 'com.x', shortcutId: 's1' }]])
  })

  test('launcher pages go straight to the phone, not through the window rules', async () => {
    const a = fake()
    await runBarAction({ do: 'launcher', screen: 'apps' }, a.deps)
    expect(a.calls[0]).toEqual(['direct', 'launcher.open', { screen: 'apps' }])
  })

  test('ringing is remembered for the Stop row', async () => {
    const a = fake()
    await runBarAction({ do: 'ring', on: true }, a.deps)
    expect(a.calls).toEqual([['request', 'find.ring', { on: true }], ['ringing', true]])
  })

  test('computer rows work while the phone is away', async () => {
    const a = fake({}, { connected: false })
    expect((await runBarAction({ do: 'view', view: 'settings' }, a.deps)).ok).toBe(true)
    expect((await runBarAction({ do: 'copy', text: '441' }, a.deps)).ok).toBe(true)
    expect((await runBarAction({ do: 'copyCode' }, a.deps)).ok).toBe(true)
    expect((await runBarAction({ do: 'dnd', on: true }, a.deps)).ok).toBe(true)
    expect(a.calls).toEqual([['main', 'settings', undefined], ['copy', '441'], ['copyCode'], ['toggleDnd']])
  })

  test('phone rows say the phone is away, and keep the bar open', async () => {
    const a = fake({}, { connected: false })
    expect(await runBarAction({ do: 'camera', mode: 'photo' }, a.deps)).toEqual({ ok: false, msg: 'Nord is away. Try again once it is back.', stay: true })
    expect(a.calls).toEqual([])
    expect((await runBarAction({ do: 'mirror' }, fake({}, null).deps)).msg).toBe('Pair a phone first')
  })

  test('a failed request says why', async () => {
    const a = fake({ request: async () => ({ ok: false, code: 'failed', msg: 'No camera' }) as never })
    expect(await runBarAction({ do: 'volume', step: 1 }, a.deps)).toEqual({ ok: false, msg: 'No camera', stay: true })
  })

  test('the last photo skips videos', async () => {
    const a = fake()
    expect((await runBarAction({ do: 'lastPhoto' }, a.deps)).ok).toBe(true)
    expect(a.calls.at(-1)).toEqual(['savePhoto', 'ph'])
  })

  test('the clipboard link opens on the phone; plain text does not', async () => {
    const a = fake()
    await runBarAction({ do: 'clipLink' }, a.deps)
    expect(a.calls).toEqual([['sendLink', 'https://example.org/a']])
    const b = fake({ readClipboard: async () => 'hello there' })
    expect((await runBarAction({ do: 'clipLink' }, b.deps)).msg).toBe('The clipboard has no link')
  })

  test('the Finder selection is sent, and nothing selected says so', async () => {
    const a = fake()
    await runBarAction({ do: 'sendFinder' }, a.deps)
    expect(a.calls).toEqual([['sendPaths', ['/Users/me/a.pdf']]])
    expect((await runBarAction({ do: 'sendFinder' }, fake({ finderSelection: async () => [] }).deps)).msg).toBe('Nothing is selected in Finder')
  })

  test('tasks, spends and habits go through the phone lists', async () => {
    const a = fake()
    await runBarAction({ do: 'task', text: 'milk', date: '2026-12-13' }, a.deps)
    await runBarAction({ do: 'spend', amount: 250, note: 'lunch' }, a.deps)
    await runBarAction({ do: 'habit', id: 'h1' }, a.deps)
    expect(a.calls).toEqual([
      ['request', 'sync.upsert', { kind: 'tasks', item: { text: 'milk', date: '2026-12-13' } }],
      ['request', 'sync.upsert', { kind: 'spends', item: { amount: 250, note: 'lunch' } }],
      ['request', 'sync.upsert', { kind: 'habits', item: { id: 'h1', doneToday: true } }],
    ])
  })

  test('notes, tasks and chats open in CalmOS', async () => {
    const a = fake()
    await runBarAction({ do: 'list', kind: 'notes' }, a.deps)
    await runBarAction({ do: 'chat' }, a.deps)
    expect(a.calls).toEqual([
      ['main', 'lists', { type: 'listShow', kind: 'notes' }],
      ['main', 'chats', { type: 'chatOpen', chatId: undefined }],
    ])
  })
})

describe('a notification from the history', () => {
  const notif = (key: string, time: number) => ({ key, pkg: 'com.chat', title: 'Sam', text: 'hi', time }) as Notif
  const action = { do: 'notif' as const, phoneId: 'p1', pkg: 'com.chat', title: 'Sam', time: 1000, search: 'sam' }

  test('opens on the phone while the phone still shows it', async () => {
    const a = fake({}, { notifications: [notif('old', 50_000), notif('k', 1500)] })
    await runBarAction(action, a.deps)
    expect(a.calls).toEqual([['openNotif', 'p1', 'k']])
  })

  test('otherwise opens History on what was typed', async () => {
    const a = fake({}, { connected: false })
    await runBarAction(action, a.deps)
    expect(a.calls).toEqual([['main', 'notifications', { type: 'historyShow', text: 'sam' }]])
  })
})
