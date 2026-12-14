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
 * Whether to ask the phone to keep its screen on while this computer controls it
 * (screen.set `awake`): when chosen, and not while the picture is paused, since
 * nobody sees the phone from here then. Newer phones let it sleep on the pause
 * themselves; this is for phones that keep the screen on through it.
 */
export function mirrorAwake(chosen: boolean, paused: boolean): boolean {
  return chosen && !paused
}
