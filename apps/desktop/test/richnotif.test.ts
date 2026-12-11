import { describe, expect, test } from 'bun:test'
import type { Notif } from '../src/shared/protocol'
import { counterpartOf, groupByApp, linkIn, quickReplies, rich, siteOf } from '../src/shared/richnotif'

const notif = (fields: Partial<Notif> & Record<string, unknown> = {}): Notif =>
  ({
    key: '0|com.whatsapp|1|null|10',
    pkg: 'com.whatsapp',
    appName: 'WhatsApp',
    title: 'Asha',
    text: 'See you at 6',
    time: 1,
    canReply: true,
    actions: [],
    silent: false,
    ...fields,
  }) as Notif

describe('rich notifications', () => {
  test('an app with a home on the computer gets one, a CalmOS page only when the phone offers it', () => {
    expect(counterpartOf(notif())?.name).toBe('WhatsApp')
    expect(counterpartOf(notif({ pkg: 'com.example.unknown' }))).toBeNull()
    expect(counterpartOf(notif({ pkg: 'com.google.android.apps.messaging' }))).toBeNull()
    expect(counterpartOf(notif({ pkg: 'com.google.android.apps.messaging' }), ['sms'])?.view).toBe('messages')
  })

  test('the first web link in the text, the title or the newest message', () => {
    expect(linkIn(rich(notif({ text: 'Look: https://example.com/a?b=1.' })))).toBe('https://example.com/a?b=1')
    expect(linkIn(rich(notif({ text: 'nothing here' })))).toBeNull()
    expect(linkIn(rich(notif({ text: 'ftp://example.com' })))).toBeNull()
    const messages = [
      { sender: 'A', text: 'old https://old.example', time: 1 },
      { sender: 'B', text: 'new (https://new.example/x)', time: 2 },
    ]
    expect(linkIn(rich(notif({ text: '', messages })))).toBe('https://new.example/x')
    expect(siteOf('https://www.example.com/x')).toBe('example.com')
  })

  test('quick replies only where the phone takes a reply, three at most', () => {
    expect(quickReplies(rich(notif({ replies: ['Yes', 'No', ' ', 'Maybe', 'Later'] })))).toEqual(['Yes', 'No', 'Maybe'])
    expect(quickReplies(rich(notif({ canReply: false, replies: ['Yes'] })))).toEqual([])
    expect(quickReplies(rich(notif()))).toEqual([])
  })

  test('the page groups by app, the app with the newest notification first', () => {
    const items = [
      { pkg: 'a', time: 5, key: '1' },
      { pkg: 'b', time: 9, key: '2' },
      { pkg: 'a', time: 3, key: '3' },
    ]
    const groups = groupByApp(items)
    expect(groups.map((g) => g.pkg)).toEqual(['b', 'a'])
    expect(groups[1].items.map((i) => i.key)).toEqual(['1', '3'])
  })
})
