// Whether the person is controlling the phone from the mirror right now: the
// pointer is on the phone's screen and moved, clicked, scrolled or typed lately.
// While it is, the window tells a phone that lists `interactiveVideo` to keep
// less video waiting (`screen.set` with `interactive`), so a tap shows sooner;
// once idle or away, the usual targets come back. Pure, for the renderer's hook.

/** No input for this long and the person is only watching again. */
export const INTERACTIVE_IDLE_MS = 3000

export class InteractiveWatch {
  private over = false
  private last = Number.NEGATIVE_INFINITY

  constructor(private readonly idleMs = INTERACTIVE_IDLE_MS) {}

  /** The pointer moved, pressed or scrolled on the screen: it is over it, and active. */
  pointer(now: number): void {
    this.over = true
    this.last = now
  }

  /** A key went to the phone; counts only with the pointer on the screen. */
  key(now: number): void {
    if (this.over) this.last = now
  }

  /** The pointer left the screen. */
  leave(): void {
    this.over = false
  }

  on(now: number): boolean {
    return this.over && now - this.last < this.idleMs
  }

  /** Milliseconds until [on] turns false by itself, or null when it is off already. */
  dueIn(now: number): number | null {
    return this.on(now) ? Math.max(0, this.last + this.idleMs - now) : null
  }
}
