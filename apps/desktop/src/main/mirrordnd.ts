import { app, nativeImage, type WebContents } from 'electron'
import { mkdirSync, rmSync } from 'node:fs'
import { stat, writeFile } from 'node:fs/promises'
import { isAbsolute, join } from 'node:path'
import type { Peer } from '../core/peer'
import type { DropResult } from '../shared/mirrordrop'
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
 * One drop on its way, so Cancel can stop it: the file going now is cancelled
 * on the wire (the phone deletes its half file), and the rest are not sent.
 */
export class DropRun implements SendStop {
  stopped = false
  private stream: number | null = null
  constructor(private readonly peer: Peer) {}

  started(stream: number) {
    this.stream = stream
  }

  ended(stream: number) {
    if (this.stream === stream) this.stream = null
  }

  cancel() {
    if (this.stopped) return
    this.stopped = true
    if (this.stream !== null) this.peer.cancelOutgoing(this.stream)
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
  for (const path of list) {
    const info = await stat(path).catch(() => null)
    if (!info?.isFile()) {
      result.skipped++
      continue
    }
    if (run?.stopped || peer.closed) {
      result.failed++
      continue
    }
    const ok = await transfers.send(peer, path, run).catch(() => false)
    if (ok) result.sent++
    else result.failed++
  }
  if (run?.stopped && result.failed > 0) result.cancelled = true
  else if (peer.closed && result.failed > 0) result.lost = true
  return result
}
