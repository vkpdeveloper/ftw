import type { ScreenHidden } from './protocol'

/** What the mirror says over the screen while the phone can't show it. */
export interface HiddenNote {
  title: string
  line?: string
}

const NOTES: Record<ScreenHidden, HiddenNote> = {
  off: { title: "The phone's screen is off", line: 'Wake it on the phone to see it here.' },
  app_lock: { title: "This screen can't be shown", line: 'App lock is open on the phone. Unlock the app there.' },
  one_app: { title: "This screen can't be shown", line: 'Only one app is being shared. Share the entire screen to see everything.' },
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
  return { title: "This screen can't be shown" }
}
