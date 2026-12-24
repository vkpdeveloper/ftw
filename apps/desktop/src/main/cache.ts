import { app } from 'electron'
import { createHash } from 'node:crypto'
import { existsSync, mkdirSync, renameSync, rmSync, writeFileSync } from 'node:fs'
import { mkdir, readdir, readFile, rm, stat, writeFile } from 'node:fs/promises'
import { dirname, join } from 'node:path'
import type { CachedAnswer } from '../shared/bridge'
import type { ImageKind } from '../shared/items'
import type { RequestType } from '../shared/protocol'
import { limiter } from './pool'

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
  // The bar's contacts (main/barmirror.ts), while Search contacts from the bar is on.
  'contacts.list',
])

/** An answer as kept, with its data as JSON once worked out: worked out once, compared and written as is. */
interface Kept {
  answer: CachedAnswer
  json?: string
}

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
  private readonly answers = new Map<string, Map<string, Kept>>()
  /** Answers handed over but not yet kept: keeping waits until the reply is on its way to the window. */
  private queued: { phoneId: string; t: RequestType; params: unknown; data: unknown; at: number }[] = []
  private readonly loading = new Map<string, Promise<void>>()
  private readonly dirty = new Set<string>()
  /** Per phone, the newest write; an older write that ends later is dropped. */
  private readonly writes = new Map<string, number>()
  /** Per phone, the newest file text not yet on disk: a write still running is finished on quit. */
  private readonly unsaved = new Map<string, { path: string; text: string; write: number }>()
  private writeCount = 0
  private saveTimer: ReturnType<typeof setTimeout> | null = null
  private saving: Promise<void> = Promise.resolve()
  private readonly images = new Map<string, Promise<Buffer | null>>()
  private readonly fetchImage = limiter(4)
  private readonly fetchIcon = limiter(4)

  private phoneDir(phoneId: string) {
    return join(this.dir, createHash('sha1').update(phoneId).digest('hex').slice(0, 16))
  }

  /** Reads a phone's answers file once, off the main thread's critical path. */
  private loaded(phoneId: string): Promise<void> {
    if (this.answers.has(phoneId)) return Promise.resolve()
    const running = this.loading.get(phoneId)
    if (running) return running
    const job: Promise<void> = readFile(join(this.phoneDir(phoneId), 'answers.json'), 'utf8')
      .then((text) => JSON.parse(text) as unknown)
      .catch(() => [])
      .then((list) => {
        // Cleared or dropped while reading.
        if (this.loading.get(phoneId) !== job) return
        this.loading.delete(phoneId)
        const map = new Map<string, Kept>()
        if (Array.isArray(list)) for (const a of list as CachedAnswer[]) map.set(answerKey(a.t, a.params), { answer: a })
        this.answers.set(phoneId, map)
      })
    this.loading.set(phoneId, job)
    return job
  }

  /** Every kept answer for these phones, for the main window to start from. */
  async allAnswers(phoneIds: string[]): Promise<CachedAnswer[]> {
    this.keepQueued()
    await Promise.all(phoneIds.map((id) => this.loaded(id)))
    return phoneIds.flatMap((id) => [...(this.answers.get(id)?.values() ?? [])].map((kept) => kept.answer))
  }

  /**
   * Keeps a phone's answer. The work (its JSON, the compare with the last
   * copy) waits a turn, so the reply reaches the window first.
   */
  keepAnswer(phoneId: string, t: RequestType, params: unknown, data: unknown) {
    // A slice asked with `after` is merged into its whole list in the window; kept alone it would only push others out.
    if (!KEPT_ANSWERS.has(t) || (params as { after?: unknown } | undefined)?.after !== undefined) return
    // "Nothing changed since the list you hold" says nothing to keep.
    if ((data as { unchanged?: unknown } | undefined)?.unchanged === true) return
    if (!this.queued.length) setImmediate(() => this.keepQueued())
    this.queued.push({ phoneId, t, params, data, at: Date.now() })
  }

  private keepQueued() {
    for (const { phoneId, t, params, data, at } of this.queued.splice(0)) {
      const map = this.answers.get(phoneId)
      if (map) this.put(map, phoneId, t, params, data, at)
      else
        void this.loaded(phoneId).then(() => {
          const loaded = this.answers.get(phoneId)
          // Not there when the cache was cleared or the phone dropped while reading.
          if (loaded) this.put(loaded, phoneId, t, params, data, at)
        })
    }
  }

  private put(map: Map<string, Kept>, phoneId: string, t: RequestType, params: unknown, data: unknown, at: number) {
    const key = answerKey(t, params)
    const old = map.get(key)
    // One JSON of the new answer, kept for the file: the old one's is kept too, so the compare costs no second pass.
    const json = jsonOf(data)
    // Re-inserting moves it to the end, so the map stays in order of use.
    map.delete(key)
    map.set(key, { answer: { phoneId, t, params, data, at }, json })
    while (map.size > MAX_ANSWERS) map.delete(map.keys().next().value!)
    // The same answer again only moves it up the list; that alone is not worth a write.
    if (old && keptJson(old) === json) return
    this.dirty.add(phoneId)
    this.saveTimer ??= setTimeout(() => void this.save(), SAVE_DELAY_MS)
  }

  private takeDirty(): { phoneId: string; path: string; text: string; write: number }[] {
    this.keepQueued()
    if (this.saveTimer) clearTimeout(this.saveTimer)
    this.saveTimer = null
    const out = []
    for (const phoneId of this.dirty) {
      const map = this.answers.get(phoneId)
      if (!map) continue
      const write = ++this.writeCount
      this.writes.set(phoneId, write)
      const job = { phoneId, path: join(this.phoneDir(phoneId), 'answers.json'), text: fileText(map.values()), write }
      this.unsaved.set(phoneId, job)
      out.push(job)
    }
    this.dirty.clear()
    return out
  }

  /**
   * Writes changed answer files in the background, one save at a time, each
   * through a temp file so a crash never leaves half a file.
   */
  save(): Promise<void> {
    const batch = this.takeDirty()
    this.saving = this.saving.then(() =>
      Promise.all(
        batch.map(async ({ phoneId, path, text, write }) => {
          const temp = `${path}.saving`
          try {
            await mkdir(dirname(path), { recursive: true })
            await writeFile(temp, text)
            // Checked and renamed in one go, so a newer write, a quit or a clear in between wins.
            if (this.writes.get(phoneId) === write) {
              renameSync(temp, path)
              this.unsaved.delete(phoneId)
              return
            }
          } catch {
            // Written again with the next change.
          }
          await rm(temp, { force: true }).catch(() => {})
        }),
      ).then(() => {}),
    )
    return this.saving
  }

  /** Writes changed answer files now, and any whose background write has not finished; runs on quit. */
  flush() {
    this.takeDirty()
    for (const [phoneId, { path, text }] of this.unsaved) {
      // A background write that ends after this one is dropped.
      this.writes.set(phoneId, ++this.writeCount)
      mkdirSync(dirname(path), { recursive: true })
      writeFileSync(`${path}.tmp`, text)
      renameSync(`${path}.tmp`, path)
    }
    this.unsaved.clear()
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
      const bytes = await (kind === 'icon' ? this.fetchIcon : this.fetchImage)(fetch).catch(() => null)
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
    this.queued = []
    if (this.saveTimer) clearTimeout(this.saveTimer)
    this.saveTimer = null
    this.dirty.clear()
    this.answers.clear()
    this.loading.clear()
    this.writes.clear()
    this.unsaved.clear()
    rmSync(this.dir, { recursive: true, force: true })
  }

  /** Drops every kept [t] answer of these phones from memory and disk (the bar's contacts, when their switch goes off). */
  async dropKind(t: RequestType, phoneIds: string[]): Promise<void> {
    this.queued = this.queued.filter((q) => q.t !== t)
    await Promise.all(phoneIds.map((id) => this.loaded(id)))
    for (const [phoneId, map] of this.answers) {
      let dropped = false
      for (const [key, kept] of map) {
        if (kept.answer.t !== t) continue
        map.delete(key)
        dropped = true
      }
      if (dropped) this.dirty.add(phoneId)
    }
    if (this.dirty.size) await this.save()
  }

  /** An unpaired phone leaves nothing behind. */
  dropPhone(phoneId: string) {
    this.queued = this.queued.filter((q) => q.phoneId !== phoneId)
    this.answers.delete(phoneId)
    this.loading.delete(phoneId)
    this.writes.delete(phoneId)
    this.unsaved.delete(phoneId)
    this.dirty.delete(phoneId)
    const folder = this.phoneDir(phoneId)
    if (existsSync(folder)) rmSync(folder, { recursive: true, force: true })
  }
}

const jsonOf = (data: unknown) => JSON.stringify(data) ?? 'null'

/** An answer read from disk works out its JSON the first time it is compared or written. */
const keptJson = (kept: Kept) => (kept.json ??= jsonOf(kept.answer.data))

/**
 * The answers file: a JSON array of CachedAnswer, as earlier versions write
 * and read it. Each answer's data goes in as its kept JSON, so a save joins
 * strings instead of turning every answer into JSON again.
 */
function fileText(kept: Iterable<Kept>): string {
  const parts: string[] = []
  for (const k of kept) {
    const { phoneId, t, params, at } = k.answer
    const head = JSON.stringify({ phoneId, t, params, at })
    parts.push(`${head.slice(0, -1)},"data":${keptJson(k)}}`)
  }
  return `[${parts.join(',')}]`
}

/** Matches the renderer's cache key, so a kept answer lands where the screen looks for it. */
export const answerKey = (t: RequestType, params: unknown) => `${t}\n${JSON.stringify(params)}`
