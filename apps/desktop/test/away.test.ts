import { describe, expect, test } from 'bun:test'
import { arrivedSince, awayKeepsLine, TEXT_APPS, welcomeLine } from '../src/shared/home'
import { dialReport, thingsToCheck } from '../src/shared/routes'
import { cleanHeldSend, heldText, neverSent, NOT_CONNECTED, Outbox, type Held } from '../src/shared/outbox'
import { accessName, callErrorWords, phoneErrorWords } from '../src/shared/phoneerrors'
import { inCorner, isCorner, nearestCorner } from '../src/main/placement'
import { BACK_AFTER_MS, backFrom } from '../src/main/notices'
import type { Notif } from '../src/shared/protocol'

const seen = (lan: boolean, tailscale = false) => ({ lan, tailscale, usb: false })

describe('things to check while away', () => {
  const ctx = { tailscaleHere: true, phoneOnTailnet: false }

  test('nothing to say before a dial', () => {
    expect(thingsToCheck(null, ctx)).toBeNull()
  })

  test('nothing found asks to open CalmOS on the phone', () => {
    const report = dialReport([{ path: 'lan', outcome: 'no_answer' }], seen(false), 1)
    expect(thingsToCheck(report, ctx)).toBe('Open CalmOS on the phone once; some phones stop apps in the background. Connect to computers must be on.')
  })

  test('seen on the Wi-Fi but silent says CalmOS is not answering', () => {
    const report = dialReport([{ path: 'lan', outcome: 'no_answer' }], seen(true), 1)
    expect(thingsToCheck(report, ctx)).toMatch(/^The phone is on this Wi.Fi but CalmOS isn't answering/)
  })

  test('online on Tailscale but silent says so', () => {
    const report = dialReport([{ path: 'tailscale', outcome: 'no_answer' }], seen(false, true), 1)
    expect(thingsToCheck(report, ctx)).toMatch(/^The phone is on Tailscale/)
  })

  test('Tailscale stopped here, for a phone known there', () => {
    const report = dialReport([], seen(false), 1)
    expect(thingsToCheck(report, { tailscaleHere: false, phoneOnTailnet: true })).toBe('Start Tailscale here to reach the phone away from home.')
    // A phone never reached over Tailscale gets the general line.
    expect(thingsToCheck(report, { tailscaleHere: false, phoneOnTailnet: false })).toMatch(/^Open CalmOS on the phone once/)
  })

  test('a handshake that did not finish comes first', () => {
    const report = dialReport([{ path: 'lan', outcome: 'not_finished' }], seen(true), 1)
    expect(thingsToCheck(report, ctx)).toMatch(/pair it again/)
  })
})

describe('while the phone is away', () => {
  test('texts only from a phone that shares them', () => {
    expect(awayKeepsLine(['sms', 'calls'])).toBe('Your last texts, calls, photos and lists stay readable.')
    expect(awayKeepsLine(['calls'])).toBe('Your last calls, photos and lists stay readable.')
    // No hello yet this run: the build decides.
    expect(awayKeepsLine([])).toBe('Your last texts, calls, photos and lists stay readable.')
    expect(awayKeepsLine([], ['texts', 'calllog'])).toBe('Your last calls, photos and lists stay readable.')
    expect(awayKeepsLine(['sms'], ['texts'])).toBe('Your last calls, photos and lists stay readable.')
  })
})

describe('welcome back', () => {
  const notif = (key: string, time: number, more: Partial<Notif> = {}) => ({ key, time, pkg: 'app', appName: 'App', title: '', text: '', ...more }) as Notif

  test('counts what came in after the phone went away, as Home shows them', () => {
    const items = [
      notif('a', 50),
      notif('b', 150),
      notif('c', 160, { silent: true }),
      notif('d', 170, { dndSilenced: true }),
      notif('e', 180, { pkg: 'com.google.android.apps.messaging' }),
      notif('f', 190),
    ]
    expect(arrivedSince(items, 100, TEXT_APPS)).toBe(2)
  })

  test('the line', () => {
    expect(welcomeLine(0, 'Nord')).toBeNull()
    expect(welcomeLine(1, 'Nord')).toBe('Welcome back. 1 thing came in while Nord was away.')
    expect(welcomeLine(3, 'Nord')).toBe('Welcome back. 3 things came in while Nord was away.')
  })

  test('only after a long away while this computer was awake', () => {
    const now = 10 * BACK_AFTER_MS
    const base = { justPaired: false, quietBefore: 0, now }
    expect(backFrom({ ...base, awaySince: null })).toBeNull()
    expect(backFrom({ ...base, awaySince: now - 5 * 60_000 })).toBeNull()
    expect(backFrom({ ...base, awaySince: now - BACK_AFTER_MS })).toBe(now - BACK_AFTER_MS)
    expect(backFrom({ ...base, awaySince: now - BACK_AFTER_MS, quietBefore: now - 1000 })).toBeNull()
    expect(backFrom({ ...base, awaySince: now - BACK_AFTER_MS, justPaired: true })).toBeNull()
  })
})

describe('replies that wait for the phone', () => {
  const held = (id: string, phoneId = 'p'): Held => ({ id, phoneId, at: 0, t: 'notif.reply', params: { key: 'k', text: `hi ${id}` } })

  test('only a send that surely never went waits', () => {
    expect(neverSent('failed', NOT_CONNECTED)).toBe(true)
    expect(neverSent('failed', 'Phone disconnected')).toBe(false)
    expect(neverSent('failed', 'The phone did not answer')).toBe(false)
    expect(neverSent('denied', NOT_CONNECTED)).toBe(false)
  })

  test('taken once, oldest first, so nothing goes twice', () => {
    const box = new Outbox()
    box.add(held('1'))
    box.add(held('2', 'other'))
    box.add(held('3'))
    expect(box.take('p').map((h) => h.id)).toEqual(['1', '3'])
    expect(box.take('p')).toEqual([])
    expect(box.list('other').map((h) => h.id)).toEqual(['2'])
  })

  test('put back ahead of newer ones when the phone dropped again', () => {
    const box = new Outbox()
    box.add(held('1'))
    box.add(held('2'))
    const due = box.take('p')
    box.add(held('3'))
    box.putBack(due.slice(1))
    expect(box.list('p').map((h) => h.id)).toEqual(['2', '3'])
  })

  test('let go before it went, and forgotten with its phone', () => {
    const box = new Outbox()
    box.add(held('1'))
    box.add(held('2'))
    expect(box.drop('1')).toBe(true)
    expect(box.drop('1')).toBe(false)
    box.forget('p')
    expect(box.list('p')).toEqual([])
  })

  test('only replies and texts with words are taken from a window', () => {
    expect(cleanHeldSend({ t: 'notif.reply', params: { key: 'k', text: 'hi' } })).toEqual({ t: 'notif.reply', params: { key: 'k', text: 'hi' } })
    expect(cleanHeldSend({ t: 'sms.send', params: { address: '+1', body: 'yo' } })).toEqual({ t: 'sms.send', params: { address: '+1', body: 'yo' } })
    expect(cleanHeldSend({ t: 'sms.send', params: { address: '+1', body: '  ' } })).toBeNull()
    expect(cleanHeldSend({ t: 'find.ring', params: { on: true } })).toBeNull()
    expect(cleanHeldSend(null)).toBeNull()
    expect(heldText({ t: 'sms.send', params: { address: '+1', body: 'yo' } })).toBe('yo')
  })
})

describe('phone errors in plain words', () => {
  test('a switch off for this computer names it as the phone does', () => {
    expect(accessName('notif.reply')).toBe('Notifications')
    expect(accessName('assistant.ask')).toBe('Assistant and chats')
    const words = phoneErrorWords('denied', 'Turned off for this computer in Settings > Computers on the phone', 'app.open', 'Nord')
    expect(words.text).toBe('Turn on Open apps for this computer in CalmOS on the phone')
    expect(words.detail).toBe('The phone said: Turned off for this computer in Settings > Computers on the phone')
  })

  test('away and cut off sends say what to do', () => {
    expect(phoneErrorWords('failed', NOT_CONNECTED, 'notif.reply', 'Nord')).toEqual({ text: "Nord is away. Try again once it's back", detail: null })
    expect(phoneErrorWords('failed', 'Phone disconnected', 'notif.reply', 'Nord').text).toBe('Nord stopped answering. Check the phone before trying again')
  })

  test('bare codes get a sentence, raw words go to details', () => {
    expect(phoneErrorWords('not_found', 'Not found', null, 'Nord')).toEqual({ text: "That's no longer on the phone", detail: 'The phone said: Not found' })
    expect(phoneErrorWords('unsupported', 'Not on this phone', null, 'Nord').text).toMatch(/Updating CalmOS/)
    expect(phoneErrorWords('denied', 'denied', null, 'Nord').text).toBe('Allow this for CalmOS on the phone first')
    expect(phoneErrorWords('failed', '', null, 'Nord').text).toBe("The phone couldn't do that. Try again")
  })

  test("the phone's own sentences pass through", () => {
    expect(phoneErrorWords('not_found', 'That notification is gone', 'notif.reply', 'Nord')).toEqual({ text: 'That notification is gone', detail: null })
    expect(phoneErrorWords('denied', 'Turn on Do Not Disturb access for CalmOS', 'dnd.set', 'Nord').detail).toBeNull()
  })

  test('the call card', () => {
    expect(callErrorWords('call.answer', 'denied', 'Calls are off in Settings > Computers', 'Nord')).toBe("Couldn't answer. Allow calls for CalmOS on the phone.")
    expect(callErrorWords('call.decline', 'unsupported', 'Needs Android 9', 'Nord')).toBe("Couldn't decline. This needs Android 9 or newer on the phone.")
    expect(callErrorWords('call.answer', 'not_found', 'Nothing is ringing', 'Nord')).toBe('The call already stopped ringing.')
  })
})

describe('the call card remembers its corner', () => {
  const area = { x: 0, y: 25, width: 1440, height: 875 }

  test('the corner nearest where it was dragged', () => {
    expect(nearestCorner({ x: 1060, y: 40, width: 364, height: 128 }, area)).toBe('top-right')
    expect(nearestCorner({ x: 20, y: 700, width: 364, height: 128 }, area)).toBe('bottom-left')
  })

  test('placed in that corner on the display with the pointer', () => {
    expect(inCorner(area, 364, 128, 'top-right', 16)).toEqual({ x: 1060, y: 41 })
    expect(inCorner(area, 364, 128, 'bottom-left', 16)).toEqual({ x: 16, y: 756 })
    const other = { x: 1440, y: 0, width: 1920, height: 1080 }
    expect(inCorner(other, 364, 128, 'top-left', 16)).toEqual({ x: 1456, y: 16 })
  })

  test('only a known corner is read back', () => {
    expect(isCorner('top-left')).toBe(true)
    expect(isCorner('middle')).toBe(false)
    expect(isCorner(undefined)).toBe(false)
  })
})
