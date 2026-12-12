import { afterAll, describe, expect, mock, test } from 'bun:test'
import { createHash } from 'node:crypto'
import { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import type { CachedAnswer } from '../src/shared/bridge'

let userData = ''
mock.module('electron', () => ({ app: { getPath: () => userData } }))
const { DiskCache } = await import('../src/main/cache')

const made: string[] = []
afterAll(() => made.forEach((dir) => rmSync(dir, { recursive: true, force: true })))

function fresh() {
  userData = mkdtempSync(join(tmpdir(), 'calmos-cache-'))
  made.push(userData)
  return new DiskCache()
}
const answersFile = (phoneId: string) =>
  join(userData, 'phone-cache', createHash('sha1').update(phoneId).digest('hex').slice(0, 16), 'answers.json')

describe('kept answers on disk', () => {
  test('a saved answer comes back in the next run', async () => {
    const cache = fresh()
    cache.keepAnswer('p1', 'sms.threads', { limit: 60 }, { threads: [] })
    cache.keepAnswer('p1', 'battery' as never, {}, { level: 1 })
    expect(await cache.allAnswers(['p1'])).toHaveLength(1)
    await cache.save()
    const next = new DiskCache()
    const [answer] = await next.allAnswers(['p1'])
    expect(answer).toMatchObject({ phoneId: 'p1', t: 'sms.threads', params: { limit: 60 }, data: { threads: [] } })
    expect(readdirSync(join(answersFile('p1'), '..'))).toEqual(['answers.json'])
  })

  test('reads a file written by an earlier version', async () => {
    fresh()
    mkdirSync(join(answersFile('p1'), '..'), { recursive: true })
    const old: CachedAnswer[] = [
      { phoneId: 'p1', t: 'apps.list', params: {}, data: { apps: [{ pkg: 'a', label: 'A' }] }, at: 1 },
      { phoneId: 'p1', t: 'chats.list', params: {}, data: { chats: [] }, at: 2 },
    ]
    writeFileSync(answersFile('p1'), JSON.stringify(old))
    const cache = new DiskCache()
    expect(await cache.allAnswers(['p1'])).toEqual(old)
    // A new answer keeps the old ones, in the same format.
    cache.keepAnswer('p1', 'files.roots', {}, { roots: [] })
    await cache.save()
    const written = JSON.parse(readFileSync(answersFile('p1'), 'utf8'))
    expect(written.map((a: { t: string }) => a.t)).toEqual(['apps.list', 'chats.list', 'files.roots'])
  })

  test('an answer kept before the file is read joins what is on disk', async () => {
    fresh()
    mkdirSync(join(answersFile('p1'), '..'), { recursive: true })
    writeFileSync(answersFile('p1'), JSON.stringify([{ phoneId: 'p1', t: 'apps.list', params: {}, data: { apps: [] }, at: 1 }]))
    const cache = new DiskCache()
    cache.keepAnswer('p1', 'chats.list', {}, { chats: [] })
    expect((await cache.allAnswers(['p1'])).map((a) => a.t)).toEqual(['apps.list', 'chats.list'])
  })

  test('the same answer again is not written again', async () => {
    const cache = fresh()
    await cache.allAnswers(['p1'])
    cache.keepAnswer('p1', 'apps.list', {}, { apps: [] })
    await cache.save()
    rmSync(answersFile('p1'))
    cache.keepAnswer('p1', 'apps.list', {}, { apps: [] })
    await cache.save()
    expect(existsSync(answersFile('p1'))).toBe(false)
    cache.keepAnswer('p1', 'apps.list', {}, { apps: [{ pkg: 'b', label: 'B' }] })
    await cache.save()
    expect(existsSync(answersFile('p1'))).toBe(true)
  })

  test('a write still running loses to a quit flush and to a clear', async () => {
    const cache = fresh()
    await cache.allAnswers(['p1'])
    cache.keepAnswer('p1', 'apps.list', {}, { apps: [] })
    const saving = cache.save()
    cache.keepAnswer('p1', 'apps.list', {}, { apps: [{ pkg: 'new', label: 'New' }] })
    cache.flush()
    await saving
    expect(JSON.parse(readFileSync(answersFile('p1'), 'utf8'))[0].data).toEqual({ apps: [{ pkg: 'new', label: 'New' }] })
    expect(readdirSync(join(answersFile('p1'), '..'))).toEqual(['answers.json'])

    cache.keepAnswer('p1', 'chats.list', {}, { chats: [] })
    const again = cache.save()
    cache.clear()
    await again
    expect(existsSync(answersFile('p1'))).toBe(false)
    expect(await cache.allAnswers(['p1'])).toEqual([])
  })

  test('the file is the format earlier versions read: a JSON array of whole answers', async () => {
    const cache = fresh()
    await cache.allAnswers(['p1'])
    cache.keepAnswer('p1', 'sms.threads', { limit: 60 }, { threads: [{ threadId: 't', snippet: 'héllo "quoted" 👋' }] })
    cache.keepAnswer('p1', 'files.roots', {}, { roots: [] })
    await cache.save()
    const text = readFileSync(answersFile('p1'), 'utf8')
    expect(text).not.toContain('\n')
    const written = JSON.parse(text) as CachedAnswer[]
    expect(written).toEqual(await cache.allAnswers(['p1']))
    expect(written[0]).toMatchObject({ phoneId: 'p1', t: 'sms.threads', params: { limit: 60 }, data: { threads: [{ threadId: 't', snippet: 'héllo "quoted" 👋' }] } })
    expect(typeof written[0].at).toBe('number')
  })

  test('an answer read from disk, given again unchanged, is not written again', async () => {
    fresh()
    mkdirSync(join(answersFile('p1'), '..'), { recursive: true })
    writeFileSync(answersFile('p1'), JSON.stringify([{ phoneId: 'p1', t: 'apps.list', params: {}, data: { apps: [{ pkg: 'a', label: 'A' }] }, at: 1 }]))
    const cache = new DiskCache()
    await cache.allAnswers(['p1'])
    rmSync(answersFile('p1'))
    cache.keepAnswer('p1', 'apps.list', {}, { apps: [{ pkg: 'a', label: 'A' }] })
    await cache.save()
    expect(existsSync(answersFile('p1'))).toBe(false)
  })

  test('keeping an answer does its work after the reply has gone, and still lands', async () => {
    const cache = fresh()
    await cache.allAnswers(['p1'])
    cache.keepAnswer('p1', 'apps.list', {}, { apps: [] })
    await new Promise((resolve) => setImmediate(resolve))
    expect((await cache.allAnswers(['p1'])).map((a) => a.t)).toEqual(['apps.list'])
  })

  test('a background write still running at quit is finished by the flush', async () => {
    const cache = fresh()
    await cache.allAnswers(['p1'])
    cache.keepAnswer('p1', 'apps.list', {}, { apps: [{ pkg: 'a', label: 'A' }] })
    const saving = cache.save()
    // Nothing changed since: the flush still writes, on this thread, what the running write was going to.
    cache.flush()
    expect(JSON.parse(readFileSync(answersFile('p1'), 'utf8'))[0].data).toEqual({ apps: [{ pkg: 'a', label: 'A' }] })
    await saving
    expect(readdirSync(join(answersFile('p1'), '..'))).toEqual(['answers.json'])
  })

  test('a broken file starts empty', async () => {
    fresh()
    mkdirSync(join(answersFile('p1'), '..'), { recursive: true })
    writeFileSync(answersFile('p1'), '{not json')
    expect(await new DiskCache().allAnswers(['p1'])).toEqual([])
  })
})
