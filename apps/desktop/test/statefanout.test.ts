import { describe, expect, test } from 'bun:test'
import type { Snapshot } from '../src/shared/bridge'
import { snapshotWakeKey, StateFanout, type StateWindow } from '../src/main/statefanout'

class FakeWindow implements StateWindow {
  visible = true
  minimized = false
  destroyed = false
  got: unknown[] = []
  webContents = { send: (channel: string, snap: unknown) => channel === 'state' && this.got.push(snap) }
  isDestroyed = () => this.destroyed
  isVisible = () => this.visible
  isMinimized = () => this.minimized
}

type Snap = { n: number; key?: string }
const fanout = () => new StateFanout<Snap>((s) => s.key ?? '')

describe('state goes to windows on screen', () => {
  test('a visible window gets every snapshot', () => {
    const out = fanout()
    const win = new FakeWindow()
    out.send({ n: 1 }, [win])
    out.send({ n: 2 }, [win])
    expect(win.got).toEqual([{ n: 1 }, { n: 2 }])
  })

  test('a hidden window gets nothing while hidden, then the newest snapshot once on show', () => {
    const out = fanout()
    const win = new FakeWindow()
    out.read(win, { n: 0 })
    win.visible = false
    for (let n = 1; n <= 10; n++) out.send({ n }, [win])
    expect(win.got).toEqual([])
    expect(out.isBehind(win)).toBe(true)
    let asked = 0
    out.catchUp(win, () => (asked++, { n: 11 }))
    expect(win.got).toEqual([{ n: 11 }])
    expect(asked).toBe(1)
    // Show fires after the explicit catch-up before show(): the second call sends nothing.
    out.catchUp(win, () => (asked++, { n: 12 }))
    expect(win.got).toEqual([{ n: 11 }])
    expect(asked).toBe(1)
  })

  test('a window that missed nothing is not sent to, nor is the snapshot built, when it shows', () => {
    const out = fanout()
    const win = new FakeWindow()
    out.send({ n: 1 }, [win])
    win.visible = false
    let asked = 0
    out.catchUp(win, () => (asked++, { n: 2 }))
    expect(asked).toBe(0)
    expect(win.got).toEqual([{ n: 1 }])
  })

  test('a minimised window counts as out of sight and catches up on restore', () => {
    const out = fanout()
    const win = new FakeWindow()
    out.read(win, { n: 0 })
    win.minimized = true
    out.send({ n: 1 }, [win])
    expect(win.got).toEqual([])
    win.minimized = false
    out.catchUp(win, () => ({ n: 2 }))
    expect(win.got).toEqual([{ n: 2 }])
  })

  test('destroyed windows are skipped and never caught up', () => {
    const out = fanout()
    const win = new FakeWindow()
    win.destroyed = true
    out.send({ n: 1 }, [win])
    out.catchUp(win, () => ({ n: 2 }))
    expect(win.got).toEqual([])
  })

  test('a hidden window still gets a snapshot whose wake key moved, once per move', () => {
    const out = fanout()
    const win = new FakeWindow()
    out.read(win, { n: 0, key: 'away' })
    win.visible = false
    out.send({ n: 1, key: 'away' }, [win])
    out.send({ n: 2, key: 'connected' }, [win])
    out.send({ n: 3, key: 'connected' }, [win])
    expect(win.got).toEqual([{ n: 2, key: 'connected' }])
    expect(out.isBehind(win)).toBe(true)
  })

  test('visible and hidden windows in one send each get what they need', () => {
    const out = fanout()
    const main = new FakeWindow()
    const bar = new FakeWindow()
    const call = new FakeWindow()
    for (const win of [main, bar, call]) out.read(win, { n: 0 })
    bar.visible = false
    call.visible = false
    out.send({ n: 1 }, [main, bar, call])
    expect(main.got).toEqual([{ n: 1 }])
    expect(bar.got).toEqual([])
    expect(call.got).toEqual([])
    // The call card shows for a ring: it gets the state that has the call.
    out.catchUp(call, () => ({ n: 2 }))
    expect(call.got).toEqual([{ n: 2 }])
    expect(out.isBehind(bar)).toBe(true)
  })

  test('a window not yet read from is sent the first snapshot even while hidden', () => {
    const out = fanout()
    const win = new FakeWindow()
    win.visible = false
    out.send({ n: 1 }, [win])
    expect(win.got).toEqual([{ n: 1 }])
    out.send({ n: 2 }, [win])
    expect(win.got).toEqual([{ n: 1 }])
  })
})

describe('wake key', () => {
  const snap = (phone: Partial<NonNullable<Snapshot['phone']>> | null, phones = ['a']) =>
    ({ phones: phones.map((id) => ({ id })), phone, transfers: [] }) as unknown as Snapshot

  test('moves on connect, phone switch, features and unpairing', () => {
    const away = snapshotWakeKey(snap({ id: 'a', connected: false, features: [] }))
    const on = snapshotWakeKey(snap({ id: 'a', connected: true, features: ['sms'] }))
    const more = snapshotWakeKey(snap({ id: 'a', connected: true, features: ['sms', 'apps'] }))
    const other = snapshotWakeKey(snap({ id: 'b', connected: true, features: ['sms'] }, ['a', 'b']))
    const unpaired = snapshotWakeKey(snap(null, []))
    expect(new Set([away, on, more, other, unpaired]).size).toBe(5)
  })

  test('stays put for notifications, transfers, battery and media', () => {
    const base = snapshotWakeKey(snap({ id: 'a', connected: true, features: ['sms'] }))
    const busy = snapshotWakeKey({
      ...snap({ id: 'a', connected: true, features: ['sms'], notifications: [{ key: 'x' }] } as never),
      transfers: [{ id: 't', done: 5 }],
    } as unknown as Snapshot)
    expect(busy).toBe(base)
  })
})
