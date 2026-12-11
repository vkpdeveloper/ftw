// Nearby (`proximity` in docs/companion-protocol-remote.md): the phone's
// rotating beacon, and when its coming and going means dial now or lock.
// No Electron here, so the rules can be tested on their own.
import { createHmac, timingSafeEqual } from 'node:crypto'
import type { NearbyRange } from '../shared/bridge'

export const EPOCH_MS = 600_000
export const TOKEN_BYTES = 12
export const COMPANY_ID = 0xffff
/** A phone seen again after this long counts as just arrived, for a quick dial. */
export const ARRIVED_AFTER_MS = 15_000
/** No heartbeat from the scanner for this long: it is not listening. */
export const SCANNER_SILENT_MS = 15_000

export const RANGE_DBM: Record<NearbyRange, number | null> = { close: -65, room: -80, any: null }
export const GRACE_CHOICES = [15, 30, 60, 120] as const

/** The 12 bytes the phone sends during [epoch]. */
export function beaconToken(key: Buffer, epoch: number): Buffer {
  const message = Buffer.alloc(11 + 8)
  message.write('calmos-near', 0, 'ascii')
  message.writeBigUInt64BE(BigInt(Math.max(0, Math.floor(epoch))), 11)
  return createHmac('sha256', key).update(message).digest().subarray(0, TOKEN_BYTES)
}

/** True when [payload] is this phone's token now, or a period either side of now. */
export function matchesBeacon(payload: Buffer, key: Buffer, now: number, epochMs = EPOCH_MS): boolean {
  if (payload.length !== TOKEN_BYTES) return false
  const epoch = Math.floor(now / epochMs)
  return [epoch, epoch - 1, epoch + 1].some((e) => timingSafeEqual(beaconToken(key, e), payload))
}

export type ScanLine =
  | { kind: 'ready' }
  | { kind: 'tick' }
  | { kind: 'off'; reason: string }
  | { kind: 'adv'; payload: Buffer; rssi: number }

/**
 * One line from a scanner helper: `READY`, `TICK`, `OFF <reason>`, or
 * `ADV <company id hex> <payload hex> <rssi>`. Only company 0xFFFF matters.
 */
export function parseScanLine(line: string): ScanLine | null {
  const parts = line.trim().split(/\s+/)
  switch (parts[0]) {
    case 'READY':
      return { kind: 'ready' }
    case 'TICK':
      return { kind: 'tick' }
    case 'OFF':
      return { kind: 'off', reason: parts.slice(1).join(' ') || 'bluetooth' }
    case 'ADV': {
      const [, company, hex, rssiText] = parts
      const rssi = Number(rssiText)
      if (parseInt(company ?? '', 16) !== COMPANY_ID || !/^([0-9a-f]{2})+$/i.test(hex ?? '') || !Number.isFinite(rssi)) return null
      return { kind: 'adv', payload: Buffer.from(hex, 'hex'), rssi }
    }
    default:
      return null
  }
}

interface Variant {
  type?: string
  data?: unknown
}

/**
 * BlueZ devices from `busctl --json=short call org.bluez / org.freedesktop.DBus.ObjectManager GetManagedObjects`:
 * each device's 0xFFFF manufacturer data and RSSI, plus whether an adapter is powered.
 */
export function parseBluez(json: string): { powered: boolean; adverts: { payload: Buffer; rssi: number }[] } {
  const adverts: { payload: Buffer; rssi: number }[] = []
  let powered = false
  let root: unknown
  try {
    root = JSON.parse(json)
  } catch {
    return { powered, adverts }
  }
  const data = (root as Variant | null)?.data
  const objects = Array.isArray(data) ? data[0] : null
  if (!objects || typeof objects !== 'object') return { powered, adverts }
  for (const interfaces of Object.values(objects as Record<string, Record<string, Record<string, Variant>>>)) {
    if (!interfaces || typeof interfaces !== 'object') continue
    const adapter = interfaces['org.bluez.Adapter1']
    if (adapter?.Powered?.data === true) powered = true
    const device = interfaces['org.bluez.Device1']
    if (!device) continue
    const rssi = device.RSSI?.data
    const makers = device.ManufacturerData?.data
    if (typeof rssi !== 'number' || !makers || typeof makers !== 'object') continue
    const ours = (makers as Record<string, Variant>)[String(COMPANY_ID)]
    if (!Array.isArray(ours?.data) || !ours.data.every((b) => Number.isInteger(b) && b >= 0 && b < 256)) continue
    adverts.push({ payload: Buffer.from(ours.data as number[]), rssi })
  }
  return { powered, adverts }
}

export interface NearOptions {
  graceMs: number
  /** Readings weaker than this do not count as near; null: any reading does. */
  minRssi: number | null
}

export interface LockContext {
  /** Lock when my phone walks away. */
  enabled: boolean
  /** Since when the scanner has been listening without a gap; null while it is not. */
  listeningSince: number | null
  /** Time since the last keyboard or mouse input. */
  idleMs: number
  /** The connected phone says its beacon is off. */
  phoneOff: boolean
}

/**
 * One phone's comings and goings. Near on any reading at the chosen
 * distance; away once none has come for the whole grace time. The lock is
 * armed by a near reading and disarmed when it fires, so it fires once per
 * walk away.
 */
export class NearTracker {
  lastNear: number | null = null
  armed = false

  /** A reading of this phone's beacon. True when it just arrived, after being away. */
  reading(now: number, rssi: number, options: NearOptions): boolean {
    if (options.minRssi !== null && rssi < options.minRssi) return false
    const arrived = this.lastNear === null || now - this.lastNear > ARRIVED_AFTER_MS
    this.lastNear = now
    this.armed = true
    return arrived
  }

  isNear(now: number, options: NearOptions): boolean {
    return this.lastNear !== null && now - this.lastNear < options.graceMs
  }

  shouldLock(now: number, options: NearOptions, context: LockContext): boolean {
    if (!context.enabled || !this.armed || context.phoneOff) return false
    if (context.listeningSince === null || now - context.listeningSince < options.graceMs) return false
    if (this.lastNear === null || now - this.lastNear < options.graceMs) return false
    return context.idleMs >= options.graceMs
  }

  disarm() {
    this.armed = false
  }
}

export function nearOptions(graceS: number, range: NearbyRange): NearOptions {
  const grace = (GRACE_CHOICES as readonly number[]).includes(graceS) ? graceS : 30
  // Own keys only: the setting comes from the renderer, and `'__proto__' in RANGE_DBM` is true.
  return { graceMs: grace * 1000, minRssi: Object.hasOwn(RANGE_DBM, range) ? RANGE_DBM[range] : RANGE_DBM.room }
}
