import { describe, expect, test } from 'bun:test'
import type { Notif } from '../src/shared/protocol'
import { SeenNotifications } from '../src/main/seen'

const notif = (fields: Partial<Notif> = {}): Notif => ({
  key: '0|com.application.zomato|7|null|10174',
  pkg: 'com.application.zomato',
  appName: 'Zomato',
  title: 'Order delivered',
  text: 'Enjoy your meal!',
  time: 1,
  canReply: false,
  actions: [],
  silent: false,
  ...fields,
})

describe('seen notifications', () => {
  test('a re-post of the same notification is announced once, even after it was dismissed', () => {
    const seen = new SeenNotifications()
    expect(seen.first('phone', notif({ time: 1 }))).toBe(true)
    expect(seen.first('phone', notif({ time: 2 }))).toBe(false)
    expect(seen.first('phone', notif({ time: 3 }))).toBe(false)
  })

  test('changed text or a new chat message counts as new', () => {
    const seen = new SeenNotifications()
    const chat = (text: string, time: number) => notif({ key: 'wa', text, messages: [{ sender: 'Asha', text, time }] })
    expect(seen.first('phone', chat('ok', 10))).toBe(true)
    expect(seen.first('phone', chat('ok', 20))).toBe(true)
    expect(seen.first('phone', chat('ok', 20))).toBe(false)
    expect(seen.first('phone', notif({ text: 'Rate your order' }))).toBe(true)
  })

  test('what was announced before a restart stays quiet after it', () => {
    let saved: string[] = []
    const before = new SeenNotifications([], (ids) => (saved = ids))
    expect(before.first('phone', notif())).toBe(true)
    expect(JSON.stringify(saved)).not.toContain('Order delivered')

    const after = new SeenNotifications(saved)
    expect(after.first('phone', notif({ time: 99 }))).toBe(false)
    expect(after.first('phone', notif({ text: 'Rate your order' }))).toBe(true)
  })

  test('each phone is tracked on its own', () => {
    const seen = new SeenNotifications()
    expect(seen.first('phone-a', notif())).toBe(true)
    expect(seen.first('phone-b', notif())).toBe(true)
  })
})
