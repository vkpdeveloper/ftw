import { describe, expect, test } from 'bun:test'
import { TOMORROW_HOUR, clockFormat, pauseEnd, savedPause, screenLabel, trayMenu, trayStatus, untilLabel, type TrayItem, type TrayPhone, type TrayState } from '../src/main/traymenu'
import { phoneChoices } from '../src/shared/pairing'

const clock = clockFormat('en-US', false)
// Today at 3:15 PM in this computer's own time zone.
const now = new Date(2026, 11, 13, 15, 15).getTime()

function phone(over: Partial<TrayPhone> = {}): TrayPhone {
  return {
    name: 'Pixel 9',
    connected: true,
    battery: 82,
    path: 'lan',
    device: true,
    deep: true,
    camera: true,
    ringer: 'normal',
    deepActive: false,
    deepEndsAt: null,
    code: null,
    recent: [],
    ...over,
  }
}

function state(over: Partial<TrayState> = {}): TrayState {
  return {
    phone: phone(),
    phones: [],
    dnd: false,
    pausedUntil: 0,
    mirror: { open: false, live: false, recording: false, front: false },
    update: { label: 'Check for updates', enabled: true },
    now,
    clock,
    ...over,
  }
}

const labels = (items: TrayItem[]) => items.map((item) => (item.type === 'separator' ? '—' : item.label))
const find = (items: TrayItem[], label: string) => items.find((item) => item.label === label)
const starting = (items: TrayItem[], start: string) => items.find((item) => item.label?.startsWith(start))

describe('the tray with no phone paired', () => {
  test('is short and offers pairing', () => {
    expect(labels(trayMenu(state({ phone: null })))).toEqual(['No phone paired', '—', 'Pair a phone…', 'Open CalmOS', '—', 'Check for updates', 'Quit CalmOS'])
  })

  test('greys only its status line', () => {
    const off = trayMenu(state({ phone: null })).filter((item) => item.enabled === false)
    expect(off.map((item) => item.label)).toEqual(['No phone paired'])
  })
})

describe('the Phone picker', () => {
  const two = phoneChoices(
    [
      { id: 'a', name: 'Pixel 9', connected: true },
      { id: 'b', name: 'Nord 6', connected: false },
    ],
    'a',
  )

  test('is left out with one phone', () => {
    const one = phoneChoices([{ id: 'a', name: 'Pixel 9', connected: true }], 'a')
    expect(find(trayMenu(state({ phones: one })), 'Phone')).toBeUndefined()
    expect(find(trayMenu(state({ phones: [{ id: 'a', label: 'Pixel 9', checked: true }] })), 'Phone')).toBeUndefined()
  })

  test('sits under the status line with each phone, the one in use ticked', () => {
    const items = trayMenu(state({ phones: two }))
    expect(labels(items).slice(0, 3)).toEqual(['Pixel 9 · 82% · Wi-Fi', 'Phone', '—'])
    expect(items[1].submenu).toEqual([
      { label: 'Pixel 9', type: 'radio', checked: true, action: { kind: 'choosePhone', id: 'a' } },
      { label: 'Nord 6, away', type: 'radio', checked: false, action: { kind: 'choosePhone', id: 'b' } },
    ])
  })

  test('stays while the phone in use is away, above a fresh code', () => {
    const items = trayMenu(state({ phone: phone({ connected: false, code: '123456' }), phones: two }))
    expect(labels(items).slice(0, 3)).toEqual(['Pixel 9 is away, trying again…', 'Phone', 'Copy code 123456'])
  })
})

describe('the tray with a phone here', () => {
  test('groups what it does, as proposed', () => {
    expect(labels(trayMenu(state()))).toEqual([
      'Pixel 9 · 82% · Wi-Fi',
      '—',
      'Search or ask…',
      'Show phone screen',
      '—',
      'Ringer',
      'Do not disturb',
      'Start deep mode',
      'Pause notifications',
      '—',
      'Send clipboard to phone',
      'Take a photo with the phone',
      'Find my phone',
      '—',
      'Open CalmOS',
      'Settings…',
      'Check for updates',
      'Quit CalmOS',
    ])
  })

  test('shows a fresh code under the status line, with its shortcut', () => {
    const items = trayMenu(state({ phone: phone({ code: '123456' }) }))
    expect(items[1]).toEqual({ label: 'Copy code 123456', action: { kind: 'copyCode' }, shortcut: 'copyCode' })
  })

  test('puts the shortcuts beside the items that have them', () => {
    const items = trayMenu(state())
    expect(find(items, 'Search or ask…')?.shortcut).toBe('ask')
    expect(find(items, 'Show phone screen')?.shortcut).toBe('showScreen')
    expect(find(items, 'Do not disturb')?.shortcut).toBe('dnd')
    expect(find(items, 'Send clipboard to phone')?.shortcut).toBe('sendClipboard')
    expect(find(items, 'Find my phone')?.shortcut).toBe('findPhone')
  })

  test('the ringer is a submenu with the phone mode ticked', () => {
    const ringer = find(trayMenu(state({ phone: phone({ ringer: 'vibrate' }) })), 'Ringer')
    expect(ringer?.submenu?.map((item) => [item.label, item.checked])).toEqual([
      ['Ring', false],
      ['Vibrate', true],
      ['Silent', false],
    ])
  })

  test('offers every deep mode length', () => {
    const deep = find(trayMenu(state()), 'Start deep mode')
    expect(deep?.submenu?.map((item) => item.label)).toEqual(['25 min', '50 min', '90 min'])
    expect(deep?.submenu?.map((item) => item.action)).toEqual([
      { kind: 'deepStart', minutes: 25 },
      { kind: 'deepStart', minutes: 50 },
      { kind: 'deepStart', minutes: 90 },
    ])
  })

  test('running deep mode shows its end time and a way out', () => {
    const endsAt = new Date(2026, 11, 13, 16, 15).getTime()
    const items = trayMenu(state({ phone: phone({ deepActive: true, deepEndsAt: endsAt }) }))
    expect(find(items, 'Start deep mode')).toBeUndefined()
    expect(starting(items, 'Deep mode')).toEqual({ label: 'Deep mode until 4:15 PM · End', action: { kind: 'deepEnd' } })
  })

  test('deep mode with no end time still ends', () => {
    const items = trayMenu(state({ phone: phone({ deepActive: true }) }))
    expect(starting(items, 'Deep mode')?.label).toBe('Deep mode on · End')
  })

  test('pause offers an hour or until tomorrow', () => {
    const pause = find(trayMenu(state()), 'Pause notifications')
    expect(pause?.submenu?.map((item) => [item.label, item.action])).toEqual([
      ['1 hour', { kind: 'pause', length: 'hour' }],
      ['Until tomorrow', { kind: 'pause', length: 'tomorrow' }],
    ])
  })

  test('a pause shows when it ends, and resumes', () => {
    const items = trayMenu(state({ pausedUntil: now + 60 * 60_000 }))
    expect(find(items, 'Pause notifications')).toBeUndefined()
    expect(starting(items, 'Notifications paused')).toEqual({ label: 'Notifications paused until 4:15 PM · Resume', action: { kind: 'resume' }, shortcut: 'pause' })
  })

  test('a pause until tomorrow says so', () => {
    const items = trayMenu(state({ pausedUntil: pauseEnd('tomorrow', now) }))
    expect(starting(items, 'Notifications paused')?.label).toBe('Notifications paused until 8:00 AM tomorrow · Resume')
  })

  test('a pause that ran out is gone', () => {
    expect(find(trayMenu(state({ pausedUntil: now - 1 })), 'Pause notifications')).toBeDefined()
  })

  test('recent notifications show only when there are some', () => {
    expect(find(trayMenu(state()), 'Recent notifications')).toBeUndefined()
    const items = trayMenu(state({ phone: phone({ recent: [{ key: 'a', label: 'Messages: Sam' }] }) }))
    expect(find(items, 'Recent notifications')?.submenu).toEqual([{ label: 'Messages: Sam', action: { kind: 'notification', key: 'a' } }])
  })
})

describe('items that cannot work are hidden, not greyed', () => {
  test('nothing but the status line is ever greyed', () => {
    const all = [
      state(),
      state({ phone: phone({ connected: false }) }),
      state({ phone: phone({ device: false, deep: false, camera: false, ringer: null }) }),
      state({ mirror: { open: true, live: false, recording: false, front: false } }),
    ]
    for (const s of all) {
      const items = trayMenu(s)
      expect(items.filter((item) => item.enabled === false)).toEqual([items[0]])
    }
  })

  test('a phone without the camera, ringer or deep mode leaves them out', () => {
    const items = trayMenu(state({ phone: phone({ device: false, deep: false, camera: false, ringer: null }) }))
    for (const label of ['Ringer', 'Start deep mode', 'Take a photo with the phone']) expect(find(items, label)).toBeUndefined()
    // This computer keeps its own Do not disturb when the phone can't share its own.
    expect(find(items, 'Do not disturb on this computer')).toBeDefined()
  })
})

describe('the tray while the phone is away', () => {
  const away = () => trayMenu(state({ phone: phone({ connected: false, code: '123456', recent: [{ key: 'a', label: 'Messages: Sam' }] }) }))

  test('says it is trying again and keeps what works here', () => {
    expect(labels(away())).toEqual([
      'Pixel 9 is away, trying again…',
      'Copy code 123456',
      '—',
      'Search or ask…',
      '—',
      'Do not disturb on this computer',
      'Pause notifications',
      '—',
      'Recent notifications',
      '—',
      'Open CalmOS',
      'Settings…',
      'Check for updates',
      'Quit CalmOS',
    ])
  })

  test('keeps Do not disturb on, for this computer', () => {
    const dnd = find(trayMenu(state({ dnd: true, phone: phone({ connected: false }) })), 'Do not disturb on this computer')
    expect(dnd).toEqual({ label: 'Do not disturb on this computer', type: 'checkbox', checked: true, action: { kind: 'dnd' }, shortcut: 'dnd' })
  })

  test('an open phone screen window can still be brought back or closed', () => {
    const items = trayMenu(state({ phone: phone({ connected: false }), mirror: { open: true, live: false, recording: false, front: false } }))
    expect(find(items, 'Bring phone screen to front')).toBeDefined()
    expect(find(items, 'Stop showing phone screen')).toBeDefined()
  })
})

describe('the phone screen items', () => {
  test('say what a click does', () => {
    expect(screenLabel({ open: false, live: false, recording: false, front: false })).toBe('Show phone screen')
    expect(screenLabel({ open: true, live: true, recording: false, front: true })).toBe('Hide phone screen')
    expect(screenLabel({ open: true, live: true, recording: false, front: false })).toBe('Bring phone screen to front')
  })

  test('recording shows only while the picture comes in, or while it records', () => {
    const open = (live: boolean, recording: boolean) => labels(trayMenu(state({ mirror: { open: true, live, recording, front: true } })))
    expect(open(true, false)).toContain('Record phone screen')
    expect(open(false, false)).not.toContain('Record phone screen')
    expect(open(false, true)).toContain('Stop recording')
    expect(open(true, false)).toContain('Stop showing phone screen')
  })

  test('a closed window shows no recording or stop items', () => {
    const items = labels(trayMenu(state()))
    expect(items).not.toContain('Record phone screen')
    expect(items).not.toContain('Stop showing phone screen')
  })
})

describe('tray status', () => {
  test('leaves out what the phone has not said', () => {
    expect(trayStatus(phone({ battery: null, path: null }))).toBe('Pixel 9')
    expect(trayStatus(phone({ path: 'tailscale' }))).toBe('Pixel 9 · 82% · Tailscale')
    expect(trayStatus(phone({ path: 'usb' }))).toBe('Pixel 9 · 82% · USB')
  })
})

describe('pause times', () => {
  test('an hour from now', () => {
    expect(pauseEnd('hour', now)).toBe(now + 60 * 60_000)
  })

  test('until tomorrow is tomorrow morning', () => {
    const end = new Date(pauseEnd('tomorrow', now))
    expect(end.getDate()).toBe(14)
    expect(end.getHours()).toBe(TOMORROW_HOUR)
    expect(end.getMinutes()).toBe(0)
  })

  test('just after midnight, tomorrow is still the next day', () => {
    const late = new Date(2026, 11, 13, 0, 30).getTime()
    expect(new Date(pauseEnd('tomorrow', late)).getDate()).toBe(14)
  })

  test('a saved pause comes back only while it runs', () => {
    expect(savedPause(now + 1000, now)).toBe(now + 1000)
    expect(savedPause(now - 1000, now)).toBe(0)
    expect(savedPause('soon', now)).toBe(0)
    expect(savedPause(undefined, now)).toBe(0)
    expect(savedPause(Number.NaN, now)).toBe(0)
  })

  test('the end time reads in the system clock', () => {
    const end = new Date(2026, 11, 13, 16, 15).getTime()
    expect(untilLabel(end, now, clockFormat('en-US', false))).toBe('4:15 PM')
    expect(untilLabel(end, now, clockFormat('en-US', true))).toBe('16:15')
    expect(untilLabel(end, now, clockFormat('en-GB', false))).toBe('16:15')
  })
})
