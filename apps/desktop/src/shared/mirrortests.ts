// The phone screen window's test switches, beside "Low-latency encoder (test)":
// each off by default, saved with the window's other choices, and offered only
// for a phone that lists `mirrorTests`. Each is a field of the same name in
// `screen.start` (sent only when on) and `screen.set` (sent when switched
// during a share); the phone echoes what runs.

import type { MirrorPrefs } from './mirrorframe'

export type MirrorTest = 'frameRate60' | 'threadBoost' | 'thermal'

export const MIRROR_TESTS: readonly { key: MirrorTest; label: string }[] = [
  /** The encoder is told 60 frames a second, the rate it really gets, instead of 30. */
  { key: 'frameRate60', label: 'Encoder at 60 frames a second (test)' },
  /** The phone's link threads run at display priority during the share. */
  { key: 'threadBoost', label: 'Link threads at display priority (test)' },
  /** Android 10+: the share eases off as the phone heats up. */
  { key: 'thermal', label: 'Ease off when the phone is hot (test)' },
]

export type MirrorTestSwitches = Record<MirrorTest, boolean>

export function testSwitches(prefs: Pick<MirrorPrefs, MirrorTest>): MirrorTestSwitches {
  return { frameRate60: prefs.frameRate60, threadBoost: prefs.threadBoost, thermal: prefs.thermal }
}

/** The switches that are on, for `screen.start`; older phones ignore them. */
export function startTests(prefs: Pick<MirrorPrefs, MirrorTest>): Partial<MirrorTestSwitches> {
  const out: Partial<MirrorTestSwitches> = {}
  for (const { key } of MIRROR_TESTS) if (prefs[key]) out[key] = true
  return out
}

/** The switches that changed since [asked], for `screen.set`; null when none did. */
export function changedTests(asked: MirrorTestSwitches, prefs: Pick<MirrorPrefs, MirrorTest>): Partial<MirrorTestSwitches> | null {
  const out: Partial<MirrorTestSwitches> = {}
  let any = false
  for (const { key } of MIRROR_TESTS) {
    if (asked[key] !== prefs[key]) {
      out[key] = prefs[key]
      any = true
    }
  }
  return any ? out : null
}
