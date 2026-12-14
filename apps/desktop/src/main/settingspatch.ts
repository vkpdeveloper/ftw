import type { Look, NearbyRange, Settings } from '../shared/bridge'
import { BANNER_CORNERS, BANNER_DISPLAYS, BANNER_KEEP_S } from '../shared/banners'
import { HISTORY_KEEP_DAYS } from '../shared/history'

/** Settings that only take one of a few values. */
const CHOICES: Partial<Record<keyof Settings, readonly unknown[]>> = {
  look: ['paper', 'liquid'] satisfies Look[],
  nearbyRange: ['close', 'room', 'any'] satisfies NearbyRange[],
  nearbyGraceS: [15, 30, 60, 120],
  notifHistoryDays: HISTORY_KEEP_DAYS,
  bannerKeepS: BANNER_KEEP_S,
  bannerCorner: BANNER_CORNERS,
  bannerDisplay: BANNER_DISPLAYS,
}

/** Settings a window never sets directly: each changes only through its own action, which checks it. */
const OWN_ACTIONS: ReadonlySet<keyof Settings> = new Set<keyof Settings>(['agents', 'unlockWithPhone', 'sudoWithPhone', 'adminPromptsWithPhone', 'secretsWithPhone', 'secretApprover', 'sshWithPhone'])

/** Whether [value] has the same shape as the default [like]: same type, and for lists, all strings. */
function sameType(value: unknown, like: unknown): boolean {
  if (Array.isArray(like)) return Array.isArray(value) && value.every((item) => typeof item === 'string')
  return typeof value === typeof like && value !== null && !Array.isArray(value)
}

/**
 * The part of a settings change from a window that can be kept: keys the
 * defaults have, with a value of the default's type (and one of the allowed
 * values where there is a list). Anything else is dropped.
 */
export function cleanSettingsPatch(patch: unknown, defaults: Settings): Partial<Settings> {
  const clean: Partial<Record<keyof Settings, unknown>> = {}
  if (typeof patch !== 'object' || patch === null || Array.isArray(patch)) return {}
  for (const [key, value] of Object.entries(patch)) {
    if (!Object.hasOwn(defaults, key)) continue
    const name = key as keyof Settings
    if (OWN_ACTIONS.has(name)) continue
    if (!sameType(value, defaults[name])) continue
    const choices = CHOICES[name]
    if (choices && !choices.includes(value)) continue
    clean[name] = value
  }
  return clean as Partial<Settings>
}
