// Nearby (`proximity` in docs/companion-protocol-remote.md): the phone's
// rotating beacon, and when its coming and going means dial now or lock.
// No Electron here, so the rules can be tested on their own.
import { createHmac, timingSafeEqual } from 'node:crypto'
import type { NearbyRange } from '../shared/bridge'

/** The token changes every minute (the phone's alarm, see LinkProximity.kt). */
export const EPOCH_MS = 60_000
export const TOKEN_BYTES = 12
export const COMPANY_ID = 0xffff
/** A phone seen again after this long counts as just arrived, for a quick dial. */
export const ARRIVED_AFTER_MS = 15_000
/** No heartbeat from the scanner for this long: it is not listening. */
export const SCANNER_SILENT_MS = 15_000

/**
 * The 16-bit service UUID newer phones list in the beacon beside the token
 * (0000ca1e-0000-1000-8000-00805f9b34fb), and say in their `proximity.key`
 * reply, so a scanner can ask the Bluetooth stack for this beacon alone.
 */
export const BEACON_SERVICE = 'ca1e'
/** Looking for a phone that is away: listen this long ... */
export const BURST_SCAN_S = 3
/** ... then rest this long. A phone back in range is heard within about 12 s. */
export const BURST_GAP_S = 9
/** While listening all the time, readings go to the app at most this often (the strongest of each token). */
export const FLUSH_S = 2

/**
 * How the scanner listens. `continuous` keeps every reading coming (the
 * walk-away lock and Unlock with phone follow the signal closely); `burst`
 * only has to notice a phone that is away coming back, so it listens a few
 * seconds out of every twelve and takes one reading per phone. [service] is
 * set when every keyed phone lists [BEACON_SERVICE]: the scan then asks for
 * that service alone, so other devices' advertisements never wake anything.
 */
export interface ScanPlan {
  mode: 'continuous' | 'burst'
  service: string | null
}

export function scanPlan(s: {
  /** Phones whose beacon key this computer holds. */
  keyed: readonly string[]
  /** Of those, the ones whose beacon lists [BEACON_SERVICE]. */
  tagged: ReadonlySet<string>
  /** Lock when my phone walks away is on. */
  lock: boolean
  /** Unlock with phone is set up and the computer is locked. */
  unlock: boolean
  /** A keyed phone is not connected, so its arrival is worth a quick dial. */
  away: boolean
}): ScanPlan | null {
  if (!s.keyed.length) return null
  const mode = s.lock || s.unlock ? 'continuous' : s.away ? 'burst' : null
  if (!mode) return null
  return { mode, service: s.keyed.every((id) => s.tagged.has(id)) ? BEACON_SERVICE : null }
}

/** Two plans that need the same helper have the same key; '' for none. */
export const planKey = (plan: ScanPlan | null): string => (plan ? `${plan.mode}:${plan.service ?? '*'}` : '')

/**
 * macOS: CoreBluetooth from JavaScript for Automation, for [plan]. Prints the
 * lines parseScanLine reads: only manufacturer data of company 0xFFFF with a
 * 12-byte token, and only the strongest reading of each token per flush, so
 * the app hears from it every few seconds at most whatever is around.
 */
export function macScanner(plan: ScanPlan): string {
  const service = plan.service && /^[0-9a-f]{4}$/i.test(plan.service) ? plan.service : ''
  return `
ObjC.import('Foundation')
ObjC.import('CoreBluetooth')
var BURST = ${plan.mode === 'burst'}
var SERVICE = '${service}'
var out = $.NSFileHandle.fileHandleWithStandardOutput
function say(text) { out.writeData($(text + '\\n').dataUsingEncoding($.NSUTF8StringEncoding)) }
var B64 = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/'
function hex(data) {
  var text = data.base64EncodedStringWithOptions(0).js, bits = 0, value = 0, result = ''
  for (var i = 0; i < text.length; i++) {
    var c = B64.indexOf(text[i])
    if (c < 0) continue
    value = ((value << 6) | c) & 0xffffff
    bits += 6
    if (bits >= 8) {
      bits -= 8
      var b = (value >> bits) & 0xff
      result += (b < 16 ? '0' : '') + b.toString(16)
    }
  }
  return result
}
var ready = false
var best = {}
function scan(central) {
  var services = SERVICE ? $([$.CBUUID.UUIDWithString(SERVICE)]) : $()
  central.scanForPeripheralsWithServicesOptions(services, $({ kCBScanOptionAllowDuplicates: !BURST }))
}
ObjC.registerSubclass({
  name: 'CalmNearbyScanner',
  superclass: 'NSObject',
  protocols: ['CBCentralManagerDelegate'],
  methods: {
    'centralManagerDidUpdateState:': {
      types: ['void', ['id']],
      implementation: function (central) {
        var state = central.state
        ready = state === 5
        if (ready) {
          if (!BURST) scan(central)
          say('READY')
        } else if (state === 4) say('OFF bluetooth')
        else if (state === 3) say('OFF unauthorized')
        else if (state === 2) say('OFF unsupported')
      }
    },
    'centralManager:didDiscoverPeripheral:advertisementData:RSSI:': {
      types: ['void', ['id', 'id', 'id', 'id']],
      implementation: function (central, peripheral, advertisement, rssi) {
        var data = advertisement.objectForKey('kCBAdvDataManufacturerData')
        if (!data || data.isNil() || data.length !== ${2 + TOKEN_BYTES}) return
        var text = hex(data)
        if (text.slice(0, 4) !== 'ffff') return
        var token = text.slice(4), level = rssi.intValue
        if (!(token in best) || level > best[token]) best[token] = level
      }
    }
  }
})
function flush() {
  for (var token in best) say('ADV ffff ' + token + ' ' + best[token])
  best = {}
}
function wait(seconds) { $.NSRunLoop.currentRunLoop.runUntilDate($.NSDate.dateWithTimeIntervalSinceNow(seconds)) }
var delegate = $.CalmNearbyScanner.alloc.init
var manager = $.CBCentralManager.alloc.initWithDelegateQueue(delegate, $())
while (true) {
  if (BURST && ready) {
    scan(manager)
    wait(${BURST_SCAN_S})
    manager.stopScan
    flush()
    say('TICK')
    wait(${BURST_GAP_S})
  } else {
    wait(${FLUSH_S})
    flush()
  }
  say('TICK')
}
`
}

export const RANGE_DBM: Record<NearbyRange, number | null> = { close: -65, room: -80, any: null }
export const GRACE_CHOICES = [15, 30, 60, 120] as const

/** The 12 bytes the phone sends during [epoch]. */
export function beaconToken(key: Buffer, epoch: number): Buffer {
  const message = Buffer.alloc(11 + 8)
  message.write('calmos-near', 0, 'ascii')
  message.writeBigUInt64BE(BigInt(Math.max(0, Math.floor(epoch))), 11)
  return createHmac('sha256', key).update(message).digest().subarray(0, TOKEN_BYTES)
}

/**
 * One phone's beacon key, how far the phone's clock is ahead of ours, and the
 * newest period heard from it. A token counts only for the phone's current
 * period or one either side (its alarm can change the token late, and the
 * clocks are known only to a second or so), and never for a period older than
 * one already heard. So a recorded beacon is no good once the phone has moved
 * on, and two periods (about two minutes) after it was sent at the latest.
 */
export class BeaconKey {
  private newest = -Infinity

  constructor(
    readonly key: Buffer,
    /** Phone time minus our time, learned with the key. */
    readonly offsetMs = 0,
  ) {}

  /** True when [payload] is this phone's token now; then nothing older counts again. */
  accept(payload: Buffer, now: number): boolean {
    if (payload.length !== TOKEN_BYTES) return false
    const epoch = Math.floor((now + this.offsetMs) / EPOCH_MS)
    for (const e of [epoch, epoch - 1, epoch + 1]) {
      if (e < this.newest || !timingSafeEqual(beaconToken(this.key, e), payload)) continue
      this.newest = e
      return true
    }
    return false
  }
}

/**
 * Phone time minus ours, from the phone's `now` in its `proximity.key` reply,
 * taken halfway between asking and the answer. 0 when the phone sent none.
 */
export function clockOffset(phoneNow: unknown, sentAt: number, receivedAt: number): number {
  if (typeof phoneNow !== 'number' || !Number.isFinite(phoneNow)) return 0
  return Math.round(phoneNow - (sentAt + receivedAt) / 2)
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
