/**
 * The mirror's delay readout: how long a click on the window's screen takes
 * to show on it, and roughly where that time goes.
 *
 * A click is timed from the pointer going down until the first picture the
 * phone captured after it put the finger down is drawn in the window. Both
 * ends are on this computer's clock, so no clocks need to agree. The phone
 * says which picture that is: the `control.touch` press asked with `time:
 * true` is answered with `ptsUs`, the time on the video stream's clock at
 * which the finger went down (newer phones, and only when the stream's clock
 * is one it can read). The split is partly measured, partly estimated:
 *
 * - link: the press's request to its answer, measured.
 * - this computer: the picture's arrival in the window to its drawing, measured.
 * - phone and video: what is left, an estimate. It holds the time the phone
 *   takes to capture and encode the picture and send it, and any wait for
 *   earlier input before the press went out.
 *
 * The picture timed is the first one captured after the touch, which an app
 * may take a frame or two more to answer. A still screen sends no new
 * picture for up to a second (200 ms on older phones), so a click that
 * changes nothing on the screen says nothing about the delay; its picture is
 * left out.
 */

/** How many recent clicks the readout takes the median of. */
export const DELAY_SAMPLES = 9

/** A press whose picture has not come by then is given up on. */
export const DELAY_WAIT_MS = 2_000

/**
 * The first picture after the touch captured later than this after it: the
 * screen did not change, and the phone only repeated a still picture.
 */
export const DELAY_CAPTURE_GAP_US = 120_000

/** No input for this long makes the next click a first tap after idle (shared/diagnostics.ts). */
export const DELAY_IDLE_MS = 5_000

/**
 * A press sent within this long of the last video arriving went out while the
 * phone's Wi-Fi was surely awake: it had just sent. Otherwise its Wi-Fi may
 * have dozed, and the press waited at the access point for it to wake.
 */
export const DELAY_AWAKE_MS = 60

/** Pictures kept for a press whose answer comes after its picture was drawn. */
const FRAMES_KEPT = 32

/** Medians of the last clicks, in ms; null where nothing was timed. */
export interface DelayStats {
  /** Pointer down to the picture drawn. */
  total: number | null
  /** The press's request to its answer. */
  link: number | null
  /** What is left for the phone and the video; an estimate. */
  phone: number | null
  /** The picture's arrival to its drawing. */
  desktop: number | null
  /** Clicks timed in full, of the last [DELAY_SAMPLES]. */
  clicks: number
  /** Clicks with a link time, of the last [DELAY_SAMPLES]. */
  links: number
}

export const NO_DELAY: DelayStats = { total: null, link: null, phone: null, desktop: null, clicks: 0, links: 0 }

/** The middle value, or the mean of the two middle values; null for none. */
export function median(values: readonly number[]): number | null {
  const sorted = values.filter((v) => Number.isFinite(v)).sort((a, b) => a - b)
  if (!sorted.length) return null
  const mid = sorted.length >> 1
  return sorted.length % 2 ? sorted[mid] : (sorted[mid - 1] + sorted[mid]) / 2
}

/** One click: [link] always, the rest when its picture was found. */
export interface DelaySample {
  link: number
  total?: number
  desktop?: number
}

/** The medians of [samples], the newest last, over the last [keep]. */
export function delayStats(samples: readonly DelaySample[], keep = DELAY_SAMPLES): DelayStats {
  const recent = samples.slice(-keep)
  const full = recent.filter((s) => s.total !== undefined && s.desktop !== undefined)
  const total = median(full.map((s) => s.total as number))
  return {
    total,
    link: median(recent.map((s) => s.link)),
    // Per click, so the parts of one click are taken from each other, never from another click's.
    phone: total === null ? null : median(full.map((s) => Math.max(0, (s.total as number) - s.link - (s.desktop as number)))),
    desktop: median(full.map((s) => s.desktop as number)),
    clicks: full.length,
    links: recent.length,
  }
}

interface Frame {
  ptsUs: number
  arrived: number
  drawn: number | null
}

interface Press {
  down: number
  sent: number | null
  link: number | null
  /** The stream time the finger went down at, once the phone said. */
  targetUs: number | null
  done: boolean
  /** The first input after [DELAY_IDLE_MS] with none. */
  idle: boolean
  /** Video arrived within [DELAY_AWAKE_MS] before the press went out. */
  awake: boolean
}

/**
 * Times clicks against the pictures. Exists only while the readout shows;
 * the window calls it as pictures arrive and are drawn, and as a press goes
 * out and is answered. Times are ms on one clock (performance.now, which
 * pointer events' timeStamp shares); picture times are the stream's µs.
 */
export class DelayMeter {
  private readonly frames: Frame[] = []
  private readonly presses: Press[] = []
  private readonly samples: DelaySample[] = []
  /** The last input in the window (a press, a key, the wheel); null before any. */
  private lastInput: number | null = null
  /** When video last arrived; null before any. */
  private lastVideo: number | null = null

  constructor(
    /** A click was timed: the medians as they are now. */
    private readonly changed: (stats: DelayStats) => void,
    private readonly keep = DELAY_SAMPLES,
    /** A click was timed to its picture: its click to picture time, and whether it came after idle. */
    private readonly timed?: (total: number, idle: boolean) => void,
    /** A press was answered: its round trip, and whether video had just arrived when it went out ([DELAY_AWAKE_MS]). */
    private readonly linked?: (link: number, awake: boolean) => void,
  ) {}

  /** Other input in the window at [at]: a key, the wheel, a button. A press counts itself. */
  input(at: number) {
    if (Number.isFinite(at)) this.lastInput = this.lastInput === null ? at : Math.max(this.lastInput, at)
  }

  /** A picture came in, before it is decoded. */
  arrived(ptsUs: number, at: number) {
    if (Number.isFinite(at)) this.lastVideo = this.lastVideo === null ? at : Math.max(this.lastVideo, at)
    this.frames.push({ ptsUs, arrived: at, drawn: null })
    if (this.frames.length > FRAMES_KEPT) this.frames.shift()
  }

  /** A picture was drawn in the window. */
  drawn(ptsUs: number, at: number) {
    const frame = this.findFrame(ptsUs)
    if (!frame) return
    frame.drawn = at
    // A copy: a timed press leaves the list.
    for (const press of [...this.presses]) if (!press.done && press.targetUs !== null) this.match(press, frame)
    this.sweep(at)
  }

  /** The pointer went down on the screen at [at]; the press goes out later. */
  press(at: number): Press {
    this.sweep(at)
    const idle = this.lastInput !== null && at - this.lastInput >= DELAY_IDLE_MS
    this.input(at)
    const press: Press = { down: at, sent: null, link: null, targetUs: null, done: false, idle, awake: false }
    this.presses.push(press)
    return press
  }

  /** The press went out to the phone. */
  sent(press: Press, at: number) {
    press.sent = at
    press.awake = this.lastVideo !== null && at - this.lastVideo <= DELAY_AWAKE_MS
  }

  /**
   * The phone answered the press. [ptsUs]: the stream time it put the finger
   * down at, from a phone that says; without it only the link is timed.
   */
  answered(press: Press, at: number, ptsUs?: unknown) {
    if (press.done || press.sent === null) return
    press.link = Math.max(0, at - press.sent)
    this.linked?.(press.link, press.awake)
    if (typeof ptsUs !== 'number' || !Number.isFinite(ptsUs) || ptsUs < 0) return this.finish(press)
    press.targetUs = ptsUs
    // The picture may have been drawn before the answer came.
    for (const frame of this.frames) {
      if (frame.drawn !== null && this.match(press, frame)) return
    }
  }

  /** The press went nowhere (refused, or the phone went away). */
  failed(press: Press) {
    press.done = true
    this.drop()
  }

  private findFrame(ptsUs: number): Frame | null {
    for (let i = this.frames.length - 1; i >= 0; i--) if (this.frames[i].ptsUs === ptsUs) return this.frames[i]
    return null
  }

  /** True when [frame] is the press's picture, and the click is timed. */
  private match(press: Press, frame: Frame): boolean {
    if (press.targetUs === null || frame.drawn === null || frame.ptsUs < press.targetUs) return false
    // Pictures are drawn in order, so the first one at or after the touch is the one.
    if (frame.ptsUs - press.targetUs > DELAY_CAPTURE_GAP_US) {
      this.finish(press)
      return true
    }
    this.finish(press, { total: Math.max(0, frame.drawn - press.down), desktop: Math.max(0, frame.drawn - frame.arrived) })
    return true
  }

  private finish(press: Press, picture?: { total: number; desktop: number }) {
    if (press.done) return
    press.done = true
    if (picture) this.timed?.(picture.total, press.idle)
    if (press.link !== null) {
      this.samples.push(picture ? { link: press.link, ...picture } : { link: press.link })
      if (this.samples.length > this.keep) this.samples.shift()
      this.changed(delayStats(this.samples, this.keep))
    }
    this.drop()
  }

  /** Presses with no picture after [DELAY_WAIT_MS] are timed for the link alone. */
  private sweep(now: number) {
    for (const press of [...this.presses]) if (!press.done && now - press.down > DELAY_WAIT_MS) this.finish(press)
    this.drop()
  }

  private drop() {
    for (let i = this.presses.length - 1; i >= 0; i--) if (this.presses[i].done) this.presses.splice(i, 1)
  }

  get stats(): DelayStats {
    return delayStats(this.samples, this.keep)
  }
}

export type DelayPress = ReturnType<DelayMeter['press']>

/** What the readout says: a short [text], and [lines] that explain it. */
export interface DelayReadout {
  text: string
  lines: string[]
}

const ms = (v: number) => `${Math.round(v)} ms`

/**
 * The readout for [stats]; [control]: clicks on the screen reach the phone.
 * [relayed]: the link runs over Tailscale through a relay server, which the
 * readout notes, as it explains a longer delay.
 */
export function delayReadout(stats: DelayStats, control: boolean, relayed = false): DelayReadout {
  const readout = delayOnly(stats, control)
  if (!relayed) return readout
  return {
    text: `${readout.text} · relayed`,
    lines: [...readout.lines, 'Tailscale goes through a relay server to this phone, not directly, which adds delay. The share starts at a lower quality and sharpens as the link keeps up.'],
  }
}

function delayOnly(stats: DelayStats, control: boolean): DelayReadout {
  if (stats.total !== null) {
    const lines = [`Click to picture: ${ms(stats.total)}, the median of the last ${stats.clicks === 1 ? 'click' : `${stats.clicks} clicks`}`]
    if (stats.link !== null) lines.push(`Link round trip: ${ms(stats.link)}, measured`)
    if (stats.phone !== null) lines.push(`Phone and video: about ${ms(stats.phone)}, estimated from the rest`)
    if (stats.desktop !== null) lines.push(`This computer: ${ms(stats.desktop)} to decode and draw, measured`)
    return { text: ms(stats.total), lines }
  }
  if (stats.link !== null) {
    return {
      text: `link ${ms(stats.link)}`,
      lines: [
        `Link round trip: ${ms(stats.link)}, the median of the last ${stats.links === 1 ? 'click' : `${stats.links} clicks`}`,
        'The full click to picture time shows once a click changes the screen, on phones with the latest CalmOS.',
      ],
    }
  }
  return {
    text: '– ms',
    lines: [control ? 'Click the screen to time the delay.' : 'The delay is timed from clicks, which need control of the phone.'],
  }
}

/** Where the readout sits: right of the phone buttons when there is room, otherwise just above their right end. */
export function delayPlace(
  window: { width: number },
  nav: { x: number; y: number; width: number; height: number },
  width = DELAY_WIDTH,
  height = DELAY_HEIGHT,
): { x: number; y: number; width: number; height: number } {
  const gap = 8
  const beside = nav.x + nav.width + gap
  if (beside + width + gap <= window.width) return { x: beside, y: Math.round(nav.y + (nav.height - height) / 2), width, height }
  return { x: Math.max(gap, nav.x + nav.width - width), y: nav.y - height - 4, width, height }
}

export const DELAY_WIDTH = 64
/** Wide enough for the readout with its relayed note. */
export const DELAY_WIDTH_RELAYED = 132
export const DELAY_HEIGHT = 20

/** How a click to picture time feels: Fast under 80 ms, OK under 150 ms, Slow from there. */
export type DelaySpeed = 'Fast' | 'OK' | 'Slow'

export function delaySpeed(ms: number): DelaySpeed {
  const shown = Math.round(ms)
  return shown < 80 ? 'Fast' : shown < 150 ? 'OK' : 'Slow'
}

/** The chip's word: how fast clicks show once one is timed in full, else just Delay; the numbers are in its tooltip ([delayReadout]). */
export function delayChipText(stats: DelayStats, relayed = false): string {
  const word = stats.total !== null ? delaySpeed(stats.total) : 'Delay'
  return relayed ? `${word} · relayed` : word
}
