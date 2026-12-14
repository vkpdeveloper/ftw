/**
 * Pausing the phone's screen video while nobody can see it: the mirror
 * window minimized, hidden, or reported hidden by the page (fully covered,
 * on systems that tell). The phone then stops feeding its encoder, which
 * saves its battery, its heat and the link, and starts again with a key
 * frame when the window shows (screen.set `paused`, newer phones).
 *
 * Only the picture pauses. The phone's sound (mirror.audio) runs on its own
 * stream and keeps playing in the background, and the live camera and the
 * virtual camera run on the camera's stream, never the screen's; neither
 * keeps the picture going. What does: a recording of the window's picture,
 * which needs every frame even while the window is out of sight.
 */

/** Hidden for this long before the phone is asked to pause, so a quick minimize and restore asks nothing. */
export const PAUSE_AFTER_MS = 600

export interface PauseInputs {
  /** The share runs. */
  live: boolean
  /** The window is minimized or hidden (the main process says), or the page is hidden. */
  hidden: boolean
  /** The window's picture is being recorded to a video. */
  recording: boolean
}

/** Whether the phone should stop sending the picture now. */
export function shouldPauseMirror({ live, hidden, recording }: PauseInputs): boolean {
  return live && hidden && !recording
}

/** Whether the window can't be seen: the main process's word, or the page's own. */
export function mirrorHidden(windowShown: boolean, pageVisibility: string): boolean {
  return !windowShown || pageVisibility === 'hidden'
}

/**
<<<<<<< HEAD
 * Whether to ask the phone to keep its screen on while this computer controls it
 * (screen.set `awake`): when chosen, and not while the picture is paused, since
 * nobody sees the phone from here then. Newer phones let it sleep on the pause
 * themselves; this is for phones that keep the screen on through it.
 */
export function mirrorAwake(chosen: boolean, paused: boolean): boolean {
  return chosen && !paused
=======
 * Whether the link carrying the share is watched as live (2 s pings, dead
 * after 6 s of silence, Peer.live). A live picture sends frames all the time,
 * so silence there means the link is gone. A paused picture sends none, and
 * the phone's sound sends nothing in silence either, so while the picture is
 * paused the link goes back to the usual pings and limit: a still, quiet,
 * paused share never looks dropped, and the phone's radio is not woken every
 * 2 s for nothing.
 *
 * The picture is paused when the phone echoed `paused: true` to this
 * window's `screen.set` (the window is out of sight), or when the phone said
 * in `screen.state` that it paused for its own reasons (`paused: true`, the
 * phone's screen is off; newer phones). Older phones never echo or say it,
 * so their shares stay live as before.
 */
export class MirrorLiveWatch<Link extends object> {
  private windowPaused = false
  private readonly phonePaused = new WeakMap<Link, boolean>()

  /** A share is asked for on [link] (`screen.start` or `screen.resume`): it starts sending, whatever an earlier share said. */
  asking(link: Link): void {
    this.phonePaused.delete(link)
  }

  /** A share's stream was taken: a new or taken-back share sends until a pause is asked again. */
  started(): void {
    this.windowPaused = false
  }

  /** The phone's reply to this window's `screen.set`: its `paused` echo, when it has one. */
  setReply(reply: unknown): void {
    const paused = reply && typeof reply === 'object' ? (reply as { paused?: unknown }).paused : undefined
    if (typeof paused === 'boolean') this.windowPaused = paused
  }

  /** A `screen.state` from the phone on [link]. */
  screenState(link: Link, message: unknown): void {
    const m = message && typeof message === 'object' ? (message as { shown?: unknown; paused?: unknown }) : {}
    this.phonePaused.set(link, m.shown === false && m.paused === true)
  }

  /** Whether the share on [link] is watched as live now. */
  live(link: Link): boolean {
    return !this.windowPaused && this.phonePaused.get(link) !== true
  }
>>>>>>> battery-mirror
}
