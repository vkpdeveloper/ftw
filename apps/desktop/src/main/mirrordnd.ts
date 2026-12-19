import { app, nativeImage, type WebContents } from 'electron'
import { mkdirSync, rmSync } from 'node:fs'
import { stat, writeFile } from 'node:fs/promises'
import { basename, isAbsolute, join } from 'node:path'
import type { Peer } from '../core/peer'
import type { DropProgress, DropResult } from '../shared/mirrordrop'
import { shotName } from '../shared/mirrorframe'
import type { Feature } from '../shared/protocol'
import { freePath, type SendStop, type Transfers } from './files'

/** A screenshot from the page is a PNG of at most this many bytes, as for Save screenshot. */
const MAX_SHOT = 64 * 1024 * 1024
const PNG = [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]

/** [png] as bytes when it is a PNG of a sensible size, else null. */
export function pngBytes(png: unknown): Buffer | null {
  if (!(png instanceof Uint8Array) || png.length < PNG.length || png.length > MAX_SHOT) return null
  if (PNG.some((byte, i) => png[i] !== byte)) return null
  return Buffer.from(png.buffer, png.byteOffset, png.byteLength)
}

/**
 * The phone screen dragged out of its window as a PNG file. Each picture is
 * written to its own folder in a temp folder for this run, so it keeps its
 * plain name where it is dropped; the folder goes when the app quits, as a
 * drop target may read the file a while after the drop.
 */
export class ShotDrags {
  private readonly dir = join(app.getPath('temp'), `calmos-screens-${process.pid}`)
  private count = 0

  /** Starts a drag of [png] from [sender]'s window. False when it is not a PNG or could not be written. */
  async drag(sender: WebContents, png: unknown, fallbackIcon: string): Promise<boolean> {
    const bytes = pngBytes(png)
    if (!bytes) return false
    const folder = join(this.dir, String(++this.count))
    let file: string
    try {
      mkdirSync(folder, { recursive: true })
      file = freePath(folder, shotName(new Date()))
      await writeFile(file, bytes)
    } catch {
      return false
    }
    const picture = nativeImage.createFromBuffer(bytes)
    const icon = picture.isEmpty() ? nativeImage.createFromPath(fallbackIcon).resize({ width: 64 }) : picture.resize({ height: 96 })
    if (sender.isDestroyed()) return false
    sender.startDrag({ file, icon })
    return true
  }

  clear() {
    rmSync(this.dir, { recursive: true, force: true })
  }
}

/** The most files one drop sends. */
export const MAX_DROP = 100

/**
 * One drop on its way. It knows the whole drop up front (how many plain files
 * and their bytes), which file goes now and its row in the transfers list, so
 * the window can show true totals; and Stop cancels the file going now on the
 * wire (the phone deletes its half file) and sends no more.
 */
export class DropRun implements SendStop {
  stopped = false
  private stream: number | null = null
  private count = 0
  private size = 0
  private index = 0
  private name = ''
  /** Bytes of the files already over, sent or not. */
  private before = 0
  private job: string | null = null

  constructor(
    private readonly peer: Peer,
    private readonly onChange: () => void = () => {},
  ) {}

  /** The plain files of the drop, before any goes. */
  plan(files: readonly { size: number }[]) {
    this.count = files.length
    this.size = files.reduce((sum, f) => sum + f.size, 0)
  }

  /** File [index] (from 1) of the drop starts. */
  next(index: number, name: string) {
    this.index = index
    this.name = name
    this.job = null
    this.onChange()
  }

  /** The file going now is over, sent or not. */
  over(size: number) {
    this.before += size
  }

  started(stream: number, job: string) {
    this.stream = stream
    this.job = job
  }

  ended(stream: number) {
    if (this.stream === stream) this.stream = null
  }

  cancel() {
    if (this.stopped) return
    this.stopped = true
    if (this.stream !== null) this.peer.cancelOutgoing(this.stream)
  }

  /** Where the drop is, with the bytes of the file going now from its row in [rows]. Null before the first file. */
  progress(rows: readonly { id: string; done: number; size: number }[]): DropProgress | null {
    if (this.index === 0) return null
    const row = this.job ? rows.find((r) => r.id === this.job) : undefined
    const now = row ? Math.min(row.done, row.size) : 0
    return { name: this.name, index: this.index, count: this.count, done: this.before + now, size: this.size }
  }
}

/**
 * Files dropped on the phone screen window, sent one after another with the
 * same file.offer as Send files, so they show in the transfers list too.
 * Only plain files go; folders are counted as skipped. The phone must list
 * `files`, which it leaves out when its access switch for this computer is off.
 */
export async function sendDropped(
  peer: Peer | null | undefined,
  features: readonly Feature[] | undefined,
  paths: unknown,
  transfers: Transfers,
  run?: DropRun,
): Promise<DropResult> {
  if (!peer) return { sent: 0, failed: 0, skipped: 0, reason: 'The phone is not connected.' }
  if (!features?.includes('files')) return { sent: 0, failed: 0, skipped: 0, reason: 'Sending files is off for this computer on the phone.' }
  const list = Array.isArray(paths) ? [...new Set(paths.filter((p): p is string => typeof p === 'string' && isAbsolute(p)))].slice(0, MAX_DROP) : []
  const result: DropResult = { sent: 0, failed: 0, skipped: 0 }
  const files: { path: string; size: number }[] = []
  for (const path of list) {
    const info = await stat(path).catch(() => null)
    if (info?.isFile()) files.push({ path, size: info.size })
    else result.skipped++
  }
  run?.plan(files)
  for (const [i, file] of files.entries()) {
    if (run?.stopped || peer.closed) {
      result.failed++
      continue
    }
    run?.next(i + 1, basename(file.path))
    const ok = await transfers.send(peer, file.path, run).catch(() => false)
    run?.over(file.size)
    if (ok) result.sent++
    else result.failed++
  }
  if (run?.stopped && result.failed > 0) result.cancelled = true
  else if (peer.closed && result.failed > 0) result.lost = true
  return result
}
