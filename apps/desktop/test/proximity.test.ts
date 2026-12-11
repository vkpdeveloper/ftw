import { expect, test } from 'bun:test'
import type { NearbyRange } from '../src/shared/bridge'
import { beaconToken, EPOCH_MS, matchesBeacon, NearTracker, nearOptions, parseBluez, parseScanLine } from '../src/main/proximity'

const key = Buffer.from(Array.from({ length: 32 }, (_, i) => i))

test('the token matches the phone (docs/companion-protocol-remote.md test vector)', () => {
  expect(beaconToken(key, 2_900_000).toString('hex')).toBe('cd0b4706aae58489955b1cd4')
})

test('a token is good for its period and one either side, and only for its key', () => {
  const now = 2_900_000 * EPOCH_MS + 1000
  expect(matchesBeacon(beaconToken(key, 2_900_000), key, now)).toBe(true)
  expect(matchesBeacon(beaconToken(key, 2_899_999), key, now)).toBe(true)
  expect(matchesBeacon(beaconToken(key, 2_900_001), key, now)).toBe(true)
  expect(matchesBeacon(beaconToken(key, 2_899_998), key, now)).toBe(false)
  expect(matchesBeacon(beaconToken(Buffer.alloc(32, 7), 2_900_000), key, now)).toBe(false)
  expect(matchesBeacon(Buffer.alloc(5), key, now)).toBe(false)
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
