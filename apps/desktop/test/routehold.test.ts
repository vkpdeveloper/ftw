import { expect, test } from 'bun:test'
import { generateKeyPair } from '../src/core/noise'
import type { Discovery } from '../src/main/discovery'
import { PhoneLink } from '../src/main/link'
import type { PairedPhone } from '../src/main/store'

/**
 * A link whose session runs over [host], with the phone seen on the Wi-Fi at
 * [lan] and on the cable at [usb], and a session that is busy while [busy.on].
 */
function linkOn(host: string, opts: { lan?: string[]; usb?: string[] } = {}) {
  const lan = opts.lan ?? []
  const usb = opts.usb ?? []
  const discovery = {
    lanPhones: () => (lan.length ? [{ fingerprint: 'aa11', addresses: lan }] : []),
    tailnetPhones: () => [],
    usbPhones: () => usb.map((h) => ({ serial: 'AAA', name: 'Pixel', host: h, fingerprint: 'aa11' })),
  } as unknown as Discovery
  const phone: PairedPhone = { id: 'aa11', publicKey: '00', name: 'Pixel', platform: 'android', pairedAt: 0, lastSeen: 0, lastPath: null, addresses: [] }
  const local = { key: generateKeyPair(), name: 'Mac', platform: 'macos' as const, version: '1', features: () => [] }
  const busy = { on: false }
  const hooks = { onMessage() {}, onConnected() {}, onDisconnected() {}, onChange() {}, onUnpaired() {}, onPhoneUpdated() {}, busy: () => busy.on }
  const link = new PhoneLink(phone, local, discovery, hooks)
  const closed: string[] = []
  const peer = { close: (error?: Error) => closed.push(error?.message ?? '') }
  const raced: string[][] = []
  const adopted: string[] = []
  const fresh = { closed: 0 }
  let duringRace: () => void = () => {}
  Object.assign(link, {
    peer,
    host,
    race: async (hosts: string[]) => {
      raced.push(hosts)
      duringRace()
      return { value: { close: () => fresh.closed++ }, host: hosts[0] }
    },
    adopt: (_peer: unknown, to: string) => {
      adopted.push(to)
      Object.assign(link, { peer: _peer, host: to })
    },
  })
  return { link, busy, closed, raced, adopted, fresh, onRace: (f: () => void) => (duringRace = f) }
}

const HERE = ['192.168.1.5']

test('a Tailscale session moves to the same Wi-Fi when nothing is shared', async () => {
  const t = linkOn('100.64.0.7', { lan: ['192.168.1.20'] })
  await t.link.reroute(HERE)
  expect(t.raced).toEqual([['192.168.1.20']])
  expect(t.closed).toEqual(['moved to the same Wi-Fi'])
  expect(t.adopted).toEqual(['192.168.1.20'])
  t.link.stop()
})

test('a Tailscale session that is sharing its screen stays put, and moves once the share ends', async () => {
  const t = linkOn('100.64.0.7', { lan: ['192.168.1.20'] })
  t.busy.on = true
  await t.link.reroute(HERE)
  expect(t.raced).toEqual([])
  expect(t.closed).toEqual([])
  expect(t.link.routeHeld).toBe(true)
  // Still sharing: nothing happens.
  t.link.releaseHeld(HERE)
  await Bun.sleep(0)
  expect(t.raced).toEqual([])
  t.busy.on = false
  t.link.releaseHeld(HERE)
  await Bun.sleep(0)
  expect(t.raced).toEqual([['192.168.1.20']])
  expect(t.closed).toEqual(['moved to the same Wi-Fi'])
  expect(t.link.routeHeld).toBe(false)
  t.link.stop()
})

test('a held move is dropped when the better route is gone by the time the share ends', async () => {
  const lan = ['192.168.1.20']
  const t = linkOn('100.64.0.7', { lan })
  t.busy.on = true
  await t.link.reroute(HERE)
  expect(t.link.routeHeld).toBe(true)
  lan.length = 0
  t.busy.on = false
  t.link.releaseHeld(HERE)
  await Bun.sleep(0)
  expect(t.raced).toEqual([])
  expect(t.closed).toEqual([])
  expect(t.link.routeHeld).toBe(false)
  t.link.stop()
})

test('plugging in the cable mid-share waits too', async () => {
  const t = linkOn('192.168.1.20', { usb: ['usb:41234'] })
  t.busy.on = true
  await t.link.reroute(HERE)
  expect(t.raced).toEqual([])
  expect(t.link.routeHeld).toBe(true)
  t.busy.on = false
  t.link.releaseHeld(HERE)
  await Bun.sleep(0)
  expect(t.raced).toEqual([['usb:41234']])
  expect(t.closed).toEqual(['moved to the USB cable'])
  t.link.stop()
})

test('a share that starts while the new route is dialed keeps the old session', async () => {
  const t = linkOn('100.64.0.7', { lan: ['192.168.1.20'] })
  t.onRace(() => (t.busy.on = true))
  await t.link.reroute(HERE)
  expect(t.raced).toEqual([['192.168.1.20']])
  expect(t.closed).toEqual([])
  expect(t.fresh.closed).toBe(1)
  expect(t.adopted).toEqual([])
  expect(t.link.routeHeld).toBe(true)
  t.link.stop()
})

test('failures are not held: a pulled cable or a left network still ends a busy session', async () => {
  const usb = ['usb:41234']
  const cabled = linkOn('usb:41234', { usb })
  cabled.busy.on = true
  usb.length = 0
  await cabled.link.reroute(HERE)
  expect(cabled.closed).toEqual(['unplugged'])
  cabled.link.stop()

  const wifi = linkOn('192.168.1.20')
  wifi.busy.on = true
  await wifi.link.reroute(['10.0.0.3'])
  expect(wifi.closed).toEqual(['left that network'])
  wifi.link.stop()
})

test('a link without the busy hook moves as before', async () => {
  const t = linkOn('100.64.0.7', { lan: ['192.168.1.20'] })
  Object.assign(t.link, { hooks: { ...(t.link as unknown as { hooks: object }).hooks, busy: undefined } })
  t.busy.on = true
  await t.link.reroute(HERE)
  expect(t.closed).toEqual(['moved to the same Wi-Fi'])
  t.link.stop()
})
