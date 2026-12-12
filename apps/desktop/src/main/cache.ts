import { app } from 'electron'
import { createHash } from 'node:crypto'
import { existsSync, mkdirSync, readFileSync, renameSync, rmSync, writeFileSync } from 'node:fs'
import { readdir, readFile, stat, writeFile } from 'node:fs/promises'
import { join } from 'node:path'
import type { CachedAnswer } from '../shared/bridge'
import type { ImageKind } from '../shared/items'
import type { RequestType } from '../shared/protocol'

/** Phone answers worth keeping between runs: the lists screens open with. */
export const KEPT_ANSWERS = new Set<RequestType>([
  'apps.list',
  'files.roots',
  'files.list',
  'photos.recent',
  'sms.threads',
  'sms.messages',
  'calllog.list',
  'chats.list',
  'chats.get',
  'screentime.days',
])

/** Answers kept per phone; the ones used longest ago go first. */
const MAX_ANSWERS = 200
const SAVE_DELAY_MS = 1500

/**
 * What CalmOS keeps from the phone between runs, under userData/cache: the
 * last answer to each list request, and small images (photo and chat
 * thumbnails, app icons). Screens open on the last copy and only ask the
 * phone for what is new. Settings shows the size and can clear it.
 */
export class DiskCache {
  // Not "cache": on macOS and Windows that is the same folder as Chromium's own "Cache".
  private readonly dir = join(app.getPath('userData'), 'phone-cache')
  private readonly answers = new Map<string, Map<string, CachedAnswer>>()
  private readonly dirty = new Set<string>()
  private saveTimer: ReturnType<typeof setTimeout> | null = null
  private readonly images = new Map<string, Promise<Buffer | null>>()

  private phoneDir(phoneId: string) {
    return join(this.dir, createHash('sha1').update(phoneId).digest('hex').slice(0, 16))
  }

  private answersOf(phoneId: string): Map<string, CachedAnswer> {
    let map = this.answers.get(phoneId)
    if (map) return map
    map = new Map()
    try {
      const list = JSON.parse(readFileSync(join(this.phoneDir(phoneId), 'answers.json'), 'utf8')) as CachedAnswer[]
      for (const a of list) map.set(answerKey(a.t, a.params), a)
    } catch {
      // Nothing kept yet.
    }
    this.answers.set(phoneId, map)
    return map
  }

  /** Every kept answer for these phones, for the main window to start from. */
  allAnswers(phoneIds: string[]): CachedAnswer[] {
    return phoneIds.flatMap((id) => [...this.answersOf(id).values()])
  }

  keepAnswer(phoneId: string, t: RequestType, params: unknown, data: unknown) {
    // A slice asked with `after` is merged into its whole list in the window; kept alone it would only push others out.
    if (!KEPT_ANSWERS.has(t) || (params as { after?: unknown } | undefined)?.after !== undefined) return
    const map = this.answersOf(phoneId)
    const key = answerKey(t, params)
    // Re-inserting moves it to the end, so the map stays in order of use.
    map.delete(key)
    map.set(key, { phoneId, t, params, data, at: Date.now() })
    while (map.size > MAX_ANSWERS) map.delete(map.keys().next().value!)
    this.dirty.add(phoneId)
    this.saveTimer ??= setTimeout(() => this.flush(), SAVE_DELAY_MS)
  }

  /** Writes changed answer files now; also runs on quit. */
  flush() {
    if (this.saveTimer) clearTimeout(this.saveTimer)
    this.saveTimer = null
    for (const phoneId of this.dirty) {
      const map = this.answers.get(phoneId)
      if (!map) continue
      const folder = this.phoneDir(phoneId)
      mkdirSync(folder, { recursive: true })
      const path = join(folder, 'answers.json')
      writeFileSync(`${path}.tmp`, JSON.stringify([...map.values()]))
      renameSync(`${path}.tmp`, path)
    }
    this.dirty.clear()
  }

  /**
   * A small image from disk, else from [fetch] and then kept. Concurrent asks
   * for one image share a fetch; a failed fetch is not kept, so it is tried
   * again next time.
   */
  image(phoneId: string, kind: ImageKind, id: string, fetch: () => Promise<Buffer | null>): Promise<Buffer | null> {
    const path = join(this.phoneDir(phoneId), 'img', `${kind}-${createHash('sha1').update(id).digest('hex')}`)
    const running = this.images.get(path)
    if (running) return running
    const job = (async () => {
      try {
        return await readFile(path)
      } catch {
        // Not kept yet.
      }
      const bytes = await fetch().catch(() => null)
      if (bytes?.length) {
        mkdirSync(join(this.phoneDir(phoneId), 'img'), { recursive: true })
        await writeFile(path, bytes).catch(() => {})
      }
      return bytes
    })().finally(() => this.images.delete(path))
    this.images.set(path, job)
    return job
  }

  /** Bytes on disk. */
  async size(): Promise<number> {
    const walk = async (dir: string): Promise<number> => {
      const items = await readdir(dir, { withFileTypes: true }).catch(() => [])
      let total = 0
      for (const item of items) {
        const path = join(dir, item.name)
        total += item.isDirectory() ? await walk(path) : await stat(path).then((s) => s.size, () => 0)
      }
      return total
    }
    return walk(this.dir)
  }

  clear() {
    if (this.saveTimer) clearTimeout(this.saveTimer)
    this.saveTimer = null
    this.dirty.clear()
    this.answers.clear()
    rmSync(this.dir, { recursive: true, force: true })
  }

  /** An unpaired phone leaves nothing behind. */
  dropPhone(phoneId: string) {
    this.answers.delete(phoneId)
    this.dirty.delete(phoneId)
    const folder = this.phoneDir(phoneId)
    if (existsSync(folder)) rmSync(folder, { recursive: true, force: true })
  }
}

/** Matches the renderer's cache key, so a kept answer lands where the screen looks for it. */
export const answerKey = (t: RequestType, params: unknown) => `${t}\n${JSON.stringify(params)}`
