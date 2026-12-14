import { describe, expect, test } from 'bun:test'
import type { NearbyRange } from '../src/shared/bridge'
import {
  BEACON_SERVICE,
  BeaconKey,
  beaconToken,
  BURST_GAP_S,
  BURST_SCAN_S,
  clockOffset,
  EPOCH_MS,
  macScanner,
  NearTracker,
  nearOptions,
  parseBluez,
  parseScanLine,
  planKey,
  SCANNER_SILENT_MS,
  scanPlan,
} from '../src/main/proximity'

const key = Buffer.from(Array.from({ length: 32 }, (_, i) => i))

test('the token matches the phone (docs/companion-protocol-remote.md test vector)', () => {
  expect(beaconToken(key, 2_900_000).toString('hex')).toBe('cd0b4706aae58489955b1cd4')
})

test('a token is good for its period and one either side, and only for its key', () => {
  const now = 2_900_000 * EPOCH_MS + 1000
  const accepts = (period: number, k = key) => new BeaconKey(key).accept(beaconToken(k, period), now)
  expect(EPOCH_MS).toBe(60_000)
  expect(accepts(2_900_000)).toBe(true)
  expect(accepts(2_899_999)).toBe(true)
  expect(accepts(2_900_001)).toBe(true)
  expect(accepts(2_899_998)).toBe(false)
  expect(accepts(2_900_000, Buffer.alloc(32, 7))).toBe(false)
  expect(new BeaconKey(key).accept(Buffer.alloc(5), now)).toBe(false)
})

test('a recorded token is no good two periods on, or once a newer one was heard', () => {
  const start = 2_900_000 * EPOCH_MS
  const recorded = beaconToken(key, 2_900_000)
  const late = new BeaconKey(key)
  expect(late.accept(recorded, start + 5000)).toBe(true)
  expect(late.accept(recorded, start + 2 * EPOCH_MS - 1)).toBe(true)
  expect(late.accept(recorded, start + 2 * EPOCH_MS)).toBe(false)

  const moved = new BeaconKey(key)
  expect(moved.accept(recorded, start + 1000)).toBe(true)
  expect(moved.accept(beaconToken(key, 2_900_001), start + EPOCH_MS + 1000)).toBe(true)
  expect(moved.accept(recorded, start + EPOCH_MS + 2000)).toBe(false)
  // The same period again is the phone still sending it.
  expect(moved.accept(beaconToken(key, 2_900_001), start + EPOCH_MS + 3000)).toBe(true)
})

test("the phone's clock, learned with the key, picks the period", () => {
  const phoneStart = 2_900_000 * EPOCH_MS
  // The phone is five minutes ahead of this computer.
  const ahead = 5 * 60_000
  const ours = phoneStart - ahead + 1000
  expect(new BeaconKey(key).accept(beaconToken(key, 2_900_000), ours)).toBe(false)
  expect(new BeaconKey(key, ahead).accept(beaconToken(key, 2_900_000), ours)).toBe(true)
  expect(clockOffset(10_000 + ahead, 9000, 11_000)).toBe(ahead)
  expect(clockOffset(undefined, 9000, 11_000)).toBe(0)
  expect(clockOffset(Number.NaN, 9000, 11_000)).toBe(0)
  expect(clockOffset('1', 9000, 11_000)).toBe(0)
})

test('scanner lines', () => {
  expect(parseScanLine('READY')).toEqual({ kind: 'ready' })
  expect(parseScanLine('OFF unauthorized')).toEqual({ kind: 'off', reason: 'unauthorized' })
  expect(parseScanLine('ADV ffff cd0b4706aae58489955b1cd4 -61')).toEqual({ kind: 'adv', payload: Buffer.from('cd0b4706aae58489955b1cd4', 'hex'), rssi: -61 })
  expect(parseScanLine('ADV 004c 0215aa -40')).toBeNull()
  expect(parseScanLine('ADV ffff zz -40')).toBeNull()
  expect(parseScanLine('[bluetooth]# nonsense')).toBeNull()
})

test('BlueZ devices with our manufacturer data', () => {
  const json = JSON.stringify({
    type: 'a{oa{sa{sv}}}',
    data: [
      {
        '/org/bluez/hci0': { 'org.bluez.Adapter1': { Powered: { type: 'b', data: true } } },
        '/org/bluez/hci0/dev_5A_11_22_33_44_55': {
          'org.bluez.Device1': {
            RSSI: { type: 'n', data: -58 },
            ManufacturerData: { type: 'a{qv}', data: { '65535': { type: 'ay', data: [1, 2, 3] } } },
          },
        },
        '/org/bluez/hci0/dev_AA': { 'org.bluez.Device1': { RSSI: { type: 'n', data: -40 }, ManufacturerData: { type: 'a{qv}', data: { '76': { type: 'ay', data: [9] } } } } },
      },
    ],
  })
  expect(parseBluez(json)).toEqual({ powered: true, adverts: [{ payload: Buffer.from([1, 2, 3]), rssi: -58 }] })
  expect(parseBluez('not json')).toEqual({ powered: false, adverts: [] })
})

const options = nearOptions(30, 'room')
const listening = { enabled: true, listeningSince: 0, idleMs: 10 * 60_000, phoneOff: false }

test('one weak or missed reading never locks; the whole grace time away does', () => {
  const t = new NearTracker()
  const start = 100_000
  expect(t.reading(start, -60, options)).toBe(true)
  // A weak reading is not near, but it does not count against it either.
  expect(t.reading(start + 5000, -95, options)).toBe(false)
  expect(t.shouldLock(start + 29_000, options, listening)).toBe(false)
  expect(t.isNear(start + 29_000, options)).toBe(true)
  expect(t.shouldLock(start + 30_000, options, listening)).toBe(true)
})

test('the lock fires once, then waits for the phone to come back', () => {
  const t = new NearTracker()
  t.reading(0, -50, options)
  expect(t.shouldLock(60_000, options, listening)).toBe(true)
  t.disarm()
  expect(t.shouldLock(120_000, options, listening)).toBe(false)
  expect(t.reading(130_000, -50, options)).toBe(true)
  expect(t.shouldLock(170_000, options, listening)).toBe(true)
})

test('no lock while someone types, while the scanner was not listening, when the phone said off, or when turned off', () => {
  const t = new NearTracker()
  t.reading(0, -50, options)
  expect(t.shouldLock(60_000, options, { ...listening, idleMs: 2000 })).toBe(false)
  expect(t.shouldLock(60_000, options, { ...listening, listeningSince: null })).toBe(false)
  expect(t.shouldLock(60_000, options, { ...listening, listeningSince: 45_000 })).toBe(false)
  expect(t.shouldLock(60_000, options, { ...listening, phoneOff: true })).toBe(false)
  expect(t.shouldLock(60_000, options, { ...listening, enabled: false })).toBe(false)
  expect(new NearTracker().shouldLock(60_000, options, listening)).toBe(false)
})

test('a phone seen again after a while has just arrived, for a quick dial', () => {
  const t = new NearTracker()
  expect(t.reading(0, -50, options)).toBe(true)
  expect(t.reading(2000, -50, options)).toBe(false)
  expect(t.reading(40_000, -50, options)).toBe(true)
})

test('distance and grace choices', () => {
  expect(nearOptions(60, 'close')).toEqual({ graceMs: 60_000, minRssi: -65 })
  expect(nearOptions(7, 'any')).toEqual({ graceMs: 30_000, minRssi: null })
  // Anything else, inherited names included, falls back to the same room.
  expect(nearOptions(30, '__proto__' as NearbyRange)).toEqual({ graceMs: 30_000, minRssi: -80 })
  expect(nearOptions(30, 'toString' as NearbyRange)).toEqual({ graceMs: 30_000, minRssi: -80 })
  const any = nearOptions(15, 'any')
  const t = new NearTracker()
  expect(t.reading(0, -99, any)).toBe(true)
})

describe('when and how the scanner listens', () => {
  const base = { keyed: ['a'], tagged: new Set(['a']), lock: false, unlock: false, away: false }

  test('nothing listens without a key, or with every keyed phone connected and no lock or unlock waiting', () => {
    expect(scanPlan({ ...base, keyed: [], lock: true, unlock: true, away: true })).toBeNull()
    expect(scanPlan(base)).toBeNull()
  })

  test('a phone that is away is listened for in bursts; the walk-away lock and a locked Unlock with phone listen all the time', () => {
    expect(scanPlan({ ...base, away: true })?.mode).toBe('burst')
    expect(scanPlan({ ...base, lock: true })?.mode).toBe('continuous')
    expect(scanPlan({ ...base, unlock: true })?.mode).toBe('continuous')
    expect(scanPlan({ ...base, lock: true, away: true })?.mode).toBe('continuous')
  })

  test('the scan asks for the beacon service only while every keyed phone sends it', () => {
    expect(scanPlan({ ...base, away: true })?.service).toBe(BEACON_SERVICE)
    // An older phone: every device is listened to, as before.
    expect(scanPlan({ ...base, away: true, keyed: ['a', 'old'] })?.service).toBeNull()
    expect(scanPlan({ ...base, away: true, tagged: new Set() })?.service).toBeNull()
  })

  test('a new plan means a new helper only when it differs', () => {
    expect(planKey(null)).toBe('')
    expect(planKey({ mode: 'burst', service: 'ca1e' })).toBe(planKey(scanPlan({ ...base, away: true })))
    expect(planKey({ mode: 'burst', service: 'ca1e' })).not.toBe(planKey({ mode: 'continuous', service: 'ca1e' }))
    expect(planKey({ mode: 'burst', service: 'ca1e' })).not.toBe(planKey({ mode: 'burst', service: null }))
  })

  test('the macOS helper filters by service, takes duplicates only when listening all the time, and stays heard between bursts', () => {
    const burst = macScanner({ mode: 'burst', service: BEACON_SERVICE })
    expect(burst).toContain("var BURST = true")
    expect(burst).toContain(`var SERVICE = '${BEACON_SERVICE}'`)
    expect(burst).toContain('kCBScanOptionAllowDuplicates: !BURST')
    expect(burst).toContain('manager.stopScan')
    // A heartbeat at least every burst plus gap, so a scanner in bursts never reads as silent.
    expect((BURST_SCAN_S + BURST_GAP_S) * 1000).toBeLessThan(SCANNER_SILENT_MS)
    const all = macScanner({ mode: 'continuous', service: null })
    expect(all).toContain('var BURST = false')
    expect(all).toContain("var SERVICE = ''")
    // Only our 14 bytes (company 0xFFFF and the 12-byte token) are printed.
    expect(all).toContain('data.length !== 14')
    expect(all).toContain("text.slice(0, 4) !== 'ffff'")
    // Never anything but four hex digits in the script.
    expect(macScanner({ mode: 'burst', service: "x'); doShellScript('" })).toContain("var SERVICE = ''")
  })
})
