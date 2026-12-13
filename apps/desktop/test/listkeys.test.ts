import { describe, expect, test } from 'bun:test'
import { enterAction, isFindKey, keyAfter, stepKey } from '../src/shared/listkeys'

describe('list keys', () => {
  const keys = ['a', 'b', 'c']

  test('arrows step through and stop at the ends', () => {
    expect(stepKey(keys, 'a', 1)).toBe('b')
    expect(stepKey(keys, 'c', 1)).toBe('c')
    expect(stepKey(keys, 'a', -1)).toBe('a')
    expect(stepKey(keys, 'b', -1)).toBe('a')
  })

  test('with nothing picked, down takes the first and up the last', () => {
    expect(stepKey(keys, null, 1)).toBe('a')
    expect(stepKey(keys, null, -1)).toBe('c')
    expect(stepKey(keys, 'gone', 1)).toBe('a')
    expect(stepKey([], null, 1)).toBeNull()
  })

  test('after a dismissal the next one is picked, else the one before', () => {
    expect(keyAfter(keys, 'b')).toBe('c')
    expect(keyAfter(keys, 'c')).toBe('b')
    expect(keyAfter(['a'], 'a')).toBeNull()
  })

  test('Enter opens here first, then on the phone, then the link, then a reply', () => {
    expect(enterAction({ app: true, phone: true, link: true, reply: true })).toBe('app')
    expect(enterAction({ app: false, phone: true, link: true, reply: true })).toBe('phone')
    expect(enterAction({ app: false, phone: false, link: true, reply: true })).toBe('link')
    expect(enterAction({ app: false, phone: false, link: false, reply: true })).toBe('reply')
    expect(enterAction({ app: false, phone: false, link: false, reply: false })).toBeNull()
  })

  test('find is Cmd F on a Mac and Ctrl F elsewhere', () => {
    const key = (fields: Partial<{ key: string; metaKey: boolean; ctrlKey: boolean; altKey: boolean; shiftKey: boolean }>) => ({
      key: 'f',
      metaKey: false,
      ctrlKey: false,
      altKey: false,
      shiftKey: false,
      ...fields,
    })
    expect(isFindKey(key({ metaKey: true }), true)).toBe(true)
    expect(isFindKey(key({ ctrlKey: true }), true)).toBe(false)
    expect(isFindKey(key({ ctrlKey: true }), false)).toBe(true)
    expect(isFindKey(key({ metaKey: true, shiftKey: true }), true)).toBe(false)
    expect(isFindKey(key({ key: 'F', metaKey: true }), true)).toBe(true)
    expect(isFindKey(key({ key: 'g', metaKey: true }), true)).toBe(false)
  })
})
