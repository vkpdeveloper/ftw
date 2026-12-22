import { describe, expect, test } from 'bun:test'
import { clashesOf, settle, type Named } from '../src/shared/clashes'
import { moveInto } from '../src/shared/filemove'
import type { PhoneEntry } from '../src/shared/protocol'

const file = (name: string, size = 1): Named & { from?: string } => ({ name, dir: false, size, modified: 0 })

describe('which names are taken', () => {
  test('whatever their case and however an accent is written', () => {
    const there = [file('Photo.JPG'), file('caf\u00e9.txt'), file('other')]
    expect(clashesOf([file('photo.jpg'), file('cafe\u0301.txt'), file('new')], there).map((c) => c.there.name)).toEqual(['Photo.JPG', 'caf\u00e9.txt'])
  })

  test('two that come with one name are asked about once', () => {
    const a = file('a')
    expect(clashesOf([a, file('A')], [file('a', 9)])).toEqual([{ coming: a, there: file('a', 9) }])
  })
})

describe('what the answers mean', () => {
  const a = file('a')
  const again = file('A', 2)
  const b = file('b')
  const free = file('free')
  const coming = [a, again, b, free]
  const clashes = clashesOf(coming, [file('a', 9), file('b', 9)])

  test('Skip leaves out all of that name', () => {
    expect(settle(coming, clashes, ['skip', 'keep'])).toEqual({ go: [b, free], replace: [] })
  })

  test('only the first of a name replaces, so the second can not replace the first', () => {
    const { go, replace } = settle(coming, clashes, ['replace', 'skip'])
    expect(go).toEqual([a, again, free])
    expect(replace).toEqual([a])
  })

  test('an answer that is missing keeps both', () => {
    expect(settle(coming, clashes, [])).toEqual({ go: coming, replace: [] })
  })
})

describe('moving on the phone', () => {
  const entry = (path: string): PhoneEntry => ({ name: path.split('/').pop()!, path, dir: false, size: 1, modified: 0 })

  /** A phone as a set of paths, with what went to its Trash. */
  function phone(paths: string[], broken: string[] = []) {
    const files = new Set(paths)
    const trash: string[] = []
    const asked: string[] = []
    const ask = async (t: string, params: { paths?: string[]; to?: string; path?: string; name?: string }) => {
      asked.push(t)
      if (broken.includes(t)) throw new Error('no')
      if (t === 'files.replace') {
        const target = `${params.path!.slice(0, params.path!.lastIndexOf('/'))}/${params.name}`
        if (files.delete(target)) trash.push(target)
        files.delete(params.path!)
        files.add(target)
        return { entry: entry(target) }
      }
      const entries = params.paths!.map((path) => {
        const name = path.split('/').pop()!
        let to = `${params.to}/${name}`
        for (let i = 1; files.has(to); i++) to = `${params.to}/${name} (${i})`
        files.delete(path)
        files.add(to)
        return entry(to)
      })
      return { entries, failed: 0 }
    }
    return { files, trash, asked, ask: ask as unknown as Parameters<typeof moveInto>[0] }
  }

  test('one that replaces ends up under the name, and the old one in the Trash', async () => {
    const p = phone(['/to/a', '/one/a', '/one/b', '/two/a'])
    const [a, b, other] = ['/one/a', '/one/b', '/two/a'].map(entry)
    const moved = await moveInto(p.ask, [a, b, other], '/to', [a])
    expect([...p.files].sort()).toEqual(['/to/a', '/to/a (1)', '/to/b'])
    expect(p.trash).toEqual(['/to/a'])
    expect(moved.kept).toBe(0)
    expect(moved.went).toEqual([
      { from: '/one/a', to: '/to/a' },
      { from: '/one/b', to: '/to/b' },
      { from: '/two/a', to: '/to/a (1)' },
    ])
  })

  test('a name that is free by now needs no replacing', async () => {
    const p = phone(['/one/a'])
    const a = entry('/one/a')
    await moveInto(p.ask, [a], '/to', [a])
    expect(p.asked).toEqual(['files.move'])
  })

  test('when the phone can not replace, both are there and it says so', async () => {
    const p = phone(['/to/a', '/one/a'], ['files.replace'])
    const a = entry('/one/a')
    const moved = await moveInto(p.ask, [a], '/to', [a])
    expect(moved).toMatchObject({ kept: 1, failed: 0 })
    expect([...p.files].sort()).toEqual(['/to/a', '/to/a (1)'])
  })

  test('nothing moved is an error', async () => {
    const p = phone(['/one/a'], ['files.move'])
    expect(moveInto(p.ask, [entry('/one/a')], '/to')).rejects.toThrow('no')
  })
})
