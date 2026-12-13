// A search the bar asks of the phone while typing (files.search): only after
// a few characters and a short pause, and only the answer to what is typed
// now lands; an older answer that comes late is dropped. Pure, with the
// timer passed in, so tests drive it.

export interface Timers {
  set(run: () => void, ms: number): unknown
  clear(handle: unknown): void
}

const realTimers: Timers = {
  set: (run, ms) => setTimeout(run, ms),
  clear: (handle) => clearTimeout(handle as ReturnType<typeof setTimeout>),
}

export interface LatestAskOptions<T> {
  /** Fewer typed characters than this ask nothing. */
  minChars: number
  /** How long typing must pause first. */
  waitMs: number
  ask: (query: string) => Promise<T>
  /** The answer for [text], the text exactly as typed when it was asked. */
  land: (text: string, result: T) => void
  timers?: Timers
}

export class LatestAsk<T> {
  private seq = 0
  private timer: unknown = null
  private readonly timers: Timers

  constructor(private readonly options: LatestAskOptions<T>) {
    this.timers = options.timers ?? realTimers
  }

  /** The text changed: what was waiting or asked before no longer lands. */
  type(text: string) {
    const mine = ++this.seq
    this.stopTimer()
    const query = text.trim()
    if (query.length < this.options.minChars) return
    this.timer = this.timers.set(() => {
      this.timer = null
      this.options.ask(query).then(
        (result) => {
          if (mine === this.seq) this.options.land(text, result)
        },
        () => {},
      )
    }, this.options.waitMs)
  }

  /** Nothing waiting or asked lands any more (the bar hid). */
  cancel() {
    this.seq++
    this.stopTimer()
  }

  private stopTimer() {
    if (this.timer !== null) this.timers.clear(this.timer)
    this.timer = null
  }
}

/** Rows that landed later, below the ones on screen, each id once. */
export function mergeBelow<R extends { id: string }>(shown: readonly R[], later: readonly R[]): R[] {
  if (!later.length) return shown as R[]
  const seen = new Set(shown.map((r) => r.id))
  const out = shown.slice()
  for (const row of later) {
    if (seen.has(row.id)) continue
    seen.add(row.id)
    out.push(row)
  }
  return out
}
