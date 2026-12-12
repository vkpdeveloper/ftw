import type { Snapshot } from '../shared/bridge'

/** What the fan-out needs of a window; an Electron BrowserWindow fits. */
export interface StateWindow {
  isDestroyed(): boolean
  isVisible(): boolean
  isMinimized(): boolean
  webContents: { send(channel: string, ...args: unknown[]): void }
}

/**
 * Sends the state snapshot to the windows that can show it. A hidden or
 * minimised window (main in the tray, the bar, the call card, the banners)
 * gets nothing while it is out of sight, only a mark that it is behind, and
 * the newest snapshot once it shows again ([catchUp]). During a transfer the
 * snapshot goes out up to ten times a second; a window nobody sees should not
 * parse and render each one.
 *
 * [wakeKey] names the few parts a hidden window still acts on (which phone,
 * whether it is connected, what it offers): when that changes, hidden windows
 * get the snapshot too, so main still warms its lists on connect while it
 * sits in the tray.
 */
export class StateFanout<S> {
  private readonly behind = new WeakSet<StateWindow>()
  /** The wake key of the last snapshot each window got. */
  private readonly keys = new WeakMap<StateWindow, string>()

  constructor(private readonly wakeKey: (snap: S) => string = () => '') {}

  /** Sends [snap] to every window on screen, and to hidden ones whose wake key moved; the rest are marked behind. */
  send(snap: S, windows: Iterable<StateWindow>) {
    let key: string | null = null
    for (const win of windows) {
      if (win.isDestroyed()) continue
      key ??= this.wakeKey(snap)
      if (onScreen(win) || this.keys.get(win) !== key) this.deliver(win, snap, key)
      else this.behind.add(win)
    }
  }

  /**
   * A window is about to show, or has just shown: it gets the newest snapshot
   * if it missed one. Safe to call more than once; only a window behind is sent to.
   */
  catchUp(win: StateWindow, snap: () => S) {
    if (win.isDestroyed() || !this.behind.has(win)) return
    const now = snap()
    this.deliver(win, now, this.wakeKey(now))
  }

  /** The window read [snap] itself (its first snapshot, asked for as it loads). */
  read(win: StateWindow, snap: S) {
    this.behind.delete(win)
    this.keys.set(win, this.wakeKey(snap))
  }

  /** Whether [win] missed a snapshot while out of sight. */
  isBehind(win: StateWindow): boolean {
    return this.behind.has(win)
  }

  private deliver(win: StateWindow, snap: S, key: string) {
    this.behind.delete(win)
    this.keys.set(win, key)
    win.webContents.send('state', snap)
  }
}

const onScreen = (win: StateWindow) => win.isVisible() && !win.isMinimized()

/**
 * What a hidden window still acts on: the main window warms its lists when a
 * phone connects, drops the answers of a phone that was unpaired and asks again
 * for what a view shows when its phone comes back. Everything else waits until
 * the window shows.
 */
export function snapshotWakeKey(snap: Snapshot): string {
  const phone = snap.phone
  return JSON.stringify([snap.phones.map((p) => p.id), phone?.id ?? null, !!phone?.connected, phone?.connected ? phone.features : []])
}
