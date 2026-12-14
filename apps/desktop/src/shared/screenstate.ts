import type { PictureState } from './blackframe'
import type { ScreenHidden } from './protocol'

/** The picture over a veil: what kind of stop it is. */
export type VeilIcon = 'off' | 'lock' | 'hidden' | 'stopped' | 'reconnecting'

/** What the mirror says over the screen while the phone can't show it. */
export interface HiddenNote {
  title: string
  line?: string
  icon: VeilIcon
  /** Covers the picture only while it is black and nothing stands in for it. */
  onlyBlack?: true
}

const NOTES: Record<ScreenHidden, HiddenNote> = {
  off: { title: "The phone's screen is off", line: 'Wake it on the phone to see it here.', icon: 'off' },
  app_lock: { title: "This screen can't be shown", line: 'App lock is open on the phone. Unlock the app there.', icon: 'lock' },
  one_app: { title: "This screen can't be shown", line: 'Only one app is being shared. Share the entire screen to see everything.', icon: 'hidden', onlyBlack: true },
}

/**
 * The note for a `screen.state` from the phone, or null while the screen
 * shows. A reason this computer does not know still gets the plain title.
 */
export function hiddenNote(message: unknown): HiddenNote | null {
  if (!message || typeof message !== 'object') return null
  const { shown, reason } = message as { shown?: unknown; reason?: unknown }
  if (shown !== false) return null
  if (typeof reason === 'string' && Object.hasOwn(NOTES, reason)) return NOTES[reason as ScreenHidden]
  return { title: "This screen can't be shown", icon: 'hidden' }
}

/**
 * The phone's note as the window shows it, given what the picture shows.
 * `one_app` is meant for a share of one app whose app left the screen, but
 * some phones send it during a share of the entire screen too, as a
 * notification drops down. So it covers the picture only once the picture
 * is black and no kept picture stands in for it; while the picture still
 * shows something, it stays in view. Other reasons cover it as before.
 */
export function shownNote(note: HiddenNote | null, picture: PictureState): HiddenNote | null {
  if (!note?.onlyBlack) return note
  return picture.black && !picture.held ? note : null
}

/**
 * Where the share is: waiting for the phone, showing it, its connection
 * dropped and the share waits to be taken back (`screenResume`), or over.
 */
export type MirrorStage = { kind: 'asking' } | { kind: 'live' } | { kind: 'reconnecting' } | { kind: 'ended'; reason: 'denied' | 'failed' | 'stopped' }

/** What the window says while the share waits for the connection to come back. */
export const RECONNECTING: HiddenNote = { title: 'Reconnecting…', line: "The phone's screen will be back in a moment.", icon: 'reconnecting' }

/** What the window says when a share ends, by why. */
const ENDED: Record<Extract<MirrorStage, { kind: 'ended' }>['reason'], HiddenNote> = {
  denied: { title: 'Sharing was turned down on the phone', line: 'Allow screen sharing on the phone to watch it here.', icon: 'stopped' },
  failed: { title: 'The phone could not share its screen', line: 'Make sure CalmOS on the phone is up to date, then try again.', icon: 'stopped' },
  stopped: { title: 'Sharing stopped on the phone', icon: 'stopped' },
}

/** The phone feature behind the Unlock button. */
export const WAKE_FEATURE = 'screenWake'
/** The button over a screen that is off: it turns the phone's screen on and brings up its own unlock step. */
export const UNLOCK_LABEL = 'Unlock'
/** What the screen-off note says when it offers Unlock. */
export const UNLOCK_LINE = 'Unlock turns it on so face unlock can open it, or unlock it on the phone.'

/** Whether the note over the screen offers Unlock: the phone's screen is off and the phone can turn it on. */
export function offersUnlock(note: HiddenNote | null, stage: MirrorStage, canWake: boolean): boolean {
  return canWake && stage.kind === 'live' && note?.icon === 'off'
}

/** What the button over an ended share says, when it shows. */
export const TRY_AGAIN_LABEL = 'Try again'
export const SHARE_AGAIN_LABEL = 'Share again'

/**
 * Every ended share offers to ask the phone again: the prompt was turned down,
 * maybe by a stray tap, the share could not start, or it was stopped on the
 * phone and the window is still open. The phone asks the person each time.
 */
export function offersTryAgain(stage: MirrorStage): boolean {
  return stage.kind === 'ended'
}

/** What that button says: Share again after a share that ran and was stopped, Try again after one that never started. */
export function tryAgainLabel(stage: MirrorStage): string {
  return stage.kind === 'ended' && stage.reason === 'stopped' ? SHARE_AGAIN_LABEL : TRY_AGAIN_LABEL
}

/** How long the connecting screen waits before it says to allow sharing on the phone, in ms. */
export const CONNECT_HINT_MS = 3000

/** What the connecting screen says, over the phone's name. */
export const CONNECTING = { lead: 'Connecting to', hint: 'Allow screen sharing on the phone if it asks.', anyPhone: 'your phone' }

/**
 * What covers the screen, or null while the picture shows.
 *
 * - connecting: until the first picture is drawn. [asking] while the phone
 *   has not said yes yet, so the page can say to allow sharing there.
 * - note: the last picture, blurred, under one centred note: once the share
 *   is over, why; while it reconnects, that it will be back; while the phone
 *   hides its screen, the phone's reason.
 */
export type MirrorCover = { kind: 'connecting'; asking: boolean } | { kind: 'note'; note: HiddenNote } | null

export function mirrorCover(stage: MirrorStage, hidden: HiddenNote | null, pictured: boolean): MirrorCover {
  if (stage.kind === 'ended') return { kind: 'note', note: ENDED[stage.reason] }
  if (stage.kind === 'reconnecting') return { kind: 'note', note: RECONNECTING }
  if (stage.kind === 'asking') return { kind: 'connecting', asking: true }
  if (hidden) return { kind: 'note', note: hidden }
  return pictured ? null : { kind: 'connecting', asking: false }
}
