import { describe, expect, test } from 'bun:test'
import type { SyncItem, SyncKind } from '../src/shared/protocol'
import { knownNotes, listSync, mergeNotes } from '../src/shared/notesync'

const note = (id: string, text: string | undefined, rev?: string): SyncItem => ({
  id,
  updated: 1,
  ...(text === undefined ? {} : { text }),
  ...(rev === undefined ? {} : { rev }),
})

describe('knownNotes', () => {
  test('names only notes with a rev and their words', () => {
    expect(knownNotes([note('a.md', 'A', '1:1'), note('b.md', 'B'), note('c.md', undefined, '3:3')])).toEqual({ 'a.md': '1:1' })
  })

  test('nothing to name from an older phone or an empty cache', () => {
    expect(knownNotes([note('a.md', 'A')])).toBeNull()
    expect(knownNotes(undefined)).toBeNull()
    expect(knownNotes([])).toBeNull()
  })
})

describe('mergeNotes', () => {
  test('puts back the words of unchanged notes and keeps the phone order', () => {
    const cached = [note('a.md', 'old A', '1:1'), note('b.md', 'B', '2:2')]
    const merged = mergeNotes(cached, [note('c.md', 'new C', '9:9'), note('b.md', undefined, '2:2'), note('a.md', 'new A', '5:5')])
    expect(merged).toEqual([note('c.md', 'new C', '9:9'), note('b.md', 'B', '2:2'), note('a.md', 'new A', '5:5')])
  })

  test('a note the phone no longer lists is gone', () => {
    expect(mergeNotes([note('a.md', 'A', '1:1'), note('b.md', 'B', '2:2')], [note('a.md', undefined, '1:1')])).toEqual([note('a.md', 'A', '1:1')])
  })

  test('a whole list from an older phone replaces the cache', () => {
    const incoming = [note('a.md', 'A2'), note('d.md', 'D')]
    expect(mergeNotes([note('a.md', 'A', '1:1')], incoming)).toEqual(incoming)
  })

  test('words it cannot put back make it ask again', () => {
    expect(mergeNotes([], [note('a.md', undefined, '1:1')])).toBeNull()
    expect(mergeNotes([note('a.md', 'A', '1:1')], [note('a.md', undefined, '2:2')])).toBeNull()
    expect(mergeNotes([note('a.md', 'A', '1:1')], [note('a.md', undefined)])).toBeNull()
  })
})

describe('listSync', () => {
  const asked: unknown[] = []
  const phone = (...replies: (Record<string, unknown> | undefined)[]) => {
    asked.length = 0
    return async (params: unknown) => {
      asked.push(params)
      return replies.shift()
    }
  }

  test('other kinds are asked as before', async () => {
    const items = await listSync(phone({ items: [{ id: 't1' }, null, { id: 2 }] }), 'tasks', [note('x', 'X', '1:1')])
    expect(items).toEqual([{ id: 't1' }])
    expect(asked).toEqual([{ kind: 'tasks' }])
  })

  test('notes name what the computer has and merge the answer', async () => {
    const cached = [note('a.md', 'A', '1:1')]
    const items = await listSync(phone({ items: [note('a.md', undefined, '1:1'), note('b.md', 'B', '2:2')] }), 'notes', cached)
    expect(items).toEqual([note('a.md', 'A', '1:1'), note('b.md', 'B', '2:2')])
    expect(asked).toEqual([{ kind: 'notes', known: { 'a.md': '1:1' } }])
  })

  test('without a cache notes are asked as before', async () => {
    const items = await listSync(phone({ items: [note('a.md', 'A', '1:1')] }), 'notes', undefined)
    expect(items).toEqual([note('a.md', 'A', '1:1')])
    expect(asked).toEqual([{ kind: 'notes' }])
  })

  test('an answer it cannot merge is asked again whole', async () => {
    const kind: SyncKind = 'notes'
    const items = await listSync(phone({ items: [note('a.md', undefined, '7:7')] }, { items: [note('a.md', 'A7', '7:7')] }), kind, [note('a.md', 'A', '1:1')])
    expect(items).toEqual([note('a.md', 'A7', '7:7')])
    expect(asked).toEqual([{ kind: 'notes', known: { 'a.md': '1:1' } }, { kind: 'notes' }])
  })

  test('no list, no items', async () => {
    expect(await listSync(phone(undefined), 'notes', undefined)).toBeNull()
    expect(await listSync(phone({}), 'notes', [note('a.md', 'A', '1:1')])).toBeNull()
  })
})
