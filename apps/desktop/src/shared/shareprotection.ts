// A short note in the mirror that points to the phone's Developer options
// switch that stops notifications blacking out the share. From Android 15 a
// phone blacks out the whole capture while a notification shows, unless
// Disable screen share protections is on. Newer phones say in their share
// reply whether it is on (`mirror.protection`); for the rest the note waits
// until the picture first goes fully black while a good one is kept
// (blackframe.ts). Pure, so tests can run it.

/** Both: the phone says in its screen.start and screen.resume replies whether the protection is on. */
export const PROTECTION_FEATURE = 'mirror.protection'

/**
 * What is known of the phone's protection: what it said ([on], [off],
 * [unknown]: it could not read the setting), [none] for a phone that lists
 * the feature and says nothing (below Android 15, where there is no such
 * protection), and [old] for a phone that doesn't list it.
 */
export type PhoneProtection = 'on' | 'off' | 'unknown' | 'none' | 'old'

export const PROTECTION_TITLE = 'Notifications black out the mirror'
export const PROTECTION_LINE = "Turn on Disable screen share protections in the phone's Developer options to see them here."

/**
 * What a share reply says, from its [field] and whether the phone [listed]
 * the feature. A taken-back share that says nothing keeps what was known
 * before ([was]), as the phone is the same.
 */
export function phoneProtection(field: unknown, listed: boolean, was: PhoneProtection | null = null): PhoneProtection {
  if (field === 'on' || field === 'off' || field === 'unknown') return field
  if (field !== undefined && field !== null) return 'unknown'
  if (was) return was
  return listed ? 'none' : 'old'
}

export interface HintInput {
  phone: PhoneProtection
  /** The kept picture has stood in for a black one at least once in this share. */
  heldOnce: boolean
  /** Closed with Got it in this share. */
  closed: boolean
  /** Don't show again, kept on this computer. */
  neverAgain: boolean
}

/**
 * Whether the note is wanted: at once for a phone that says the protection
 * is on, and for one that can't tell or doesn't say only once the picture
 * has gone black while a good one was kept. Never for a phone with the
 * protection off or without it, and never once closed or turned off.
 */
export function wantsHint({ phone, heldOnce, closed, neverAgain }: HintInput): boolean {
  if (closed || neverAgain) return false
  switch (phone) {
    case 'on':
      return true
    case 'unknown':
    case 'old':
      return heldOnce
    case 'off':
    case 'none':
      return false
  }
}

/**
 * The note over one share: it shows at most once. While [visible] is false
 * (no live picture, or a note covers the screen) it waits; once it has
 * shown and is no longer wanted, it is gone for the rest of the share.
 */
export class ProtectionHint {
  private shown = false
  private over = false

  /** Whether the note shows now. The same answer for the same input, so it may run on each render. */
  next(input: HintInput, visible: boolean): boolean {
    if (this.over) return false
    const want = wantsHint(input)
    if (this.shown && !want) {
      this.over = true
      return false
    }
    if (want && visible) {
      this.shown = true
      return true
    }
    return false
  }

  /** A new share: the note may show again, unless turned off for good. */
  reset() {
    this.shown = false
    this.over = false
  }
}
