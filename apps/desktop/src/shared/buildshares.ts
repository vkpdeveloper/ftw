// What a phone's build of CalmOS can't share at all, as opposed to what is
// only switched off. The Play build leaves texts, call history and phone
// files out: it lists none of them in hello, and asking for one answers
// `unsupported` before anything else, while a full build with the switch off
// answers `denied`. Pure, so main, every window and tests agree on what hides.

import type { View } from './bridge'
import type { Feature, RequestType } from './protocol'

export type Unshared = 'texts' | 'calllog' | 'phonefiles'

/** In the order the Settings line names them. */
export const UNSHARED: readonly Unshared[] = ['texts', 'calllog', 'phonefiles']

/** What hello lists when the phone shares it, and the cheap request that answers `unsupported` when its build can't. */
export const BUILD_PROBES: Record<Unshared, { feature: Feature; request: RequestType; params: object }> = {
  texts: { feature: 'sms', request: 'sms.threads', params: { limit: 1 } },
  calllog: { feature: 'calllog', request: 'calllog.list', params: { limit: 1 } },
  phonefiles: { feature: 'phonefiles', request: 'files.roots', params: {} },
}

const NAMES: Record<Unshared, string> = { texts: 'texts', calllog: 'call history', phonefiles: 'phone files' }

/** The pages that can't work at all on a phone whose build leaves these out. */
const PAGES: Partial<Record<Unshared, View>> = { texts: 'messages', phonefiles: 'files' }

/**
 * shared: hello lists it, or the phone answered (anything but `unsupported`
 * means the build has it, maybe switched off). unsupported: the build can't.
 * unknown: no answer worth keeping (away, timed out, busy).
 */
export type ProbeOutcome = 'shared' | 'unsupported' | 'unknown'

/** The outcome of a probe's error code, or of a reply when [code] is null. */
export function outcomeOf(code: string | null): ProbeOutcome {
  if (code === null || code === 'denied' || code === 'not_found') return 'shared'
  return code === 'unsupported' ? 'unsupported' : 'unknown'
}

/** What to ask about now: what hello leaves out. What it lists is shared. */
export function toProbe(features: readonly string[]): { listed: Unshared[]; missing: Unshared[] } {
  const listed = UNSHARED.filter((kind) => features.includes(BUILD_PROBES[kind].feature))
  return { listed, missing: UNSHARED.filter((kind) => !listed.includes(kind)) }
}

/** [current] after learning [outcome] for [kind]; the same array when nothing changed. */
export function nextUnshared(current: readonly Unshared[] | undefined, kind: Unshared, outcome: ProbeOutcome): readonly Unshared[] {
  const now = current ?? []
  if (outcome === 'unknown') return now
  const has = now.includes(kind)
  if (outcome === 'unsupported' ? has : !has) return now
  const next = new Set(outcome === 'unsupported' ? [...now, kind] : now.filter((k) => k !== kind))
  return UNSHARED.filter((k) => next.has(k))
}

/** Pages to leave out of the dock and the View menu. */
export function hiddenViews(unshared: readonly Unshared[] | undefined): View[] {
  return (unshared ?? []).flatMap((kind) => PAGES[kind] ?? [])
}

/** Where a page that can't work for this phone lands instead. */
export function landOn(view: View, unshared: readonly Unshared[] | undefined): View {
  return hiddenViews(unshared).includes(view) ? 'home' : view
}

/** Whether "Text back" can work: only a build that shares texts. */
export const canTextBack = (unshared: readonly Unshared[] | undefined) => !(unshared ?? []).includes('texts')

/** The one line under the phone in Settings > Phones, or null when its build shares everything. */
export function unsharedNote(unshared: readonly Unshared[] | undefined): string | null {
  const names = UNSHARED.filter((kind) => (unshared ?? []).includes(kind)).map((kind) => NAMES[kind])
  if (!names.length) return null
  const list = names.length === 1 ? names[0] : `${names.slice(0, -1).join(', ')} or ${names[names.length - 1]}`
  return `This build of CalmOS doesn't share ${list}.`
}

/** A stable key for [unshared], for selectors that must return a plain value. */
export const unsharedKey = (unshared: readonly Unshared[] | undefined) => (unshared ?? []).join(',')

export const parseUnsharedKey = (key: string): Unshared[] => UNSHARED.filter((kind) => key.split(',').includes(kind))
