import { app, shell } from 'electron'
import { closeSync, existsSync, openSync, renameSync, unlinkSync, writeSync } from 'node:fs'
import { isRecordingExt, type RecordingExt, MAX_RECORD_CHUNK, recordingName, videosFolderName } from '../shared/recording'
import { freePath } from './files'

interface Open {
  fd: number
  /** The file being written: the final name with .part, in the folder it is saved to. */
  part: string
  final: string
  dir: string
  ext: RecordingExt
  folder: string
  bytes: number
  failed: boolean
}

/**
 * A recording of the phone screen, on its way to the videos folder. The page
 * sends it in parts as it records; each is written at once, so only a part's
 * worth is ever in memory. It is written next to where it goes, as a .part
 * file, and takes its name when it ends. Writes are synchronous: a part is
 * small, and a recording cut short by the window closing or the app quitting
 * is still saved whole up to its last part.
 */
export class MirrorRecording {
  private open: Open | null = null
  private last: string | null = null

  constructor(private notice: (title: string, body: string, onClick?: () => void) => void) {}

  get recording(): boolean {
    return this.open !== null
  }

  /** Starts a new file; one at a time, so one left open is kept first. False when it can't be written. */
  begin(ext: unknown): boolean {
    if (!isRecordingExt(ext)) return false
    if (this.open) this.end(true, false)
    const { dir, folder } = videosDir()
    const final = freePath(dir, recordingName(new Date(), ext))
    const part = `${final}.part`
    try {
      this.open = { fd: openSync(part, 'w'), part, final, dir, ext, folder, bytes: 0, failed: false }
      return true
    } catch {
      return false
    }
  }

  /** One part, in order. False once a write has failed, so the page stops. */
  chunk(bytes: unknown): boolean {
    const open = this.open
    if (!open || open.failed) return false
    if (!(bytes instanceof Uint8Array) || bytes.length > MAX_RECORD_CHUNK) return false
    try {
      let at = 0
      while (at < bytes.length) at += writeSync(open.fd, bytes, at, bytes.length - at)
      open.bytes += bytes.length
      return true
    } catch {
      open.failed = true
      return false
    }
  }

  /**
   * Ends the file: kept under its name when [keep] and anything was written,
   * else deleted. The folder's name when it was kept. [tell] shows a notice,
   * for when the window is going and can't say so itself.
   */
  end(keep: boolean, tell: boolean): string | null {
    const open = this.open
    if (!open) return null
    this.open = null
    try {
      closeSync(open.fd)
    } catch {}
    if (!keep || open.failed || open.bytes === 0) {
      try {
        unlinkSync(open.part)
      } catch {}
      return null
    }
    // Another file may have taken the name meanwhile.
    const final = existsSync(open.final) ? freePath(open.dir, recordingName(new Date(), open.ext)) : open.final
    try {
      renameSync(open.part, final)
    } catch {
      return null
    }
    this.last = final
    if (tell) this.notice('Recording saved', `In ${open.folder}`, () => shell.showItemInFolder(final))
    return open.folder
  }

  /** Shows the last recording saved in its folder. */
  show() {
    if (this.last && existsSync(this.last)) shell.showItemInFolder(this.last)
  }
}

/** Movies or Videos, or Downloads when the system has neither. */
function videosDir(): { dir: string; folder: string } {
  try {
    const dir = app.getPath('videos')
    if (existsSync(dir)) return { dir, folder: videosFolderName(process.platform) }
  } catch {}
  return { dir: app.getPath('downloads'), folder: 'Downloads' }
}
