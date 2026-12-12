import { mkdirSync, renameSync, writeFileSync } from 'node:fs'
import { mkdir, rm, writeFile } from 'node:fs/promises'
import { dirname } from 'node:path'

/**
 * A JSON file written in the background: changes in a row become one write
 * [delayMs] after the first, made off the main thread through a temp file and
 * without indentation. [flush] writes what is still waiting at once, for quit.
 * The file stays plain JSON, so any version reads it.
 */
export class JsonSaver {
  private timer: ReturnType<typeof setTimeout> | null = null
  private dirty = false
  /** Numbers the writes; an older one that ends later is dropped. */
  private writes = 0
  /** The newest text not yet on disk, written or about to be. */
  private unsaved: { write: number; text: string } | null = null
  private saving: Promise<void> = Promise.resolve()

  constructor(
    private readonly path: () => string,
    private readonly value: () => unknown,
    private readonly delayMs = 1000,
  ) {}

  /** The value changed: it is written soon, once for this and the changes that follow it. */
  later() {
    this.dirty = true
    this.timer ??= setTimeout(() => void this.save(), this.delayMs)
  }

  /** Writes now in the background, if anything changed; resolves once written. */
  save(): Promise<void> {
    const job = this.take()
    if (!job) return this.saving
    const path = this.path()
    this.saving = this.saving.then(async () => {
      const temp = `${path}.saving`
      try {
        await mkdir(dirname(path), { recursive: true })
        await writeFile(temp, job.text)
        // Checked and renamed in one go, so a newer write or a quit flush in between wins.
        if (this.unsaved?.write === job.write) {
          renameSync(temp, path)
          this.unsaved = null
          return
        }
      } catch {
        // Kept as unsaved: written with the next change, or on quit.
      }
      await rm(temp, { force: true }).catch(() => {})
    })
    return this.saving
  }

  /** Writes what is not on disk yet now, on this thread, a write still running included; runs on quit. */
  flush() {
    this.take()
    const job = this.unsaved
    if (!job) return
    this.unsaved = null
    const path = this.path()
    mkdirSync(dirname(path), { recursive: true })
    writeFileSync(`${path}.tmp`, job.text)
    renameSync(`${path}.tmp`, path)
  }

  private take(): { write: number; text: string } | null {
    if (this.timer) clearTimeout(this.timer)
    this.timer = null
    if (!this.dirty) return null
    this.dirty = false
    this.unsaved = { write: ++this.writes, text: JSON.stringify(this.value()) }
    return this.unsaved
  }
}
