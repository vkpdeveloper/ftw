import { randomUUID } from 'node:crypto'
import type { FileWork, WorkKind } from '../shared/filework'

/** How long the pill keeps showing how something ended. */
export const DONE_MS = 4_000
export const DONE_SHOW_MS = 7_000
export const FAILED_MS = 6_000
const STOPPED_MS = 1_500
/** Progress reaches the windows at most this often. */
const TELL_MS = 100

export interface Ended {
  ok: boolean
  /** With several, how many did not make it. */
  failed?: number
  reason?: string
  note?: string
  path?: string
}

/** One piece of work while it runs. */
export interface WorkRun {
  readonly id: string
  /** Aborts when the person presses Stop, or a newer copy takes this one's place. */
  readonly signal: AbortSignal
  progress(fraction: number): void
  /** Part [index] has [done] of its [size] bytes; the whole is every part's bytes together. */
  part(index: number, done: number, size: number): void
  end(ended: Ended): void
}

/**
 * The copies, downloads and uploads under way, newest first, and for a few
 * seconds how each ended. Kept here rather than in a page, so a copy started
 * on Photos still shows its end on any page, and once only.
 */
export class WorkList {
  list: FileWork[] = []
  onChange: () => void = () => {}
  onEnd: (work: FileWork) => void = () => {}
  private readonly stops = new Map<string, AbortController>()

  constructor(private readonly now: () => number = Date.now) {}

  get running() {
    return this.list.some((w) => w.state === 'running')
  }

  start(kind: WorkKind, names: readonly string[], to?: string): WorkRun {
    // The clipboard holds one copy: a slow one still on its way must not land on top of what was copied after it.
    // And how something earlier ended makes room for what was just asked for.
    for (const w of this.list) if (w.state !== 'running' || (kind === 'copy' && w.kind === 'copy')) this.drop(w.id)
    const id = randomUUID()
    const stop = new AbortController()
    this.stops.set(id, stop)
    this.list = [{ id, kind, name: names[0] ?? '', count: names.length, progress: 0, state: 'running', to }, ...this.list]
    this.onChange()
    let toldAt = this.now()
    const parts = new Map<number, { done: number; size: number }>()
    const progress = (fraction: number) => {
      const at = this.find(id)
      // It never goes back, though a folder's size joins the total only once it is counted.
      if (at?.state !== 'running' || fraction <= at.progress) return
      at.progress = Math.min(1, fraction)
      if (this.now() - toldAt < TELL_MS) return
      toldAt = this.now()
      this.patch(id, {})
    }
    return {
      id,
      signal: stop.signal,
      progress,
      part: (index, done, size) => {
        parts.set(index, { done, size })
        let all = 0
        let total = 0
        for (const p of parts.values()) {
          all += p.done
          total += p.size
        }
        if (total) progress(all / total)
      },
      end: ({ ok, failed, reason, note, path }) => {
        this.stops.delete(id)
        if (this.find(id)?.state !== 'running') return
        // What the computer opened shows by itself.
        if (ok && kind === 'open') return this.drop(id)
        this.patch(id, { state: ok ? 'done' : 'failed', progress: ok ? 1 : (this.find(id)?.progress ?? 0), failed, reason, note, path })
        const work = this.find(id)!
        this.leave(id, ok ? (path ? DONE_SHOW_MS : DONE_MS) : FAILED_MS)
        this.onEnd(work)
      },
    }
  }

  /** Stops it at once; the half that came is deleted by whoever moves it. */
  stop(id: string) {
    if (this.find(id)?.state !== 'running') return
    this.patch(id, { state: 'stopped' })
    this.leave(id, STOPPED_MS)
    this.stops.get(id)?.abort()
    this.stops.delete(id)
  }

  /** Takes a row that ended off the list before its time. */
  dismiss(id: string) {
    if (this.find(id)?.state !== 'running') this.drop(id)
  }

  private find(id: string) {
    return this.list.find((w) => w.id === id)
  }

  private patch(id: string, patch: Partial<FileWork>) {
    this.list = this.list.map((w) => (w.id === id ? { ...w, ...patch } : w))
    this.onChange()
  }

  private leave(id: string, ms: number) {
    const timer = setTimeout(() => this.drop(id), ms)
    timer.unref?.()
  }

  private drop(id: string) {
    this.stops.get(id)?.abort()
    this.stops.delete(id)
    if (!this.find(id)) return
    this.list = this.list.filter((w) => w.id !== id)
    this.onChange()
  }
}
