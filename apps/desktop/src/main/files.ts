import { app } from 'electron'
import { createReadStream, createWriteStream, existsSync, mkdirSync, renameSync, rmSync, statSync, copyFileSync } from 'node:fs'
import { basename, extname, join } from 'node:path'
import { randomUUID } from 'node:crypto'
import type { Peer } from '../core/peer'
import type { Transfer } from '../shared/bridge'
import type { FileOffer } from '../shared/protocol'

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

/** A free name in [dir]: "photo.jpg", then "photo (1).jpg" and so on. */
export function freePath(dir: string, name: string): string {
  const safe = basename(name).replace(/[\\/:*?"<>|\x00-\x1f]/g, '_') || 'file'
  const ext = extname(safe)
  const stem = safe.slice(0, safe.length - ext.length)
  let candidate = join(dir, safe)
  for (let i = 1; existsSync(candidate) || existsSync(`${candidate}.part`); i++) candidate = join(dir, `${stem} (${i})${ext}`)
  return candidate
}

/** Writes an announced stream to [target], via a .part file. */
export function receiveTo(peer: Peer, offer: FileOffer, target: string, onProgress: (bytes: number) => void): Promise<boolean> {
  const part = `${target}.part`
  const out = createWriteStream(part)
  let received = 0
  return new Promise((resolve) => {
    peer.acceptStream(offer.stream, {
      data: (chunk) => {
        received += chunk.length
        out.write(chunk)
        onProgress(received)
      },
      end: (ok) => {
        out.end(() => {
          if (ok) renameSync(part, target)
          else rmSync(part, { force: true })
          resolve(ok)
        })
      },
    })
  })
}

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

  async send(peer: Peer, path: string) {
    const size = statSync(path).size
    const name = basename(path)
    const id = this.add({ id: randomUUID(), name, size, done: 0, direction: 'out', state: 'running', path })
    const stream = peer.allocStream()
    peer.send({ t: 'file.offer', stream, name, size, mime: MIME[extname(name).toLowerCase()] ?? 'application/octet-stream' })
    let last = 0
    const ok = await peer
      .sendStream(stream, createReadStream(path, { highWaterMark: 240_000 }), (sent) => {
        if (sent - last > 512 * 1024 || sent === size) {
          last = sent
          this.patch(id, { done: sent })
        }
      })
      .catch(() => false)
    this.patch(id, { done: ok ? size : this.list.find((t) => t.id === id)?.done ?? 0, state: ok ? 'done' : 'failed' })
  }

  async receive(peer: Peer, offer: FileOffer): Promise<string | null> {
    const dir = app.getPath('downloads')
    mkdirSync(dir, { recursive: true })
    const target = freePath(dir, offer.name)
    const id = this.add({ id: randomUUID(), name: basename(target), size: offer.size, done: 0, direction: 'in', state: 'running', path: target })
    let last = 0
    const ok = await receiveTo(peer, offer, target, (bytes) => {
      if (bytes - last > 512 * 1024) {
        last = bytes
        this.patch(id, { done: bytes })
      }
    })
    this.patch(id, { done: ok ? offer.size : last, state: ok ? 'done' : 'failed' })
    return ok ? target : null
  }

  /** A photo already in the cache, copied to Downloads. */
  saveCopy(source: string, name: string): string {
    const target = freePath(app.getPath('downloads'), name)
    copyFileSync(source, target)
    const size = statSync(target).size
    this.add({ id: randomUUID(), name: basename(target), size, done: size, direction: 'in', state: 'done', path: target })
    return target
  }
}

/** Full-size photos fetched for drag and drop, kept in a temp folder for this run. */
export class PhotoCache {
  private readonly dir = join(app.getPath('temp'), `calmos-photos-${process.pid}`)
  private readonly files = new Map<string, string>()
  private readonly inflight = new Map<string, Promise<string | null>>()

  get(id: string): string | undefined {
    return this.files.get(id)
  }

  fetch(peer: Peer, id: string): Promise<string | null> {
    const cached = this.files.get(id)
    if (cached) return Promise.resolve(cached)
    const running = this.inflight.get(id)
    if (running) return running
    const job = (async () => {
      try {
        const reply = await peer.request('photos.get', { photoId: id }, { timeoutMs: 20_000 })
        const offer = reply as unknown as FileOffer
        mkdirSync(this.dir, { recursive: true })
        const target = freePath(this.dir, offer.name || `${id}.jpg`)
        const ok = await receiveTo(peer, offer, target, () => {})
        if (!ok) return null
        this.files.set(id, target)
        return target
      } catch {
        return null
      } finally {
        this.inflight.delete(id)
      }
    })()
    this.inflight.set(id, job)
    return job
  }

  clear() {
    rmSync(this.dir, { recursive: true, force: true })
  }
}
