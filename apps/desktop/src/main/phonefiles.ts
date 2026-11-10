import { app } from 'electron'
import { createReadStream, mkdirSync, readdirSync, statSync } from 'node:fs'
import { basename, dirname, join } from 'node:path'
import { PeerError, type Peer } from '../core/peer'
import type { FileOffer, PhoneEntry } from '../shared/protocol'
import { freePath, receiveTo, type Transfers } from './files'

// Moving phone files (the `files.*` messages) to and from this computer.
// Folders go as one transfer each, so a big folder is one progress row.

/** A name from the phone made safe as one segment of a local path. */
function segment(name: string): string {
  const safe = name.replace(/[\\/:*?"<>|\x00-\x1f]/g, '_')
  return safe === '.' || safe === '..' || !safe ? '_' : safe
}

/** Every file under a phone folder, with its path relative to that folder. */
async function walkPhone(peer: Peer, folder: string, prefix: string[] = []): Promise<{ entry: PhoneEntry; rel: string[] }[]> {
  const reply = await peer.request('files.list', { path: folder }, { timeoutMs: 60_000 })
  const entries = Array.isArray(reply.entries) ? (reply.entries as PhoneEntry[]) : []
  const out: { entry: PhoneEntry; rel: string[] }[] = []
  for (const entry of entries) {
    const rel = [...prefix, segment(entry.name)]
    if (entry.dir) out.push(...(await walkPhone(peer, entry.path, rel)))
    else out.push({ entry, rel })
  }
  return out
}

async function fetchTo(peer: Peer, path: string, target: string, onProgress: (bytes: number) => void): Promise<boolean> {
  try {
    const offer = (await peer.request('files.get', { path }, { timeoutMs: 20_000 })) as unknown as FileOffer
    return await receiveTo(peer, offer, target, onProgress)
  } catch {
    return false
  }
}

/** Phone files and folders into Downloads. How many arrived whole. */
export async function downloadEntries(peer: Peer, entries: PhoneEntry[], transfers: Transfers): Promise<number> {
  const downloads = app.getPath('downloads')
  mkdirSync(downloads, { recursive: true })
  let saved = 0
  for (const entry of entries) {
    const target = freePath(downloads, segment(entry.name))
    if (!entry.dir) {
      const job = transfers.start(basename(target), entry.size, 'in', target)
      let got = 0
      const ok = await fetchTo(peer, entry.path, target, (bytes) => {
        got = bytes
        job.progress(bytes)
      })
      job.finish(ok, got)
      if (ok) saved++
      continue
    }
    const files = await walkPhone(peer, entry.path).catch(() => null)
    const total = files?.reduce((sum, f) => sum + f.entry.size, 0) ?? 0
    const job = transfers.start(basename(target), total, 'in', target)
    if (!files) {
      job.finish(false, 0)
      continue
    }
    mkdirSync(target, { recursive: true })
    let before = 0
    let ok = true
    for (const file of files) {
      const dest = join(target, ...file.rel)
      mkdirSync(dirname(dest), { recursive: true })
      ok = (await fetchTo(peer, file.entry.path, dest, (bytes) => job.progress(before + bytes))) && ok
      before += file.entry.size
    }
    job.finish(ok, before)
    if (ok) saved++
  }
  return saved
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
async function putFile(peer: Peer, folder: string, path: string, size: number, onProgress: (sent: number) => void): Promise<boolean> {
  const stream = peer.allocStream()
  // The request goes out before the first chunk, so the phone has the file open when bytes arrive.
  const reply = peer.request('files.put', { path: folder, name: basename(path), size, stream }, { timeoutMs: 120_000 + size / 20 })
  reply.catch(() => {})
  const sent = await peer.sendStream(stream, createReadStream(path, { highWaterMark: 240_000 }), onProgress).catch(() => false)
  if (!sent) {
    peer.cancelOutgoing(stream)
    return false
  }
  return reply.then(
    () => true,
    () => false,
  )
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
export async function uploadPaths(peer: Peer, folder: string, paths: string[], transfers: Transfers): Promise<number> {
  let sent = 0
  for (const path of paths) {
    let stat
    try {
      stat = statSync(path)
    } catch {
      continue
    }
    if (stat.isFile()) {
      const job = transfers.start(basename(path), stat.size, 'out', path)
      let done = 0
      const ok = await putFile(peer, folder, path, stat.size, (bytes) => {
        done = bytes
        job.progress(bytes)
      })
      job.finish(ok, done)
      if (ok) sent++
      continue
    }
    if (!stat.isDirectory()) continue
    const items = walkLocal(path)
    const total = items.reduce((sum, i) => sum + i.size, 0)
    const job = transfers.start(basename(path), total, 'out', path)
    let before = 0
    let ok = true
    try {
      const made = new Map<string, string>([['', await ensureFolder(peer, folder, basename(path))]])
      for (const item of items) {
        const parent = made.get(item.rel.slice(0, -1).join('/'))
        if (!parent) {
          ok = false
          continue
        }
        if (item.dir) {
          made.set(item.rel.join('/'), await ensureFolder(peer, parent, item.rel[item.rel.length - 1]))
          continue
        }
        ok = (await putFile(peer, parent, item.path, item.size, (bytes) => job.progress(before + bytes))) && ok
        before += item.size
      }
    } catch {
      ok = false
    }
    job.finish(ok, before)
    if (ok) sent++
  }
  return sent
}
