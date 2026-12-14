import { describe, expect, test } from 'bun:test'
import {
  awayTick,
  batteryLine,
  batteryLow,
  deepDoneLine,
  deepSpanMs,
  followDeep,
  HOME_SHORT,
  HOME_THREE_COLUMNS,
  HOME_TINY,
  HOME_TWO_COLUMNS,
  homeLayout,
  initialOf,
  needsRows,
  newNotifsLine,
  notifGroups,
  notifPreview,
  phoneStatusLine,
  routeLong,
  routeShort,
  SLOWER_ROUTE_TIP,
  TEXT_APPS,
  WIFI,
} from '../src/shared/home'
import type { Notif } from '../src/shared/protocol'

const notif = (over: Partial<Notif>): Notif => ({
  key: over.key ?? Math.random().toString(36),
  pkg: 'com.app',
  appName: 'App',
  title: 'Title',
  text: 'Text',
  time: 0,
  canReply: false,
  actions: [],
  silent: false,
  ...over,
})

describe('battery', () => {
  test('low is 20% or under and not charging', () => {
    expect(batteryLow({ battery: 20, charging: false })).toBe(true)
    expect(batteryLow({ battery: 21, charging: false })).toBe(false)
    expect(batteryLow({ battery: 5, charging: true })).toBe(false)
    expect(batteryLow(null)).toBe(false)
  })

  test('the chip says charging, or not charging only when low', () => {
    expect(batteryLine({ battery: 82, charging: true })).toBe('Battery 82%, charging')
    expect(batteryLine({ battery: 14, charging: false })).toBe('Battery 14%, not charging')
    expect(batteryLine({ battery: 64, charging: false })).toBe('Battery 64%')
  })
})

describe('the phone card status line', () => {
  const clock = (t: number) => `@${t}`
  const base = { connected: true, path: 'lan' as const, now: 1_000_000, clock }

  test('says how it is connected, in plain route words', () => {
    expect(phoneStatusLine(base)).toBe('Connected on the same Wi-Fi')
    expect(phoneStatusLine({ ...base, path: 'tailscale' })).toBe('Connected over Tailscale')
    expect(phoneStatusLine({ ...base, path: 'tailscale', relayed: true })).toBe('Connected over Tailscale (slower route)')
    expect(phoneStatusLine({ ...base, path: 'usb' })).toBe('Connected by USB cable')
    expect(routeShort('tailscale')).toBe('Tailscale')
    expect(routeShort('tailscale', true)).toBe('Tailscale (slower route)')
    expect(routeLong(null)).toBe('Connected')
    for (const line of [routeShort('lan'), routeLong('lan'), routeLong('tailscale', true)]) {
      expect(line).not.toMatch(/direct|relayed/)
    }
    expect(SLOWER_ROUTE_TIP).toContain('lag')
  })

  test('counts what needs you before deep mode', () => {
    expect(phoneStatusLine({ ...base, needs: 5, deepUntil: 9 })).toBe('Connected on the same Wi-Fi · 5 things need you')
    expect(phoneStatusLine({ ...base, needs: 1 })).toBe('Connected on the same Wi-Fi · 1 thing needs you')
    expect(phoneStatusLine({ ...base, deepUntil: 9 })).toBe('Connected on the same Wi-Fi · deep mode until @9')
  })

  test('says when the phone screen shows', () => {
    expect(phoneStatusLine({ ...base, sharing: true, needs: 3 })).toBe('Showing the phone screen · Same Wi-Fi')
  })

  test('away: since when, and when it tries again', () => {
    const away = { ...base, connected: false, lastSeen: 500 }
    expect(phoneStatusLine({ ...away, nextTry: base.now + 7_200 })).toBe('Away since @500 · trying again in 8 s')
    expect(phoneStatusLine({ ...away, nextTry: null })).toBe('Away since @500 · trying now')
    expect(phoneStatusLine({ ...away, lastSeen: null, nextTry: base.now - 1 })).toBe('Away · trying now')
  })
})

describe('notification groups', () => {
  test('one group per app, newest group first, newest on top', () => {
    const groups = notifGroups([
      notif({ pkg: 'mail', appName: 'Mail', title: 'Old', time: 1 }),
      notif({ pkg: 'cal', appName: 'Calendar', title: 'Standup', time: 5 }),
      notif({ pkg: 'mail', appName: 'Mail', title: 'Invoice', time: 3 }),
    ])
    expect(groups.map((g) => [g.pkg, g.count, g.newest.title])).toEqual([
      ['cal', 1, 'Standup'],
      ['mail', 2, 'Invoice'],
    ])
  })

  test('texts stay off Home: a texting app is one of the hidden apps', () => {
    for (const pkg of ['com.google.android.apps.messaging', 'com.samsung.android.messaging', 'com.oneplus.mms']) expect(TEXT_APPS.has(pkg)).toBe(true)
    expect(notifGroups([notif({ pkg: 'com.google.android.apps.messaging' }), notif({ pkg: 'com.whatsapp' })], TEXT_APPS).map((g) => g.pkg)).toEqual(['com.whatsapp'])
  })

  test('silent, held by Do not disturb and hidden apps stay out', () => {
    const groups = notifGroups(
      [notif({ pkg: 'a', silent: true }), notif({ pkg: 'b', dndSilenced: true }), notif({ pkg: 'com.google.android.apps.messaging' }), notif({ pkg: 'c' })],
      TEXT_APPS,
    )
    expect(groups.map((g) => g.pkg)).toEqual(['c'])
  })

  test('reply goes to the newest one that takes a reply', () => {
    const [group] = notifGroups([notif({ key: 'old', canReply: true, time: 1 }), notif({ key: 'new', canReply: true, time: 2 }), notif({ key: 'top', time: 3 })])
    expect(group.newest.key).toBe('top')
    expect(group.replyTo?.key).toBe('new')
    expect(notifGroups([notif({})])[0].replyTo).toBeNull()
  })

  test('a conversation previews its last message', () => {
    expect(notifPreview({ title: 'Dev', text: '2 messages', messages: [{ sender: 'Dev', text: 'hi', time: 1 }, { sender: 'Dev', text: 'Still on for 6?', time: 2 }] })).toEqual({ title: 'Dev', text: 'Still on for 6?' })
    expect(notifPreview({ title: 'Mail', text: 'Invoice' })).toEqual({ title: 'Mail', text: 'Invoice' })
  })

  test('counts read plainly', () => {
    expect(newNotifsLine(1)).toBe('1 new notification')
    expect(newNotifsLine(7)).toBe('7 new notifications')
  })
})

test('a badge letter, or # for a number', () => {
  expect(initialOf('riya')).toBe('R')
  expect(initialOf('+91 98000')).toBe('#')
  expect(initialOf('  émile')).toBe('É')
})

test('needs you counts rows: a call, a code, each failed send, the notifications, and no texts', () => {
  expect(needsRows({ call: true, code: true, failedSends: 1, notifGroups: 3 })).toBe(4)
  expect(needsRows({ call: false, code: false, failedSends: 0, notifGroups: 0 })).toBe(0)
  expect(needsRows({ call: false, code: false, failedSends: 2, notifGroups: 0 })).toBe(2)
})

describe('Home fits its window', () => {
  // Home's box is the window under the 52 px title bar, less 2 x 24 px of side padding.
  const fit = (width: number, height: number) => homeLayout(width - 48, height - 52)

  test('a big window puts Needs you, Focus and Send and do side by side, roomy', () => {
    expect(fit(1866, 1000)).toEqual({ columns: 3, density: 'roomy' })
    expect(fit(1440, 900)).toEqual({ columns: 3, density: 'roomy' })
  })

  test('shorter windows pack tighter', () => {
    expect(fit(1280, 720)).toEqual({ columns: 3, density: 'short' })
    expect(fit(1024, 640)).toEqual({ columns: 2, density: 'tiny' })
    expect(fit(800, 600)).toEqual({ columns: 2, density: 'tiny' })
  })

  test('a narrow tile of a tiling window manager stacks into one column', () => {
    expect(fit(600, 1000)).toEqual({ columns: 1, density: 'roomy' })
  })

  test('the edges belong to the bigger layout', () => {
    expect(homeLayout(HOME_THREE_COLUMNS, HOME_SHORT).columns).toBe(3)
    expect(homeLayout(HOME_THREE_COLUMNS - 1, HOME_SHORT).columns).toBe(2)
    expect(homeLayout(HOME_TWO_COLUMNS, 900).columns).toBe(2)
    expect(homeLayout(HOME_TWO_COLUMNS - 1, 900).columns).toBe(1)
    expect(homeLayout(1000, HOME_SHORT).density).toBe('roomy')
    expect(homeLayout(1000, HOME_SHORT - 1).density).toBe('short')
    expect(homeLayout(1000, HOME_TINY).density).toBe('short')
    expect(homeLayout(1000, HOME_TINY - 1).density).toBe('tiny')
  })
})

test('deep mode takes the shortest usual length that holds what is left', () => {
  expect(deepSpanMs(18 * 60_000)).toBe(25 * 60_000)
  expect(deepSpanMs(40 * 60_000)).toBe(50 * 60_000)
  expect(deepSpanMs(80 * 60_000)).toBe(90 * 60_000)
  expect(deepSpanMs(120 * 60_000)).toBe(120 * 60_000)
  expect(deepSpanMs(-5)).toBe(25 * 60_000)
})

describe('a finished deep mode session', () => {
  const min = 60_000
  const t0 = new Date(2026, 11, 13, 9, 0).getTime()

  test('ends early on either device: the minutes it ran', () => {
    const { seen } = followDeep(null, { active: true, startedAt: t0, endsAt: t0 + 50 * min }, t0 + 1000)
    const { seen: after, done } = followDeep(seen, { active: false }, t0 + 32 * min)
    expect(after).toBeNull()
    expect(done).toEqual({ minutes: 32, at: t0 + 32 * min })
    expect(deepDoneLine(done!.minutes)).toBe('32 min of deep work.')
  })

  test('runs its full length: counted to its planned end', () => {
    const { seen } = followDeep(null, { active: true, startedAt: t0, endsAt: t0 + 50 * min }, t0)
    expect(followDeep(seen, { active: false }, t0 + 50 * min + 20_000).done?.minutes).toBe(50)
  })

  test('an older phone without startedAt, seen starting here: it began then', () => {
    const { seen } = followDeep(null, { active: true, endsAt: t0 + 50 * min }, t0)
    expect(seen?.startedAt).toBe(t0)
    const later = followDeep(seen, { active: true, endsAt: t0 + 50 * min }, t0 + 40 * min)
    expect(later.seen?.startedAt).toBe(t0)
    expect(followDeep(later.seen, { active: false }, t0 + 45 * min).done?.minutes).toBe(45)
  })

  test('an older phone without startedAt, found running on connect: no line', () => {
    // Its start can't be known, whether it looks just begun or midway (a 50 min
    // session joined halfway reads the same as a 25 min one just begun).
    for (const at of [t0 + 1 * min, t0 + 25 * min, t0 + 30 * min]) {
      const { seen } = followDeep(null, { active: true, endsAt: t0 + 50 * min }, at, false)
      expect(seen?.startedAt).toBeNull()
      expect(followDeep(seen, { active: false }, t0 + 40 * min).done).toBeNull()
    }
  })

  test('an older phone seen starting here: a usual length despite a slightly different clock', () => {
    // The phone's clock runs 1.5 min ahead, so its end reads 51.5 min away.
    const { seen } = followDeep(null, { active: true, endsAt: t0 + 51.5 * min }, t0)
    expect(seen?.endsAt).toBe(t0 + 50 * min)
    expect(followDeep(seen, { active: false }, t0 + 51 * min).done?.minutes).toBe(50)
  })

  test('a newer phone found running on connect: its own start', () => {
    const { seen } = followDeep(null, { active: true, startedAt: t0, endsAt: t0 + 50 * min }, t0 + 30 * min, false)
    expect(followDeep(seen, { active: false }, t0 + 40 * min).done?.minutes).toBe(40)
  })

  test("the phone's clock differs: minutes on this computer's clock", () => {
    const ahead = 7 * min
    // Seen starting here: it began now, whatever the phone's clock says.
    const { seen } = followDeep(null, { active: true, startedAt: t0 + ahead, endsAt: t0 + ahead + 50 * min }, t0)
    expect(seen?.startedAt).toBe(t0)
    expect(seen?.endsAt).toBe(t0 + 50 * min)
    const again = followDeep(seen, { active: true, startedAt: t0 + ahead, endsAt: t0 + ahead + 50 * min }, t0 + 10 * min)
    expect(again.seen?.startedAt).toBe(t0)
    expect(followDeep(again.seen, { active: false }, t0 + 32 * min).done?.minutes).toBe(32)
    // Ran its full length, ended on time on this clock: still fresh, counted to its planned length.
    expect(followDeep(again.seen, { active: false }, t0 + 51 * min).done?.minutes).toBe(50)
    // Found running on connect with the phone far behind: held within its planned length.
    const behind = followDeep(null, { active: true, startedAt: t0 - 3 * 60 * min, endsAt: t0 - 3 * 60 * min + 25 * min }, t0 + 10 * min, false)
    expect(behind.seen?.startedAt).toBe(t0 - 15 * min)
    expect(followDeep(behind.seen, { active: false }, t0 + 10 * min).done?.minutes).toBe(25)
  })

  test('a newer phone moves the end of the same session', () => {
    const { seen } = followDeep(null, { active: true, startedAt: t0, endsAt: t0 + 25 * min }, t0)
    const longer = followDeep(seen, { active: true, startedAt: t0, endsAt: t0 + 50 * min }, t0 + 20 * min)
    expect(longer.seen).toMatchObject({ startedAt: t0, endsAt: t0 + 50 * min })
    expect(followDeep(longer.seen, { active: false }, t0 + 50 * min).done?.minutes).toBe(50)
  })

  test('nothing for a session that ended long ago, under a minute, or was never seen', () => {
    const { seen } = followDeep(null, { active: true, startedAt: t0, endsAt: t0 + 25 * min }, t0)
    expect(followDeep(seen, { active: false }, t0 + 60 * min).done).toBeNull()
    expect(followDeep(seen, { active: false }, t0 + 20_000).done).toBeNull()
    expect(followDeep(null, { active: false }, t0).done).toBeNull()
    expect(followDeep(null, null, t0)).toEqual({ seen: null, done: null })
  })
})

describe('awayTick', () => {
  const now = 1_700_000_000_000
  test('each second only while counting down to the next try', () => {
    expect(awayTick(true, now + 5000, now)).toBe(1000)
    expect(awayTick(true, now, now)).toBe(60_000)
    expect(awayTick(true, null, now)).toBe(60_000)
    expect(awayTick(true, undefined, now)).toBe(60_000)
  })

  test('connected: as the caller asks, or not at all', () => {
    expect(awayTick(false, now + 5000, now)).toBeNull()
    expect(awayTick(false, now + 5000, now, 60_000)).toBe(60_000)
  })
})
