import { describe, expect, test } from 'bun:test'
import { safeLocale } from '../src/shared/locale'
import { clockFormat } from '../src/main/traymenu'

describe('safeLocale', () => {
  test('drops the ICU region override macOS adds', () => {
    expect(safeLocale('en-US@rg=inzzzz')).toBe('en-US')
    expect(safeLocale('en_US@rg=inzzzz')).toBe('en-US')
  })

  test('turns POSIX locales into tags', () => {
    expect(safeLocale('en_IN.UTF-8')).toBe('en-IN')
    expect(safeLocale('de_DE.UTF-8@euro')).toBe('de-DE')
    expect(safeLocale('C')).toBeUndefined()
    expect(safeLocale('POSIX')).toBeUndefined()
  })

  test('keeps good tags', () => {
    expect(safeLocale('en-GB')).toBe('en-GB')
    expect(safeLocale('zh-Hant-TW')).toBe('zh-Hant-TW')
    expect(safeLocale('en-us')).toBe('en-US')
  })

  test('empty and garbage fall back to the default', () => {
    expect(safeLocale('')).toBeUndefined()
    expect(safeLocale('   ')).toBeUndefined()
    expect(safeLocale(undefined)).toBeUndefined()
    expect(safeLocale(null)).toBeUndefined()
    expect(safeLocale('!!not a locale!!')).toBeUndefined()
    expect(safeLocale('en-US-x')).toBeUndefined()
    expect(safeLocale('@rg=inzzzz')).toBeUndefined()
  })

  test('whatever it returns, Intl takes', () => {
    for (const tag of ['en-US@rg=inzzzz', 'en_IN.UTF-8', '', 'garbage!!', 'x', '12345']) {
      expect(() => new Intl.DateTimeFormat(safeLocale(tag))).not.toThrow()
    }
  })
})

describe('clockFormat with a system locale', () => {
  const at = new Date(2026, 11, 13, 16, 15).getTime()

  test('a macOS region override formats instead of throwing', () => {
    expect(() => clockFormat('en-US@rg=inzzzz', false)).not.toThrow()
    expect(clockFormat('en-US@rg=inzzzz', false)(at)).toBe('4:15 PM')
    expect(clockFormat('en-US@rg=inzzzz', true)(at)).toBe('16:15')
  })

  test('garbage still gives a time', () => {
    expect(clockFormat('!!not a locale!!', true)(at)).toBe('16:15')
  })
})
