import { describe, expect, test } from 'bun:test'
import type { Notif } from '../src/shared/protocol'
import { counterpartOf, groupByApp, imageDataUrl, linkIn, quickReplies, rich, siteOf } from '../src/shared/richnotif'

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

  test('pictures from the phone are PNG or JPEG base64 within 64 KB, nothing else', () => {
    expect(imageDataUrl('iVBORw0KGgoAAAA=')).toBe('data:image/png;base64,iVBORw0KGgoAAAA=')
    expect(imageDataUrl('/9j/4AAQ')).toBe('data:image/jpeg;base64,/9j/4AAQ')
    expect(imageDataUrl(btoa('<svg onload="alert(1)"/>'))).toBeNull()
    expect(imageDataUrl('/9j/"><img src=x onerror=alert(1)>')).toBeNull()
    expect(imageDataUrl(`/9j/${'A'.repeat(100_000)}`)).toBeNull()
    expect(imageDataUrl('')).toBeNull()
    expect(imageDataUrl(42)).toBeNull()
  })

  test('odd shapes from a phone are no links and no replies', () => {
    expect(linkIn(rich(notif({ text: 7 as unknown as string, messages: 'x' as unknown as Notif['messages'] })))).toBeNull()
    expect(quickReplies(rich(notif({ replies: 'Yes' })))).toEqual([])
    expect(quickReplies(rich(notif({ replies: ['Yes', 3] })))).toEqual(['Yes'])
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

  test('group ranking keeps source order within groups and stable order between equal newest times', () => {
    const items = [
      { pkg: 'a', time: 2, key: 'a1' },
      { pkg: 'b', time: 10, key: 'b1' },
      { pkg: 'c', time: 10, key: 'c1' },
      { pkg: 'a', time: 11, key: 'a2' },
      { pkg: 'b', time: 1, key: 'b2' },
    ]
    expect(groupByApp(items)).toEqual([
      { pkg: 'a', items: [items[0], items[3]] },
      { pkg: 'b', items: [items[1], items[4]] },
      { pkg: 'c', items: [items[2]] },
    ])
    expect(groupByApp([])).toEqual([])
  })
})
