import { app, nativeImage, type WebContents } from 'electron'
import { mkdirSync, rmSync } from 'node:fs'
import { writeFile } from 'node:fs/promises'
import { join } from 'node:path'
import { shotName } from '../shared/mirrorframe'
import { freePath } from './files'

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
