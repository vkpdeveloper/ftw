import { describe, expect, test } from 'bun:test'
import {
  batteryLine,
  batteryLow,
  deepSpanMs,
  initialOf,
  needsRows,
  newNotifsLine,
  notifGroups,
  notifPreview,
  phoneStatusLine,
  routeLong,
  routeShort,
  TEXT_APPS,
  unreadTextsLine,
  unreadThreads,
} from '../src/shared/home'
import type { Notif, SmsThread } from '../src/shared/protocol'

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

  test('says how it is connected', () => {
    expect(phoneStatusLine(base)).toBe('Connected on the same Wi‑Fi, direct')
    expect(phoneStatusLine({ ...base, path: 'tailscale', relayed: true })).toBe('Connected over Tailscale, relayed')
    expect(phoneStatusLine({ ...base, path: 'usb' })).toBe('Connected by USB cable')
    expect(routeShort('tailscale')).toBe('Tailscale, direct')
    expect(routeLong(null)).toBe('Connected')
  })

  test('counts what needs you before deep mode', () => {
    expect(phoneStatusLine({ ...base, needs: 5, deepUntil: 9 })).toBe('Connected on the same Wi‑Fi, direct · 5 things need you')
    expect(phoneStatusLine({ ...base, needs: 1 })).toBe('Connected on the same Wi‑Fi, direct · 1 thing needs you')
    expect(phoneStatusLine({ ...base, deepUntil: 9 })).toBe('Connected on the same Wi‑Fi, direct · deep mode until @9')
  })

  test('says when the phone screen shows', () => {
    expect(phoneStatusLine({ ...base, sharing: true, needs: 3 })).toBe('Showing the phone screen · Same Wi‑Fi, direct')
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
    expect(unreadTextsLine(1)).toBe('1 unread text')
    expect(unreadTextsLine(2)).toBe('2 unread texts')
  })
})

describe('texts by person', () => {
  const thread = (over: Partial<SmsThread>): SmsThread => ({ threadId: over.threadId ?? 't', address: '1', snippet: '', time: 0, unread: false, ...over })
  test('only unread threads, newest first', () => {
    const list = unreadThreads([thread({ threadId: 'a', unread: true, time: 1 }), thread({ threadId: 'b', time: 9 }), thread({ threadId: 'c', unread: true, time: 5 })])
    expect(list.map((t) => t.threadId)).toEqual(['c', 'a'])
  })

  test('a badge letter, or # for a number', () => {
    expect(initialOf('riya')).toBe('R')
    expect(initialOf('+91 98000')).toBe('#')
    expect(initialOf('  émile')).toBe('É')
  })
})

test('needs you counts rows: a call, a code, the texts, each failed send, the notifications', () => {
  expect(needsRows({ call: true, code: true, unreadTexts: 2, failedSends: 1, notifGroups: 3 })).toBe(5)
  expect(needsRows({ call: false, code: false, unreadTexts: 0, failedSends: 0, notifGroups: 0 })).toBe(0)
  expect(needsRows({ call: false, code: false, unreadTexts: 0, failedSends: 2, notifGroups: 0 })).toBe(2)
})

test('deep mode takes the shortest usual length that holds what is left', () => {
  expect(deepSpanMs(18 * 60_000)).toBe(25 * 60_000)
  expect(deepSpanMs(40 * 60_000)).toBe(50 * 60_000)
  expect(deepSpanMs(80 * 60_000)).toBe(90 * 60_000)
  expect(deepSpanMs(120 * 60_000)).toBe(120 * 60_000)
  expect(deepSpanMs(-5)).toBe(25 * 60_000)
})
