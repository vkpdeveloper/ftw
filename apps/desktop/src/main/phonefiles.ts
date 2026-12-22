import { createReadStream, mkdirSync, readdirSync, statSync } from 'node:fs'
import { basename, dirname, extname, join } from 'node:path'
import { PeerError, type Peer } from '../core/peer'
import type { FileOffer, PhoneEntry } from '../shared/protocol'
import { freePath, receiveTo, STOPPED, type Transfers } from './files'
import { limiter, progressSum } from './pool'
import { saveFolder } from './savefolder'
import type { WorkRun } from './worklist'

// Moving phone files (the `files.*` messages) to and from this computer.
// Folders go as one transfer each, so a big folder is one progress row.
// A few files move at once, so small files do not each wait a round trip.
// A [WorkRun], when given, follows the whole batch and stops it: the files on
// their way are cancelled and those still waiting never start.

const FILES_AT_ONCE = 4
const LISTS_AT_ONCE = 4

/** A name from the phone made safe as one segment of a local path. */
function segment(name: string): string {
  const safe = name.replace(/[\\/:*?"<>|\x00-\x1f]/g, '_')
  return safe === '.' || safe === '..' || !safe ? '_' : safe
}

/** Every file under a phone folder, with its path relative to that folder, in listing order. */
async function walkPhone(
  list: (path: string) => Promise<Record<string, unknown>>,
  folder: string,
  prefix: string[] = [],
): Promise<{ entry: PhoneEntry; rel: string[] }[]> {
  const reply = await list(folder)
  const entries = Array.isArray(reply.entries) ? (reply.entries as PhoneEntry[]) : []
  const parts = await Promise.all(
    entries.map((entry) => {
      const rel = [...prefix, segment(entry.name)]
      return entry.dir ? walkPhone(list, entry.path, rel) : [{ entry, rel }]
    }),
  )
  return parts.flat()
}

/** files.list through [listing]; once one fails, or [signal] stops it, the rest of that walk stops asking. */
function lister(peer: Peer, listing: ReturnType<typeof limiter>, signal?: AbortSignal) {
  let failed = false
  return (path: string) =>
    listing(async () => {
      if (failed || signal?.aborted) throw new Error('Stopped')
      try {
        return await peer.request('files.list', { path }, { timeoutMs: 60_000 })
      } catch (error) {
        failed = true
        throw error
      }
    })
}

/** [path], or "name (1).ext" and so on when an earlier file of this batch already has it. */
function claim(path: string, taken: Set<string>, free: (path: string) => string = (p) => p): string {
  const ext = extname(path)
  const stem = path.slice(0, path.length - ext.length)
  let candidate = free(path)
  // Lower case: two names that differ only in case are one file on macOS and Windows.
  for (let i = 1; taken.has(candidate.toLowerCase()); i++) candidate = free(`${stem} (${i})${ext}`)
  taken.add(candidate.toLowerCase())
  return candidate
}

async function fetchTo(peer: Peer, path: string, target: string, onProgress: (bytes: number) => void, signal?: AbortSignal): Promise<boolean> {
  if (signal?.aborted) return false
  try {
    const offer = (await peer.request('files.get', { path }, { timeoutMs: 20_000 })) as unknown as FileOffer
    return await receiveTo(peer, offer, target, onProgress, signal)
  } catch {
    return false
  }
}

function makeFolder(path: string): boolean {
  try {
    mkdirSync(path, { recursive: true })
    return true
  } catch {
    return false
  }
}

/** Phone files and folders into the save folder (Settings > This computer > Save to). Where those that arrived whole are. */
export async function downloadAll(peer: Peer, entries: PhoneEntry[], transfers: Transfers, run?: WorkRun): Promise<string[]> {
  const downloads = saveFolder().dir
  const fetching = limiter(FILES_AT_ONCE)
  const listing = limiter(LISTS_AT_ONCE)
  // Picked up front: a file still in flight is not on disk yet, so freePath alone would hand its name out twice.
  const taken = new Set<string>()
  const targets = entries.map((entry) => claim(join(downloads, segment(entry.name)), taken, (p) => freePath(downloads, basename(p))))

  const why = () => (run?.signal.aborted ? STOPPED : undefined)
  entries.forEach((entry, i) => !entry.dir && run?.part(i, 0, entry.size))

  const downloadFile = (entry: PhoneEntry, target: string, part: number) =>
    fetching(async () => {
      if (run?.signal.aborted) return false
      const job = transfers.start(basename(target), entry.size, 'in', target)
      let got = 0
      const heard = (bytes: number) => {
        got = bytes
        job.progress(bytes)
        run?.part(part, bytes, entry.size)
      }
      const ok = await fetchTo(peer, entry.path, target, heard, run?.signal)
      job.finish(ok, got, why())
      return ok
    })

  const downloadFolder = async (entry: PhoneEntry, target: string, part: number) => {
    const files = await walkPhone(lister(peer, listing, run?.signal), entry.path).catch(() => null)
    if (run?.signal.aborted) return false
    const total = files?.reduce((sum, f) => sum + f.entry.size, 0) ?? 0
    const job = transfers.start(basename(target), total, 'in', target)
    if (!files) {
      job.finish(false, 0)
      return false
    }
    if (!makeFolder(target)) {
      job.finish(false, 0, 'this computer could not save it')
      return false
    }
    const progress = progressSum((done) => {
      job.progress(done)
      run?.part(part, done, total)
    })
    const dests = new Set<string>()
    const results = await Promise.all(
      files.map((file, i) => {
        const dest = claim(join(target, ...file.rel), dests)
        return fetching(async () => {
          if (run?.signal.aborted) return false
          const ok = makeFolder(dirname(dest)) && (await fetchTo(peer, file.entry.path, dest, (bytes) => progress.update(i, bytes), run?.signal))
          progress.settle(i, file.entry.size)
          return ok
        })
      }),
    )
    const ok = results.every(Boolean)
    job.finish(ok, progress.settled, why())
    return ok
  }

  const results = await Promise.all(entries.map((entry, i) => (entry.dir ? downloadFolder(entry, targets[i], i) : downloadFile(entry, targets[i], i))))
  return targets.filter((_, i) => results[i])
}

/** [downloadAll], as how many arrived whole. */
export const downloadEntries = async (peer: Peer, entries: PhoneEntry[], transfers: Transfers) => (await downloadAll(peer, entries, transfers)).length

/** One phone file or folder into the save folder, as downloadEntries saves it; where it landed, or null when it didn't arrive whole. */
export async function downloadEntry(peer: Peer, entry: PhoneEntry, transfers: Transfers): Promise<string | null> {
  const downloads = saveFolder().dir
  const target = freePath(downloads, segment(entry.name))
  // downloadEntries picks the same free name, before anything else can take it.
  if (entry.dir) return (await downloadEntries(peer, [entry], transfers)) ? target : null
  const job = transfers.start(basename(target), entry.size, 'in', target)
  let got = 0
  const ok = await fetchTo(peer, entry.path, target, (bytes) => {
    got = bytes
    job.progress(bytes)
  })
  job.finish(ok, got)
  return ok ? target : null
}

/** A phone folder for [name] inside [parent]; one that is already there is used as is. */
async function ensureFolder(peer: Peer, parent: string, name: string): Promise<string> {
  try {
    const reply = await peer.request('files.mkdir', { path: parent, name })
    return (reply.entry as PhoneEntry).path
  } catch (error) {
    if (error instanceof PeerError && error.code === 'busy') return `${parent.replace(/\/$/, '')}/${name}`
    throw error
  }
}

/** One file into a phone folder. The phone answers once the stream ended and the checksum matched. */
async function putFile(peer: Peer, folder: string, path: string, size: number, onProgress: (sent: number) => void, signal?: AbortSignal): Promise<boolean> {
  if (signal?.aborted) return false
  const stream = peer.allocStream()
  // The request goes out before the first chunk, so the phone has the file open when bytes arrive.
  // Up to FILES_AT_ONCE files share the link, so each may go that many times slower.
  const reply = peer.request('files.put', { path: folder, name: basename(path), size, stream }, { timeoutMs: 120_000 + (size / 20) * FILES_AT_ONCE })
  reply.catch(() => {})
  // The phone deletes the half it has when the stream is cancelled.
  const stop = () => peer.cancelOutgoing(stream)
  signal?.addEventListener('abort', stop, { once: true })
  const sent = await peer.sendStream(stream, createReadStream(path, { highWaterMark: 240_000 }), onProgress).catch(() => false)
  signal?.removeEventListener('abort', stop)
  if (!sent) {
    if (!signal?.aborted) peer.cancelOutgoing(stream)
    return false
  }
  // It has all of it and answers once it checked: a Stop from here on only ends the wait.
  return new Promise((resolve) => {
    signal?.addEventListener('abort', () => resolve(false), { once: true })
    if (signal?.aborted) resolve(false)
    reply.then(
      () => resolve(true),
      () => resolve(false),
    )
  })
}

/** Files under a local folder, folders first so they exist before their files. */
function walkLocal(root: string, rel: string[] = []): { path: string; rel: string[]; dir: boolean; size: number }[] {
  const out: { path: string; rel: string[]; dir: boolean; size: number }[] = []
  for (const item of readdirSync(root, { withFileTypes: true })) {
    if (item.isSymbolicLink() || item.name === '.DS_Store') continue
    const path = join(root, item.name)
    if (item.isDirectory()) {
      out.push({ path, rel: [...rel, item.name], dir: true, size: 0 })
      out.push(...walkLocal(path, [...rel, item.name]))
    } else if (item.isFile()) {
      out.push({ path, rel: [...rel, item.name], dir: false, size: statSync(path).size })
    }
  }
  return out
}

/** Computer files and folders into [folder] on the phone. How many arrived whole. */
export async function uploadPaths(peer: Peer, folder: string, paths: string[], transfers: Transfers, run?: WorkRun): Promise<number> {
  const putting = limiter(FILES_AT_ONCE)
  const why = () => (run?.signal.aborted ? STOPPED : undefined)

  const uploadFile = (path: string, size: number, part: number) => {
    run?.part(part, 0, size)
    return putting(async () => {
      if (run?.signal.aborted) return false
      const job = transfers.start(basename(path), size, 'out', path)
      let done = 0
      const heard = (bytes: number) => {
        done = bytes
        job.progress(bytes)
        run?.part(part, bytes, size)
      }
      const ok = await putFile(peer, folder, path, size, heard, run?.signal)
      job.finish(ok, done, why())
      return ok
    })
  }

  const uploadFolder = async (path: string, part: number) => {
    let items: ReturnType<typeof walkLocal>
    try {
      items = walkLocal(path)
    } catch {
      // Something in it can't be read here, so it could not go whole.
      transfers.start(basename(path), 0, 'out', path).finish(false, 0, 'this computer could not read it')
      return false
    }
    const total = items.reduce((sum, i) => sum + i.size, 0)
    const job = transfers.start(basename(path), total, 'out', path)
    const progress = progressSum((done) => {
      job.progress(done)
      run?.part(part, done, total)
    })
    run?.part(part, 0, total)
    let ok = true
    // Folders first, one at a time, so each exists before anything goes into it.
    const made = new Map<string, string>()
    try {
      made.set('', await ensureFolder(peer, folder, basename(path)))
      for (const item of items) {
        if (!item.dir) continue
        if (run?.signal.aborted) throw new Error('Stopped')
        const parent = made.get(item.rel.slice(0, -1).join('/'))
        if (!parent) {
          ok = false
          continue
        }
        made.set(item.rel.join('/'), await ensureFolder(peer, parent, item.rel[item.rel.length - 1]))
      }
    } catch {
      ok = false
    }
    const results = await Promise.all(
      items
        .filter((item) => !item.dir)
        .map((item, i) => {
          const parent = made.get(item.rel.slice(0, -1).join('/'))
          if (!parent) return false
          return putting(async () => {
            const sent = await putFile(peer, parent, item.path, item.size, (bytes) => progress.update(i, bytes), run?.signal)
            progress.settle(i, item.size)
            return sent
          })
        }),
    )
    ok = results.every(Boolean) && ok
    job.finish(ok, progress.settled, why())
    return ok
  }

  const results = await Promise.all(
    paths.map((path, i) => {
      let stat
      try {
        stat = statSync(path)
      } catch {
        return false
      }
      if (stat.isFile()) return uploadFile(path, stat.size, i)
      if (!stat.isDirectory()) return false
      return uploadFolder(path, i)
    }),
  )
  return results.filter(Boolean).length
}
