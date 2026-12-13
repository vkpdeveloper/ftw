import { describe, expect, test } from 'bun:test'
import { startPage } from '../src/shared/lastpage'

describe('the page the window opens on', () => {
  test('the page left last time', () => {
    expect(startPage(null, 'calls')).toBe('calls')
    expect(startPage(null, 'chats')).toBe('chats')
    expect(startPage(null, 'settings')).toBe('settings')
  })

  test('a page asked for in the address wins', () => {
    expect(startPage('notifications', 'calls')).toBe('notifications')
  })

  test('Home when nothing was kept or it no longer names a page', () => {
    expect(startPage(null, null)).toBe('home')
    expect(startPage(undefined, '')).toBe('home')
    expect(startPage(null, 'inbox')).toBe('home')
    expect(startPage('nowhere', 'photos')).toBe('photos')
  })
})
