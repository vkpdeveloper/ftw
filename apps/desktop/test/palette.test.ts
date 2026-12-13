import { describe, expect, test } from 'bun:test'
import { changeMemory, cleanMemory, emptyMemory, MATCH, Palette, PaletteIndex, PIN_PICKS, prefixKey, prune, recency, type PaletteEntry, type PaletteMemory } from '../src/shared/palette'

const NOW = Date.UTC(2026, 11, 13, 12)

const row = (id: string, title: string, more: Partial<PaletteEntry<null>> = {}): PaletteEntry<null> => ({ id, kind: 'app', title, onPhone: false, data: null, ...more })

const APPS = [
  row('app:wa', 'WhatsApp'),
  row('app:ig', 'Instagram'),
  row('app:yt', 'YouTube'),
  row('app:maps', 'Maps'),
  row('app:mail', 'Mail'),
  row('app:music', 'Music'),
  row('app:settings', 'Settings'),
  row('cmd:dnd', 'Do not disturb on', { kind: 'command', keywords: 'dnd quiet focus' }),
  row('cmd:ring', 'Ring my phone', { kind: 'command', keywords: 'find locate lost' }),
  row('n:1', 'Mail from Sam', { kind: 'notification' }),
]

function search(text: string, memory: PaletteMemory = emptyMemory(), phoneHere = true, entries = APPS) {
  const index = new PaletteIndex<null>()
  index.build(entries)
  return index.search(text, { memory, now: NOW, phoneHere })
}
const ids = (text: string, memory?: PaletteMemory, phoneHere?: boolean) => search(text, memory, phoneHere).map((r) => r.entry.id)

describe('matching', () => {
  test('an exact word beats a prefix', () => {
    const top = search('mail')
    expect(top[0].entry.id).toBe('app:mail')
    expect(top[0].score).toBeGreaterThan(top.find((r) => r.entry.id === 'n:1')!.score)
  })

  test('a prefix finds the word', () => {
    expect(ids('insta')[0]).toBe('app:ig')
    expect(ids('set')[0]).toBe('app:settings')
  })

  test('initials of the title, and of a joined name', () => {
    expect(ids('dnd')).toContain('cmd:dnd')
    expect(ids('ig')[0]).toBe('app:ig')
    expect(ids('yt')[0]).toBe('app:yt')
    expect(ids('wa')[0]).toBe('app:wa')
  })

  test('one or two typos are forgiven', () => {
    expect(ids('instgram')[0]).toBe('app:ig')
    expect(ids('whatsap')[0]).toBe('app:wa')
    expect(ids('youtbe')[0]).toBe('app:yt')
    expect(search('instgram')[0].close).toBe(true)
  })

  test('keywords match too', () => {
    expect(ids('locate')[0]).toBe('cmd:ring')
    expect(ids('quiet')[0]).toBe('cmd:dnd')
  })

  test('every word has to match somewhere', () => {
    expect(ids('ring phone')[0]).toBe('cmd:ring')
    expect(ids('ring zebra')).toEqual([])
  })

  test('nothing for nothing', () => {
    expect(ids('')).toEqual([])
    expect(ids('qqqqqq')).toEqual([])
  })

  test('the match steps are ordered', () => {
    expect(MATCH.exact).toBeGreaterThan(MATCH.prefix)
    expect(MATCH.prefix).toBeGreaterThan(MATCH.initials)
    expect(MATCH.initials).toBeGreaterThan(MATCH.typo1)
    expect(MATCH.typo1).toBeGreaterThan(MATCH.typo2)
  })
})

describe('ranking', () => {
  test('kind weight: an app before a notification on the same match', () => {
    const entries = [row('n:x', 'Maps', { kind: 'notification' }), row('app:maps', 'Maps')]
    expect(search('maps', emptyMemory(), true, entries).map((r) => r.entry.id)).toEqual(['app:maps', 'n:x'])
  })

  test('picks for a prefix lift that row', () => {
    let memory = emptyMemory()
    expect(ids('m', memory).indexOf('app:music')).toBeGreaterThan(0)
    memory = changeMemory(memory, { t: 'pick', id: 'app:music', prefix: 'm', at: NOW - 1000 })
    expect(ids('m', memory)[0]).toBe('app:music')
  })

  test(`${PIN_PICKS} picks for the same prefix pin the row first for it`, () => {
    let memory = emptyMemory()
    for (let i = 0; i < PIN_PICKS; i++) memory = changeMemory(memory, { t: 'pick', id: 'n:1', prefix: 'ma', at: NOW - i * 1000 })
    expect(ids('ma', memory)[0]).toBe('n:1')
    // Only for that prefix.
    expect(ids('mail', memory)[0]).toBe('app:mail')
  })

  test('recency decays with time', () => {
    const fresh = changeMemory(emptyMemory(), { t: 'pick', id: 'a', prefix: 'x', at: NOW })
    const old = changeMemory(emptyMemory(), { t: 'pick', id: 'a', prefix: 'x', at: NOW - 60 * 24 * 3600_000 })
    expect(recency(fresh, 'a', 'x', NOW)).toBeGreaterThan(recency(old, 'a', 'x', NOW))
    expect(recency(emptyMemory(), 'a', 'x', NOW)).toBe(1)
  })

  test('rows that need the phone sink while it is away', () => {
    const entries = [row('app:maps', 'Maps', { onPhone: true }), row('page:maps', 'Maps', { kind: 'page', onPhone: false })]
    expect(search('maps', emptyMemory(), true, entries)[0].entry.id).toBe('app:maps')
    expect(search('maps', emptyMemory(), false, entries)[0].entry.id).toBe('page:maps')
  })

  test('hidden rows never show', () => {
    const memory = changeMemory(emptyMemory(), { t: 'hide', id: 'app:mail' })
    expect(ids('mail', memory)).not.toContain('app:mail')
  })

  test('the limit keeps the best', () => {
    const many = Array.from({ length: 100 }, (_, i) => row(`r${i}`, `Note ${i}`))
    const index = new PaletteIndex<null>()
    index.build(many)
    expect(index.search('note', { memory: emptyMemory(), now: NOW, phoneHere: true, limit: 7 })).toHaveLength(7)
  })
})

describe('the palette and its providers', () => {
  test('rows made from the text merge in by score, and duplicates keep the first', () => {
    const palette = new Palette<null>(
      [{ id: 'a', entries: () => [row('app:maps', 'Maps'), row('app:maps', 'Maps again')] }],
      [{ id: 'calc', rows: (text) => (text === 'maps' ? [row('q:calc', '42', { kind: 'calc', score: 50 })] : []) }],
    )
    palette.rebuild()
    expect(palette.index.size).toBe(1)
    expect(palette.find('app:maps')?.title).toBe('Maps')
    expect(palette.query('maps', { memory: emptyMemory(), now: NOW, phoneHere: true }).map((r) => r.entry.id)).toEqual(['q:calc', 'app:maps'])
  })

  test('a provider can be added without touching the others', () => {
    let contacts: PaletteEntry<null>[] = []
    const palette = new Palette<null>([
      { id: 'apps', entries: () => [row('app:maps', 'Maps')] },
      { id: 'contacts', entries: () => contacts },
    ])
    palette.rebuild()
    expect(palette.query('sam', { memory: emptyMemory(), now: NOW, phoneHere: true })).toEqual([])
    contacts = [row('contact:1', 'Sam Lee', { kind: 'contact' })]
    palette.rebuild()
    expect(palette.query('sam', { memory: emptyMemory(), now: NOW, phoneHere: true })[0].entry.id).toBe('contact:1')
  })
})

describe('memory', () => {
  test('picks keep a recent list, newest first, without repeats', () => {
    let memory = emptyMemory()
    memory = changeMemory(memory, { t: 'pick', id: 'a', prefix: '', at: 1 })
    memory = changeMemory(memory, { t: 'pick', id: 'b', prefix: '', at: 2 })
    memory = changeMemory(memory, { t: 'pick', id: 'a', prefix: '', at: 3 })
    expect(memory.recent.map((r) => r.id)).toEqual(['a', 'b'])
  })

  test('rows made from the text are not remembered', () => {
    const memory = changeMemory(emptyMemory(), { t: 'pick', id: 'q:calc', prefix: '2+2', at: 1 })
    expect(memory.recent).toEqual([])
    expect(JSON.stringify(memory)).not.toContain('2+2')
  })

  test('pin, unpin, hide and clear', () => {
    let memory = changeMemory(emptyMemory(), { t: 'pin', id: 'a', on: true })
    memory = changeMemory(memory, { t: 'pin', id: 'b', on: true })
    expect(memory.pins).toEqual(['a', 'b'])
    memory = changeMemory(memory, { t: 'pin', id: 'a', on: false })
    expect(memory.pins).toEqual(['b'])
    memory = changeMemory(memory, { t: 'hide', id: 'b' })
    expect(memory.hidden).toEqual(['b'])
    expect(memory.pins).toEqual([])
    expect(changeMemory(memory, { t: 'clear' })).toEqual(emptyMemory())
  })

  test('old picks are dropped', () => {
    const memory = changeMemory(emptyMemory(), { t: 'pick', id: 'a', prefix: 'x', at: NOW - 200 * 24 * 3600_000 })
    const pruned = prune(memory, NOW)
    expect(pruned.recent).toEqual([])
    expect(Object.keys(pruned.all)).toEqual([])
  })

  test('memory from disk is checked', () => {
    expect(cleanMemory(null)).toEqual(emptyMemory())
    expect(cleanMemory({ pins: ['a', 3], hidden: 'x', recent: [{ id: 'a', at: 1 }, { id: 2 }] })).toMatchObject({ pins: ['a'], hidden: [], recent: [{ id: 'a', at: 1 }] })
  })

  test('the prefix key is folded and short', () => {
    expect(prefixKey('  Café   Noir ')).toBe('cafe noir')
    expect(prefixKey('x'.repeat(100)).length).toBeLessThanOrEqual(32)
  })
})
