// Folders that open while a drag rests on them, as in Finder: hold the files
// over a folder and it opens, again and again as deep as you like, then drop.

/** How long a drag rests on a folder before it opens. The blink that warns of it (.spring in styles.css) ends then. */
export const SPRING_MS = 750
/** After a folder opened under the pointer, it has to move this far before what is there now counts. */
export const SETTLE_PX = 6
/** How long a drag may be off the page before it goes back to the folder it started in. */
export const LEFT_MS = 900

type Timer = ReturnType<typeof setTimeout>

export interface SpringHost {
  /** Opens the folder a drag rested on. */
  open(path: string): void
  /** What a drop would land in now: a folder under the pointer, or null for the one that is open. */
  target(path: string | null): void
  /** The drag left the page and did not come back. */
  left(): void
  later?: (run: () => void, ms: number) => Timer
  cancel?: (timer: Timer) => void
}

export class SpringLoad {
  private at: string | null = null
  private timer: Timer | null = null
  private leaving: Timer | null = null
  private point = { x: 0, y: 0 }
  /** Where the pointer was when a folder last opened under it, until it moves on. */
  private settled: { x: number; y: number } | null = null

  constructor(private readonly host: SpringHost) {}

  private later(run: () => void, ms: number): Timer {
    return (this.host.later ?? setTimeout)(run, ms) as Timer
  }

  private cancel(timer: Timer | null) {
    if (timer !== null) (this.host.cancel ?? clearTimeout)(timer)
  }

  /**
   * The drag is over [path], a folder it may go into, or null for anything
   * else. Called on every move and every few milliseconds while it rests.
   * [opens] is false for a target that only takes a drop (the Trash).
   */
  over(path: string | null, x: number, y: number, opens = true) {
    this.cancel(this.leaving)
    this.leaving = null
    this.point = { x, y }
    if (this.settled) {
      // The new folder's rows came up under a pointer at rest: opening one of them would run away with the drag.
      if (Math.hypot(x - this.settled.x, y - this.settled.y) < SETTLE_PX) path = null
      else this.settled = null
    }
    if (path === this.at) return
    this.aim(path)
    if (path !== null && opens) {
      this.timer = this.later(() => {
        this.timer = null
        this.settled = this.point
        this.aim(null)
        this.host.open(path)
      }, SPRING_MS)
    }
  }

  /** The drag went off the page. It may only be passing the edge, so the page waits a moment. */
  leave() {
    this.aim(null)
    if (this.leaving === null) {
      this.leaving = this.later(() => {
        this.end()
        this.host.left()
      }, LEFT_MS)
    }
  }

  /** Dropped or given up: nothing more opens. What it was over, or null for the open folder. */
  end(): string | null {
    const at = this.at
    this.cancel(this.leaving)
    this.leaving = null
    this.settled = null
    this.aim(null)
    return at
  }

  private aim(path: string | null) {
    this.cancel(this.timer)
    this.timer = null
    if (path === this.at) return
    this.at = path
    this.host.target(path)
  }
}
