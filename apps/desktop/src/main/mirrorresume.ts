/**
 * How long a screen share whose connection dropped waits to be taken back,
 * in ms: a little under the phone's 25 s hold, so an ask is never refused
 * for coming late.
 */
export const RESUME_WAIT_MS = 24_000

/** Whether a share from a phone that listed [phoneFeatures] can be taken back after a drop (`screenResume`). */
export const canResume = (phoneFeatures: readonly string[]): boolean => phoneFeatures.includes('screenResume')

interface Held {
  phoneId: string
  stream: number
  /** screen.resume is on its way. */
  asking: boolean
}

/**
 * A phone screen share whose connection dropped, held while the link dials
 * the phone again: which phone and stream to ask `screen.resume` for once
 * that phone says hello again, and when to give up. The phone holds the
 * share for this computer alone, with nothing captured or sent meanwhile.
 */
export class MirrorResume {
  private held: Held | null = null
  private timer: ReturnType<typeof setTimeout> | null = null

  constructor(
    /** The share did not come back in time: the window says it ended. */
    private readonly giveUp: () => void,
    private readonly waitMs = RESUME_WAIT_MS,
  ) {}

  /** A share waits to be taken back. */
  get waiting(): boolean {
    return this.held !== null
  }

  /**
   * The session carrying the share on [stream] closed. True when the share
   * now waits to be taken back; false when it ends as before (a phone that
   * can't resume).
   */
  dropped(phoneId: string, stream: number, phoneFeatures: readonly string[]): boolean {
    this.cancel()
    if (!canResume(phoneFeatures)) return false
    this.held = { phoneId, stream, asking: false }
    this.timer = setTimeout(() => {
      if (!this.held) return
      this.cancel()
      this.giveUp()
    }, this.waitMs)
    return true
  }

  /**
   * [phoneId] said hello on a new session: the stream to ask `screen.resume`
   * for, or null. Asked once until [retry]. A phone that no longer lists the
   * feature (its Phone screen switch went off) ends the share.
   */
  take(phoneId: string, phoneFeatures: readonly string[]): number | null {
    const held = this.held
    if (!held || held.asking || held.phoneId !== phoneId) return null
    if (!canResume(phoneFeatures)) {
      this.cancel()
      this.giveUp()
      return null
    }
    held.asking = true
    return held.stream
  }

  /** The new session dropped too before the phone answered: the next hello asks again, while time is left. */
  retry() {
    if (this.held) this.held.asking = false
  }

  /** The share came back, the phone said no, or the window closed: nothing waits. */
  cancel() {
    if (this.timer) clearTimeout(this.timer)
    this.timer = null
    this.held = null
  }
}
