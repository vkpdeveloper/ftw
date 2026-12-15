// What a device says about itself on its account connection, and the two
// signals devices pass each other through it (docs/companion-protocol-relay.md,
// "Your devices"). Pure, so `bun test` covers every rule the relay enforces.

import { isRegion, type Region } from './region'

export type DeviceRole = 'phone' | 'computer'

export interface Device {
  /** The device's static public key, lowercase hex: its identity on every route. */
  key: string
  name: string
  platform: string
  role: DeviceRole
}

/** A device in the account's list: [Device] and when its connection opened (Unix ms). */
export interface Listed extends Device {
  since: number
}

/** A signal as the relay forwards it: `to` becomes the sender's key as `from`. */
export type Signal = { t: 'call'; to: string; region: Region; pair?: true } | { t: 'pair'; to: string }

const KEY_RE = /^[0-9a-f]{64}$/
const PLATFORM_RE = /^[a-z]{1,16}$/
/** Most characters a device name keeps. */
const MAX_NAME = 64
/** Signals are short: anything longer is not one. */
export const MAX_SIGNAL = 256

export function isRole(value: unknown): value is DeviceRole {
  return value === 'phone' || value === 'computer'
}

/** The device a `GET /v1/account` names in its query, or null when any part is not valid. */
export function deviceFromQuery(params: URLSearchParams): Device | null {
  const key = params.get('key') ?? ''
  const role = params.get('role')
  const platform = params.get('platform') ?? ''
  // Control characters are dropped, so a name cannot break a line where it shows.
  const name = [...(params.get('name') ?? '').replace(/\p{Cc}/gu, '').trim()].slice(0, MAX_NAME).join('').trim()
  if (!KEY_RE.test(key) || !isRole(role) || !PLATFORM_RE.test(platform) || !name) return null
  return { key, name, platform, role }
}

/**
 * The signal in [text] from a device in [role], or null for anything the
 * relay drops: a call comes only from a computer, a pair only from a phone.
 */
export function signalOf(text: string, role: DeviceRole): Signal | null {
  if (text.length > MAX_SIGNAL) return null
  let message: unknown
  try {
    message = JSON.parse(text)
  } catch {
    return null
  }
  if (!message || typeof message !== 'object') return null
  const { t, to, region, pair } = message as Record<string, unknown>
  if (typeof to !== 'string' || !KEY_RE.test(to)) return null
  if (t === 'call' && role === 'computer' && isRegion(region)) return pair === true ? { t, to, region, pair } : { t, to, region }
  if (t === 'pair' && role === 'phone') return { t, to }
  return null
}

/** The role a signal goes to: the other one. */
export function targetRole(signal: Signal): DeviceRole {
  return signal.t === 'call' ? 'phone' : 'computer'
}

/** What the receiver gets: the signal without `to`, with the sender's key as `from`. */
export function delivered(signal: Signal, from: string): string {
  const { to: _to, ...rest } = signal
  return JSON.stringify({ ...rest, from })
}
