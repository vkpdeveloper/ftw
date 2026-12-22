import { app } from 'electron'
import { createReadStream, createWriteStream, existsSync, mkdirSync, renameSync, rmSync, statSync, copyFileSync } from 'node:fs'
import { basename, extname, join } from 'node:path'
import { randomUUID } from 'node:crypto'
import type { Peer } from '../core/peer'
import type { PhoneItem, Transfer } from '../shared/bridge'
import type { FileOffer, PhoneEntry } from '../shared/protocol'
import { offerSizeOk } from './offersize'
import { saveFolder } from './savefolder'
import type { WorkRun } from './worklist'

export const MIME: Record<string, string> = {
  '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.png': 'image/png',
  '.gif': 'image/gif',
  '.webp': 'image/webp',
  '.heic': 'image/heic',
  '.mp4': 'video/mp4',
  '.mov': 'video/quicktime',
  '.mp3': 'audio/mpeg',
  '.pdf': 'application/pdf',
  '.txt': 'text/plain',
  '.md': 'text/markdown',
  '.csv': 'text/csv',
  '.json': 'application/json',
  '.zip': 'application/zip',
  '.apk': 'application/vnd.android.package-archive',
}

export const mimeOf = (name: string) => MIME[extname(name).toLowerCase()] ?? 'application/octet-stream'

/** A free name in [dir]: "photo.jpg", then "photo (1).jpg" and so on. */
export function freePath(dir: string, name: string): string {
  const safe = basename(name).replace(/[\\/:*?"<>|\x00-\x1f]/g, '_') || 'file'
  const ext = extname(safe)
  const stem = safe.slice(0, safe.length - ext.length)
  let candidate = join(dir, safe)
  for (let i = 1; existsSync(candidate) || existsSync(`${candidate}.part`); i++) candidate = join(dir, `${stem} (${i})${ext}`)
  return candidate
}

/**
 * Writes an announced stream to [target], via a .part file. An offer with no
 * sensible size is refused, and a stream that runs past the size it declared,
 * is stopped by [signal], or can't be written here, is cancelled and its .part
 * file deleted. [part] is [target] itself where only that path may be written,
 * such as one Finder waits for.
 */
export function receiveTo(peer: Peer, offer: FileOffer, target: string, onProgress: (bytes: number) => void, signal?: AbortSignal, part = `${target}.part`): Promise<boolean> {
  if (signal?.aborted || !offerSizeOk(offer.size)) {
    peer.send({ t: 'stream.cancel', stream: offer.stream })
    return Promise.resolve(false)
  }
  const out = createWriteStream(part)
  let received = 0
  let broken = false
  return new Promise((resolve) => {
    const stop = () => peer.cancelIncoming(offer.stream)
    signal?.addEventListener('abort', stop, { once: true })
    out.on('error', () => {
      broken = true
      stop()
    })
    peer.acceptStream(offer.stream, {
      data: (chunk) => {
        if (received + chunk.length > offer.size) {
          peer.cancelIncoming(offer.stream)
          return
        }
        received += chunk.length
        out.write(chunk)
        onProgress(received)
      },
      end: (ok) => {
        signal?.removeEventListener('abort', stop)
        const settle = () => {
          // Stop can still come while the last of it is written.
          let fine = ok && !broken && !signal?.aborted
          try {
            if (!fine) rmSync(part, { force: true })
            else if (part !== target) renameSync(part, target)
          } catch {
            fine = false
          }
          resolve(fine)
        }
        if (broken) settle()
        else out.once('close', settle).end()
      },
    })
  })
}

/**
 * [arrived], whole by now, takes the place of [wanted]; what is there goes to
 * the Trash with [toTrash]. False when it can't: both are then still here, or
 * the old one is in the Trash and the new one keeps the name it came under.
 */
export async function takePlace(arrived: string, wanted: string, toTrash: (path: string) => Promise<void>): Promise<boolean> {
  try {
    if (existsSync(wanted)) await toTrash(wanted)
    if (existsSync(wanted)) return false
    renameSync(arrived, wanted)
    return true
  } catch {
    return false
  }
}

/** One row in the transfers list, updated as bytes move. */
export interface Job {
  readonly id: string
  /** Total bytes moved so far for the whole job. */
  progress(done: number): void
  /** [path]: where it ended up, when not where it was to go. */
  finish(ok: boolean, done?: number, reason?: string, path?: string): void
}

/** Progress goes out every half megabyte, at most ten times a second; the end always goes at once. */
export const PROGRESS_BYTES = 512 * 1024
export const PROGRESS_MS = 100

/**
 * When a progress report is due: null for not yet, 0 for now, else the ms to
 * wait. [shown] is what the windows last got, at [shownAt].
 */
export function progressWait(done: number, size: number, shown: number, shownAt: number, now: number): number | null {
  if (done >= size) return 0
  if (done - shown < PROGRESS_BYTES) return null
  return Math.max(0, shownAt + PROGRESS_MS - now)
}

/** A send that may be stopped by hand while it runs. */
export interface SendStop {
  readonly stopped: boolean
  /** The send has its stream and its row in the list, [job]. */
  started(stream: number, job: string): void
  ended(stream: number): void
}

export const STOPPED = 'you stopped it'

/** Stops the files of one batch when [signal] says so. */
export class SignalStop implements SendStop {
  private stream: number | null = null
  constructor(peer: Peer, private readonly signal: AbortSignal) {
    signal.addEventListener('abort', () => this.stream !== null && peer.cancelOutgoing(this.stream), { once: true })
  }
  get stopped() {
    return this.signal.aborted
  }
  started(stream: number) {
    this.stream = stream
  }
  ended() {
    this.stream = null
  }
}

/** Why a stream stopped: the phone dropped off, or it ended the stream itself. */
const stopReason = (peer: Peer) => (peer.closed ? 'the phone went away' : 'the phone stopped it')

export class Transfers {
  list: Transfer[] = []
  onChange: () => void = () => {}

  private add(transfer: Transfer) {
    this.list = [transfer, ...this.list].slice(0, 20)
    this.onChange()
    return transfer.id
  }

  private patch(id: string, patch: Partial<Transfer>) {
    this.list = this.list.map((t) => (t.id === id ? { ...t, ...patch } : t))
    this.onChange()
  }

  /** A running transfer. Progress is throttled (see [progressWait]) so the windows are not flooded. */
  start(name: string, size: number, direction: Transfer['direction'], path?: string): Job {
    const id = this.add({ id: randomUUID(), name, size, done: 0, direction, state: 'running', path })
    let shown = 0
    let shownAt = 0
    let latest = 0
    let timer: ReturnType<typeof setTimeout> | null = null
    const report = () => {
      timer = null
      shown = latest
      shownAt = Date.now()
      this.patch(id, { done: latest })
    }
    return {
      id,
      progress: (done) => {
        latest = done
        const wait = progressWait(done, size, shown, shownAt, Date.now())
        if (wait === 0) {
          if (timer) clearTimeout(timer)
          report()
        } else if (wait !== null) timer ??= setTimeout(report, wait)
      },
      finish: (ok, done, reason, path) => {
        if (timer) clearTimeout(timer)
        timer = null
        this.patch(id, { done: ok ? size : (done ?? latest), state: ok ? 'done' : 'failed', reason: ok ? undefined : reason, ...(path ? { path, name: basename(path) } : {}) })
      },
    }
  }

  /**
   * Sends one file with file.offer, as a row in the list. True once it all went.
   * [stop], when given, learns the stream so the send can be stopped by hand,
   * and is asked afterwards whether that is why it ended.
   */
  async send(peer: Peer, path: string, stop?: SendStop, onProgress?: (sent: number, size: number) => void): Promise<boolean> {
    const size = statSync(path).size
    const name = basename(path)
    const job = this.start(name, size, 'out', path)
    const stream = peer.allocStream()
    stop?.started(stream, job.id)
    peer.send({ t: 'file.offer', stream, name, size, mime: mimeOf(name) })
    const progress = (sent: number) => {
      job.progress(sent)
      onProgress?.(sent, size)
    }
    const ok = await peer.sendStream(stream, createReadStream(path, { highWaterMark: 240_000 }), progress).catch(() => false)
    stop?.ended(stream)
    job.finish(ok, undefined, stop?.stopped ? STOPPED : stopReason(peer))
    return ok
  }

  /** A file from the phone, into the save folder (Settings > This computer > Save to). [run] follows its progress and can stop it. */
  async receive(peer: Peer, offer: FileOffer, run?: WorkRun): Promise<string | null> {
    const { dir } = saveFolder()
    const target = freePath(dir, offer.name)
    const job = this.start(basename(target), offer.size, 'in', target)
    let got = 0
    const ok = await receiveTo(
      peer,
      offer,
      target,
      (bytes) => {
        got = bytes
        job.progress(bytes)
        run?.part(0, bytes, offer.size)
      },
      run?.signal,
    )
    job.finish(ok, got, run?.signal.aborted ? STOPPED : stopReason(peer))
    return ok ? target : null
  }

  /** A stopped send, sent again as a new row. False when it cannot be. */
  async retry(peer: Peer, id: string): Promise<boolean> {
    const stopped = this.list.find((t) => t.id === id && t.direction === 'out' && t.state === 'failed')
    if (!stopped?.path || !existsSync(stopped.path)) return false
    this.list = this.list.filter((t) => t.id !== id)
    await this.send(peer, stopped.path)
    return true
  }

  /** A photo or file already in the cache, copied to the save folder; with [toTrash], in place of one that has its name. */
  async saveCopy(source: string, name: string, toTrash?: (path: string) => Promise<void>): Promise<string> {
    const { dir } = saveFolder()
    let target = freePath(dir, name)
    copyFileSync(source, target)
    const wanted = join(dir, basename(name))
    if (toTrash && target !== wanted && (await takePlace(target, wanted, toTrash))) target = wanted
    const size = statSync(target).size
    this.add({ id: randomUUID(), name: basename(target), size, done: size, direction: 'in', state: 'done', path: target })
    return target
  }
}

export const itemKey = (item: PhoneItem) =>
  item.kind === 'file' ? `file:${item.path}:${item.modified}:${item.size}` : `${item.kind}:${item.id}`

/**
 * Full-size photos and phone files fetched to show, drag, copy or open,
 * kept in a temp folder for this run. Each sits in its own folder so it keeps
 * its exact name when dragged out.
 */
export class ItemCache {
  private readonly dir = join(app.getPath('temp'), `calmos-items-${process.pid}`)
  private readonly files = new Map<string, string>()
  private readonly origins = new Map<string, { item: PhoneItem; phone: string }>()
  private readonly inflight = new Map<string, Fetching>()
  private count = 0

  /** [folders] brings a phone folder to a path here, whole. */
  constructor(private readonly folders?: FolderFetch) {}

  get(item: PhoneItem): string | undefined {
    return this.files.get(itemKey(item))
  }

  /** The item of [phone] that a file of this cache was fetched for, so a phone file dragged out and dropped back is known as one. */
  itemAt(path: string, phone: string): PhoneItem | null {
    const origin = this.origins.get(path)
    return origin?.phone === phone ? origin.item : null
  }

  /**
   * The item's file, fetched once for everyone who asks while it is on its
   * way. [progress] hears its bytes, from where it already is when the fetch
   * started earlier (the hover prefetch). [signal] stops this ask: it answers
   * null at once, and the fetch itself ends when nobody else waits for it.
   * An [ahead] one, before anyone asked, doesn't count as waiting.
   */
  fetch(peer: Peer, item: PhoneItem, { progress, signal, ahead, phone = '' }: FetchOptions = {}): Promise<string | null> {
    const key = itemKey(item)
    const cached = this.files.get(key)
    if (cached) return Promise.resolve(cached)
    if (signal?.aborted) return Promise.resolve(null)
    const fetching = this.inflight.get(key) ?? this.begin(peer, key, item, phone)
    if (progress) {
      fetching.watch.add(progress)
      if (fetching.size) progress(fetching.done, fetching.size)
    }
    if (!ahead) fetching.waiting++
    if (!signal) return fetching.job
    return new Promise((resolve) => {
      const stop = () => {
        if (progress) fetching.watch.delete(progress)
        if (--fetching.waiting === 0) fetching.stop.abort()
        resolve(null)
      }
      signal.addEventListener('abort', stop, { once: true })
      void fetching.job.then((file) => {
        signal.removeEventListener('abort', stop)
        resolve(file)
      })
    })
  }

  /** Ends a fetch that only the hover prefetch asked for. */
  stopAhead(item: PhoneItem) {
    const fetching = this.inflight.get(itemKey(item))
    if (fetching?.waiting === 0) fetching.stop.abort()
  }

  private begin(peer: Peer, key: string, item: PhoneItem, phone: string): Fetching {
    const fetching: Fetching = { job: Promise.resolve(null), watch: new Set(), waiting: 0, stop: new AbortController(), done: 0, size: 0 }
    const run = async () => {
      try {
        if (item.kind === 'file' && item.dir) return await this.bringFolder(peer, key, item, phone, fetching)
        const reply =
          item.kind === 'file'
            ? await peer.request('files.get', { path: item.path }, { timeoutMs: 20_000 })
            : await peer.request('photos.get', { photoId: item.id }, { timeoutMs: 20_000 })
        const offer = reply as unknown as FileOffer
        const folder = join(this.dir, String(++this.count))
        mkdirSync(folder, { recursive: true })
        const target = freePath(folder, offer.name || item.name)
        fetching.size = offer.size
        const heard = (bytes: number) => {
          fetching.done = bytes
          for (const watcher of fetching.watch) watcher(bytes, offer.size)
        }
        const ok = await receiveTo(peer, offer, target, heard, fetching.stop.signal)
        if (!ok) return null
        this.files.set(key, target)
        this.origins.set(target, { item, phone })
        return target
      } catch {
        return null
      } finally {
        // Not one that was stopped and asked for again since.
        if (this.inflight.get(key) === fetching) this.inflight.delete(key)
      }
    }
    this.inflight.set(key, fetching)
    fetching.stop.signal.addEventListener('abort', () => this.inflight.get(key) === fetching && this.inflight.delete(key), { once: true })
    fetching.job = run()
    return fetching
  }

  /** A folder's date does not change with what is deep inside it, so its copy only counts for a while. */
  private async bringFolder(peer: Peer, key: string, item: PhoneItem, phone: string, fetching: Fetching): Promise<string | null> {
    const holder = join(this.dir, String(++this.count))
    const target = freePath(holder, item.name)
    const came = await this.folders?.(peer, (item as PhoneEntry).path, target, {
      counted: (total) => (fetching.size = total),
      progress: (done) => {
        fetching.done = done
        for (const watcher of fetching.watch) watcher(done, fetching.size)
      },
      signal: fetching.stop.signal,
    })
    if (!came?.ok || fetching.stop.signal.aborted) {
      rmSync(holder, { recursive: true, force: true })
      return null
    }
    this.files.set(key, target)
    this.origins.set(target, { item, phone })
    setTimeout(() => this.files.get(key) === target && this.files.delete(key), FOLDER_FRESH_MS).unref?.()
    return target
  }

  clear() {
    rmSync(this.dir, { recursive: true, force: true })
  }
}

const FOLDER_FRESH_MS = 5 * 60_000

type FolderFetch = (peer: Peer, path: string, target: string, options: { counted: (total: number) => void; progress: (done: number) => void; signal: AbortSignal }) => Promise<{ ok: boolean }>

export interface FetchOptions {
  progress?: (done: number, size: number) => void
  signal?: AbortSignal
  ahead?: boolean
  /** The id of the phone it comes from. */
  phone?: string
}

/** One item on its way. */
interface Fetching {
  job: Promise<string | null>
  watch: Set<(done: number, size: number) => void>
  /** Asks that wait for it and were not stopped. */
  waiting: number
  stop: AbortController
  done: number
  size: number
}
