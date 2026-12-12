/**
 * What the main window shows of the phone screen window: whether it is open,
 * and its control, sound, recording and delay. The main process keeps it from
 * what it already sees (the window, the share's stream, the phone's
 * control.state and screen.audio, the recording it writes); only the delay
 * comes from the window, which times clicks. No per-frame updates: the delay
 * is let through at most once a second.
 */

export interface MirrorSummary {
  /** The phone screen window is open. */
  open: boolean
  /** The phone whose screen it shows (or asks for, while the share starts); only that phone's card shows it. */
  phoneId: string | null
  /** Its picture is coming in. */
  live: boolean
  /** The person can use the phone from the window. */
  control: boolean
  /** The phone's sound plays here. */
  sound: boolean
  /** The saved choice to play it here (the window's speaker button); playback can be off while this is on. */
  soundChoice: boolean
  /** When the recording began, while one runs. */
  recordingSince: number | null
  /** The median click to picture time, while the window times clicks. */
  delayMs: number | null
}

export const CLOSED_MIRROR: MirrorSummary = {
  open: false,
  phoneId: null,
  live: false,
  control: false,
  sound: false,
  soundChoice: false,
  recordingSince: null,
  delayMs: null,
}

export type MirrorChange =
  /** The window opened to show [phoneId]'s screen. */
  | { t: 'open'; phoneId: string | null; soundChoice: boolean }
  | { t: 'closed' }
  /** [phoneId]'s share started (or was taken back): [control] as the phone's reply said. */
  | { t: 'live'; control: boolean; phoneId: string }
  /** The picture stopped: the share ended or its connection dropped. */
  | { t: 'stopped' }
  | { t: 'control'; on: boolean }
  | { t: 'sound'; on: boolean }
  | { t: 'soundChoice'; on: boolean }
  | { t: 'recording'; since: number | null }
  | { t: 'delay'; ms: number | null }

/** A delay worth showing: a whole number of ms, 0 to 10 s; null otherwise. */
export function cleanDelay(ms: unknown): number | null {
  if (typeof ms !== 'number' || !Number.isFinite(ms) || ms < 0 || ms > 10_000) return null
  return Math.round(ms)
}

/** The summary after [change]; the same object when nothing changed, so callers can skip a broadcast. */
export function reduceMirror(s: MirrorSummary, change: MirrorChange): MirrorSummary {
  const next = apply(s, change)
  return (Object.keys(next) as (keyof MirrorSummary)[]).every((k) => next[k] === s[k]) ? s : next
}

function apply(s: MirrorSummary, c: MirrorChange): MirrorSummary {
  switch (c.t) {
    case 'open':
      return { ...CLOSED_MIRROR, open: true, phoneId: c.phoneId, soundChoice: c.soundChoice }
    case 'closed':
      return s.open ? CLOSED_MIRROR : s
    case 'live':
      return s.open ? { ...s, live: true, control: c.control, phoneId: c.phoneId } : s
    case 'stopped':
      return { ...s, live: false, control: false, sound: false, delayMs: null }
    case 'control':
      return s.open && s.live ? { ...s, control: c.on } : s
    case 'sound':
      return s.open ? { ...s, sound: c.on } : s
    case 'soundChoice':
      return s.open ? { ...s, soundChoice: c.on } : s
    case 'recording':
      return { ...s, recordingSince: s.open ? c.since : null }
    case 'delay':
      return s.open && s.live ? { ...s, delayMs: cleanDelay(c.ms) } : s
  }
}

/** Whether the phone screen window is [phoneId]'s: its card shows the share and its controls only then. */
export function sharingFor(s: MirrorSummary, phoneId: string | null | undefined): boolean {
  return s.open && s.phoneId !== null && s.phoneId === phoneId
}

/** "Delay 46 ms, smooth": a click shows on the phone screen this fast. */
export function delayWords(ms: number): string {
  const feel = ms <= 80 ? 'smooth' : ms <= 160 ? 'fine' : 'slow'
  return `Delay ${ms} ms, ${feel}`
}

/** "0:42", "12:05", "1:02:05": how long a recording has run. */
export function elapsedWords(ms: number): string {
  const total = Math.max(0, Math.floor(ms / 1000))
  const h = Math.floor(total / 3600)
  const m = Math.floor((total % 3600) / 60)
  const sec = String(total % 60).padStart(2, '0')
  return h ? `${h}:${String(m).padStart(2, '0')}:${sec}` : `${m}:${sec}`
}

/** At most one delay a second reaches the summary. */
export const DELAY_EVERY_MS = 1000

/**
 * Lets the latest of many values through at most once per [everyMs]: the
 * first at once, then the newest one held back at the end of each wait.
 */
export class Latest<T> {
  private last = -Infinity
  private held: { value: T } | null = null
  private timer: unknown = null

  constructor(
    private readonly apply: (value: T) => void,
    private readonly everyMs = DELAY_EVERY_MS,
    private readonly now: () => number = Date.now,
    private readonly later: (run: () => void, ms: number) => unknown = setTimeout,
    private readonly cancel: (timer: unknown) => void = (t) => clearTimeout(t as ReturnType<typeof setTimeout>),
  ) {}

  offer(value: T) {
    this.held = { value }
    if (this.timer !== null) return
    const wait = this.last + this.everyMs - this.now()
    if (wait <= 0) return this.flush()
    this.timer = this.later(() => {
      this.timer = null
      this.flush()
    }, wait)
  }

  /** Drops what is held, as when the window closes. */
  clear() {
    if (this.timer !== null) this.cancel(this.timer)
    this.timer = null
    this.held = null
  }

  private flush() {
    const held = this.held
    if (!held) return
    this.held = null
    this.last = this.now()
    this.apply(held.value)
  }
}
