import { app } from 'electron'
import { join, basename, dirname } from 'node:path'
import type { DragOutEnd } from '../shared/bridge'
import type { PhoneEntry } from '../shared/protocol'
import type { WorkRun } from './worklist'

// Dragging phone files out before they are here. macOS lets a drag promise its
// files: Finder says where each goes once it is dropped, and CalmOS writes it
// there straight from the phone, whatever its size and folders whole. The
// drag itself is AppKit's (native/calmos_drag); this is the rest of it.
// Electron's own startDrag needs every file on disk before it starts.

interface Native {
  /**
   * Starts a drag from the window behind [view]. [mark] goes on the pasteboard
   * for CalmOS's own page. False when the mouse button is up already. [write]
   * asks for item [index] at [path], and wants [done] with its [token] after.
   */
  start(
    view: Buffer,
    items: { name: string; dir: boolean }[],
    mark: Buffer,
    write: (index: number, path: string, token: number) => void,
    end: (operation: number, inside: boolean) => void,
  ): boolean
  done(token: number, ok: boolean): void
}

let native: Native | null | undefined

/** The addon, or null anywhere but a Mac with it built in: files are then fetched first and dragged after. */
export function dragNative(): Native | null {
  if (native !== undefined) return native
  native = null
  if (process.platform !== 'darwin') return native
  const path = app.isPackaged ? join(process.resourcesPath, 'native', 'calmos_drag', 'calmos_drag.node') : join(app.getAppPath(), 'native', 'calmos_drag', 'build', 'mac', 'calmos_drag.node')
  try {
    const held = { exports: {} as Native }
    process.dlopen(held, path)
    native = held.exports
  } catch (error) {
    console.warn('dragging files out needs them here first:', error)
  }
  return native
}

/**
 * [types] as Chromium puts a page's own drag types on the pasteboard, so the
 * page sees them on a drag it did not start: a Pickle of UTF-16 strings, each
 * with its length before it and padded to four bytes.
 */
export function webCustomData(types: Record<string, string>): Buffer {
  const u32 = (n: number) => {
    const b = Buffer.alloc(4)
    b.writeUInt32LE(n)
    return b
  }
  const text = (s: string) => Buffer.concat([u32(s.length), Buffer.from(s, 'utf16le'), Buffer.alloc(s.length % 2 ? 2 : 0)])
  const list = Object.entries(types)
  const body = Buffer.concat([u32(list.length), ...list.flatMap(([type, data]) => [text(type), text(data)])])
  return Buffer.concat([u32(body.length), body])
}

/** With nothing on its way for this long, a drop that asked for only some of its files is over. */
const QUIET_MS = 2_000

interface Host {
  /** The pill for the whole drop, once Finder asks for the first of it. */
  start(names: string[], to: string): WorkRun
  /** Writes [entry] to exactly [target]. */
  save(entry: PhoneEntry, target: string, run: WorkRun, part: number): Promise<boolean>
  why(): string
  later?: (run: () => void, ms: number) => unknown
}

/** The files of one drag, as Finder asks for them: any number at once and in any order, all one piece of work. */
export class DropWork {
  private run: WorkRun | null = null
  private going = 0
  private landed: string[] = []
  private failed = 0

  constructor(
    private readonly entries: PhoneEntry[],
    private readonly host: Host,
  ) {}

  async write(index: number, target: string): Promise<boolean> {
    const entry = this.entries[index]
    if (!entry) return false
    if (!this.run) {
      this.run = this.host.start(this.entries.map((e) => e.name), basename(dirname(target)))
      this.entries.forEach((e, i) => !e.dir && this.run?.part(i, 0, e.size))
    }
    const { run } = this
    this.going++
    const ok = await this.host.save(entry, target, run, index).catch(() => false)
    this.going--
    if (ok) this.landed.push(target)
    else this.failed++
    if (this.landed.length + this.failed >= this.entries.length) this.end(run)
    else if (!this.going) (this.host.later ?? setTimeout)(() => !this.going && this.end(run), QUIET_MS)
    return ok
  }

  private end(run: WorkRun) {
    if (this.run !== run) return
    this.run = null
    run.end({ ok: !this.failed, failed: this.failed, reason: this.host.why(), path: this.landed[0] })
    this.landed = []
    this.failed = 0
  }
}

/** What became of the drag, from AppKit's operation: 0 is none, and [inside] is a drop on one of CalmOS's own windows. */
export const dragEnd = (operation: number, inside: boolean): DragOutEnd => (inside ? 'inside' : operation ? 'dropped' : 'nowhere')
