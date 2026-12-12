import { afterAll, describe, expect, test } from 'bun:test'
import { existsSync, mkdtempSync, readdirSync, readFileSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { JsonSaver } from '../src/main/jsonsaver'

const made: string[] = []
afterAll(() => made.forEach((dir) => rmSync(dir, { recursive: true, force: true })))

function setup(delayMs = 20) {
  const dir = mkdtempSync(join(tmpdir(), 'calmos-json-'))
  made.push(dir)
  const path = join(dir, 'sync-cache.json')
  const value: Record<string, unknown> = {}
  let reads = 0
  const saver = new JsonSaver(
    () => path,
    () => (reads++, value),
    delayMs,
  )
  return { dir, path, value, saver, reads: () => reads, read: () => JSON.parse(readFileSync(path, 'utf8')) as unknown }
}
const wait = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms))

describe('json written in the background', () => {
  test('changes in a row become one compact write, after a moment, not at once', async () => {
    const { path, value, saver, reads, read } = setup()
    for (const kind of ['tasks', 'notes', 'habits', 'spends']) {
      value[kind] = { items: [{ id: kind }], at: 1 }
      saver.later()
    }
    expect(existsSync(path)).toBe(false)
    await wait(60)
    await saver.save()
    expect(reads()).toBe(1)
    expect(read()).toEqual(value)
    // Compact: no indentation, and still plain JSON for an older version to read.
    expect(readFileSync(path, 'utf8')).not.toContain('\n')
  })

  test('nothing changed, nothing written', async () => {
    const { path, saver, reads } = setup()
    await saver.save()
    saver.flush()
    expect(existsSync(path)).toBe(false)
    expect(reads()).toBe(0)
  })

  test('a quit flush writes what waits, on the spot', () => {
    const { value, saver, read } = setup(10_000)
    value.p1 = { tasks: { items: [], at: 2 } }
    saver.later()
    saver.flush()
    expect(read()).toEqual({ p1: { tasks: { items: [], at: 2 } } })
  })

  test('a quit flush finishes a background write still running', async () => {
    const { dir, value, saver, read } = setup()
    value.a = 1
    saver.later()
    const saving = saver.save()
    saver.flush()
    expect(read()).toEqual({ a: 1 })
    await saving
    expect(read()).toEqual({ a: 1 })
    expect(readdirSync(dir)).toEqual(['sync-cache.json'])
  })

  test('a background write that ends after the quit flush does not undo it', async () => {
    const { dir, value, saver, read } = setup()
    value.a = 1
    saver.later()
    const saving = saver.save()
    value.a = 2
    saver.later()
    saver.flush()
    await saving
    expect(read()).toEqual({ a: 2 })
    expect(readdirSync(dir)).toEqual(['sync-cache.json'])
  })

  test('a newer write wins over an older one that ends later', async () => {
    const { dir, value, saver, read } = setup()
    value.n = 1
    saver.later()
    const first = saver.save()
    value.n = 2
    saver.later()
    const second = saver.save()
    await Promise.all([first, second])
    expect(read()).toEqual({ n: 2 })
    expect(readdirSync(dir)).toEqual(['sync-cache.json'])
  })
})
