import { createReadStream, mkdirSync, readdirSync, statSync } from 'node:fs'
import { basename, dirname, extname, join } from 'node:path'
import { PeerError, type Peer } from '../core/peer'
import type { FileOffer, PhoneEntry } from '../shared/protocol'
import { freePath, receiveTo, STOPPED, takePlace, type Transfers } from './files'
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
export function segment(name: string): string {
  const safe = name.replace(/[\\/:*?"<>|\x00-\x1f]/g, '_')
  return safe === '.' || safe === '..' || !safe ? '_' : safe
}

/** Everything under a phone folder, in listing order; a folder comes before what is in it. */
export async function walkPhone(
  list: (path: string) => Promise<Record<string, unknown>>,
  folder: string,
): Promise<{ entry: PhoneEntry; rel: string[] }[]> {
  type Node = { entry: PhoneEntry; rel: string[]; children: Node[] }
  const visit = async (path: string, prefix: string[]): Promise<Node[]> => {
    const reply = await list(path)
    const entries = Array.isArray(reply.entries) ? (reply.entries as PhoneEntry[]) : []
    return Promise.all(entries.map(async (entry) => {
      const rel = [...prefix, segment(entry.name)]
      return { entry, rel, children: entry.dir ? await visit(entry.path, rel) : [] }
    }))
  }
  const roots = await visit(folder, [])
  const out: { entry: PhoneEntry; rel: string[] }[] = []
  const pending = [...roots].reverse()
  while (pending.length) {
    const { entry, rel, children } = pending.pop()!
    out.push({ entry, rel })
    for (let i = children.length - 1; i >= 0; i--) pending.push(children[i])
  }
  return out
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

/** One phone file to [target]. [exact]: written right there, with no .part beside it. */
async function fetchTo(peer: Peer, path: string, target: string, onProgress: (bytes: number) => void, signal?: AbortSignal, exact = false): Promise<boolean> {
  if (signal?.aborted) return false
  try {
    const offer = (await peer.request('files.get', { path }, { timeoutMs: 20_000 })) as unknown as FileOffer
    return await receiveTo(peer, offer, target, onProgress, signal, exact ? target : undefined)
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

/** How many files and listings go at once, shared by everything that is one piece of work. */
export const lanes = () => ({ fetching: limiter(FILES_AT_ONCE), listing: limiter(LISTS_AT_ONCE) })
type Lanes = ReturnType<typeof lanes>

/** How a folder came: its size as it was counted, what of it arrived, and why it did not come whole. */
interface FolderCame {
  ok: boolean
  done: number
  reason?: string
}

/**
 * A phone folder to [target], which is made. [counted] hears its size once
 * everything in it is listed, before the first byte. What did not come leaves
 * the rest in place.
 */
export async function fetchFolder(
  peer: Peer,
  path: string,
  target: string,
  { lanes: { fetching, listing } = lanes(), counted, progress, signal }: { lanes?: Lanes; counted?: (total: number) => void; progress?: (done: number) => void; signal?: AbortSignal },
): Promise<FolderCame> {
  const all = await walkPhone(lister(peer, listing, signal), path).catch(() => null)
  if (signal?.aborted) return { ok: false, done: 0 }
  counted?.(all?.reduce((sum, f) => sum + f.entry.size, 0) ?? 0)
  if (!all) return { ok: false, done: 0 }
  if (!makeFolder(target)) return { ok: false, done: 0, reason: 'this computer could not save it' }
  const sum = progressSum((done) => progress?.(done))
  const dests = new Set<string>()
  const results = await Promise.all(
    all.map(({ entry, rel }, i) => {
      // An empty folder is part of it too; one with files in it is made with them.
      if (entry.dir) return makeFolder(join(target, ...rel))
      const dest = claim(join(target, ...rel), dests)
      return fetching(async () => {
        if (signal?.aborted) return false
        const ok = makeFolder(dirname(dest)) && (await fetchTo(peer, entry.path, dest, (bytes) => sum.update(i, bytes), signal))
        sum.settle(i, entry.size)
        return ok
      })
    }),
  )
  return { ok: results.every(Boolean), done: sum.settled }
}

/**
 * One phone file or folder to exactly [target], as a row in the transfers
 * list, which calls it [name]. [exact]: only that path is written (see
 * [receiveTo]). [settled] may move what arrived and says where it is then.
 */
export async function saveEntry(
  peer: Peer,
  entry: PhoneEntry,
  target: string,
  transfers: Transfers,
  { lanes: shared = lanes(), run, part = 0, exact, name = basename(target), settled }: { lanes?: Lanes; run?: WorkRun; part?: number; exact?: boolean; name?: string; settled?: () => Promise<string> },
): Promise<boolean> {
  const why = () => (run?.signal.aborted ? STOPPED : undefined)
  if (entry.dir) {
    let job: ReturnType<Transfers['start']> | undefined
    let total = 0
    const came = await fetchFolder(peer, entry.path, target, {
      lanes: shared,
      signal: run?.signal,
      counted: (size) => {
        total = size
        job = transfers.start(name, size, 'in', target)
      },
      progress: (done) => {
        job?.progress(done)
        run?.part(part, done, total)
      },
    })
    job?.finish(came.ok, came.done, came.reason ?? why(), came.ok ? await settled?.() : undefined)
    return came.ok
  }
  return shared.fetching(async () => {
    if (run?.signal.aborted) return false
    const job = transfers.start(name, entry.size, 'in', target)
    let got = 0
    const heard = (bytes: number) => {
      got = bytes
      job.progress(bytes)
      run?.part(part, bytes, entry.size)
    }
    const ok = await fetchTo(peer, entry.path, target, heard, run?.signal, exact)
    job.finish(ok, got, why(), ok ? await settled?.() : undefined)
    return ok
  })
}

/** What takes the place of something with its name, and how. */
export interface Replacing {
  /** Paths, on the side they come from, of those that do. */
  paths: ReadonlySet<string>
  /** Hears of one that arrived but could not take the place, so both are there. */
  kept: (name: string) => void
}

/**
 * Phone files and folders into the save folder (Settings > This computer >
 * Save to). Where those that arrived whole are. One that replaces comes in
 * under a free name and takes the old one's place once it is whole.
 */
export async function downloadAll(
  peer: Peer,
  entries: PhoneEntry[],
  transfers: Transfers,
  run?: WorkRun,
  replacing?: Replacing & { toTrash: (path: string) => Promise<void> },
): Promise<string[]> {
  const downloads = saveFolder().dir
  const shared = lanes()
  // Picked up front: a file still in flight is not on disk yet, so freePath alone would hand its name out twice.
  const taken = new Set<string>()
  const targets = entries.map((entry) => claim(join(downloads, segment(entry.name)), taken, (p) => freePath(downloads, basename(p))))
  entries.forEach((entry, i) => !entry.dir && run?.part(i, 0, entry.size))

  const results = await Promise.all(
    entries.map((entry, i) => {
      const wanted = join(downloads, segment(entry.name))
      if (!replacing?.paths.has(entry.path) || targets[i] === wanted) return saveEntry(peer, entry, targets[i], transfers, { lanes: shared, run, part: i })
      const settled = async () => {
        if (await takePlace(targets[i], wanted, replacing.toTrash)) targets[i] = wanted
        else replacing.kept(entry.name)
        return targets[i]
      }
      return saveEntry(peer, entry, targets[i], transfers, { lanes: shared, run, part: i, name: basename(wanted), settled })
    }),
  )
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

/** A new phone folder inside [parent], called "name (1)" and so on while [name] is taken: two folders are never mixed. */
async function newFolder(peer: Peer, parent: string, name: string): Promise<string> {
  for (let i = 0; ; i++) {
    try {
      const reply = await peer.request('files.mkdir', { path: parent, name: i ? `${name} (${i})` : name })
      return (reply.entry as PhoneEntry).path
    } catch (error) {
      if (!(error instanceof PeerError && error.code === 'busy') || i >= 999) throw error
    }
  }
}

/** What arrived at [path] takes [name] in its folder. False when the phone could not do it. */
const takePhonePlace = (peer: Peer, path: string, name: string) =>
  peer.request('files.replace', { path, name }, { timeoutMs: 60_000 }).then(
    () => true,
    () => false,
  )

/** One file into a phone folder, and what it is there. Null when it did not get there. The phone answers once the stream ended and the checksum matched. */
async function putFile(peer: Peer, folder: string, path: string, size: number, onProgress: (sent: number) => void, signal?: AbortSignal): Promise<Partial<PhoneEntry> | null> {
  if (signal?.aborted) return null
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
    return null
  }
  // It has all of it and answers once it checked: a Stop from here on only ends the wait.
  return new Promise((resolve) => {
    signal?.addEventListener('abort', () => resolve(null), { once: true })
    if (signal?.aborted) resolve(null)
    reply.then(
      ({ entry }) => resolve((entry as PhoneEntry | undefined) ?? {}),
      () => resolve(null),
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

/**
 * Computer files and folders into [folder] on the phone. How many arrived
 * whole. The phone never writes over a file: one that replaces lands under a
 * free name too and takes the old one's place once it is whole.
 */
export async function uploadPaths(peer: Peer, folder: string, paths: string[], transfers: Transfers, run?: WorkRun, replacing?: Replacing): Promise<number> {
  const putting = limiter(FILES_AT_ONCE)
  const why = () => (run?.signal.aborted ? STOPPED : undefined)

  /** [there] is where [path] landed; the end of a replace. */
  const arrived = async (path: string, there: string | undefined) => {
    const name = basename(path)
    if (!there || !replacing?.paths.has(path) || there.slice(there.lastIndexOf('/') + 1) === name) return
    if (!(await takePhonePlace(peer, there, name))) replacing.kept(name)
  }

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
      const there = await putFile(peer, folder, path, size, heard, run?.signal)
      if (there) await arrived(path, there.path)
      job.finish(!!there, done, why())
      return !!there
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
      made.set('', await newFolder(peer, folder, basename(path)))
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
            return !!sent
          })
        }),
    )
    ok = results.every(Boolean) && ok
    if (ok) await arrived(path, made.get(''))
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
