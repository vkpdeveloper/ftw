import { describe, expect, test } from 'bun:test'
import { bannerLife, bannersDue, cleanMuted, mutedList, noticeShows, withMuted } from '../src/shared/banners'

describe('banner time', () => {
  test('seconds become a life in ms; 0 stays until closed', () => {
    expect(bannerLife(4)).toBe(4000)
    expect(bannerLife(10)).toBe(10_000)
    expect(bannerLife(0)).toBeNull()
  })

  test('due banners go, the next end is the soonest of the rest', () => {
    const list = [
      { id: 'a', at: 0, life: 3000 },
      { id: 'b', at: 1000, life: 6000 },
      { id: 'c', at: 0, life: null },
      { id: 'd', at: 2000, life: 4000 },
    ]
    expect(bannersDue(list, 3000)).toEqual({ gone: ['a'], next: 6000 })
    expect(bannersDue(list, 7000)).toEqual({ gone: ['a', 'b', 'd'], next: null })
  })

  test('banners kept until dismissed never come due', () => {
    expect(bannersDue([{ id: 'a', at: 0, life: null }], 1e12)).toEqual({ gone: [], next: null })
  })
})

describe('own notices and the pause', () => {
  test('answers to something just done always show; news waits out a pause', () => {
    expect(noticeShows('answer', true)).toBe(true)
    expect(noticeShows('news', true)).toBe(false)
    expect(noticeShows('news', false)).toBe(true)
  })
})

describe('muted apps', () => {
  test('muting and unmuting keeps the others', () => {
    const one = withMuted({}, 'com.whatsapp', 'WhatsApp', true)
    const two = withMuted(one, 'com.slack', 'Slack', true)
    expect(two).toEqual({ 'com.whatsapp': 'WhatsApp', 'com.slack': 'Slack' })
    expect(withMuted(two, 'com.whatsapp', '', false)).toEqual({ 'com.slack': 'Slack' })
    expect(one).toEqual({ 'com.whatsapp': 'WhatsApp' })
  })

  test('an app with no name is listed by its package', () => {
    expect(withMuted({}, 'com.example', '', true)).toEqual({ 'com.example': 'com.example' })
  })

  test('only string pairs are kept from a stored list', () => {
    expect(cleanMuted({ 'com.a': 'A', 'com.b': 3, 'com.c': '' })).toEqual({ 'com.a': 'A', 'com.c': 'com.c' })
    expect(cleanMuted(['com.a'])).toEqual({})
    expect(cleanMuted(null)).toEqual({})
  })

  test('Settings lists them by name', () => {
    expect(mutedList({ 'com.z': 'Zomato', 'com.a': 'Amazon' }).map((a) => a.name)).toEqual(['Amazon', 'Zomato'])
  })
})
