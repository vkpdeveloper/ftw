import { expect, test } from 'bun:test'
import { generateKeyPair } from '../src/core/noise'
import type { Discovery } from '../src/main/discovery'
import { LAN_RETRY_MS, PhoneLink, phoneLanOf } from '../src/main/link'
import type { PairedPhone } from '../src/main/store'

/** A link over Tailscale whose phone mDNS does not see; [answers] says whether a dial to the same Wi-Fi gets through. */
function tailscaleLink(answers: { on: boolean; slowMs?: number }) {
  const discovery = { lanPhones: () => [], tailnetPhones: () => [], usbPhones: () => [] } as unknown as Discovery
  const phone: PairedPhone = { id: 'aa11', publicKey: '00', name: 'Pixel', platform: 'android', pairedAt: 0, lastSeen: 0, lastPath: null, addresses: [] }
  const local = { key: generateKeyPair(), name: 'Mac', platform: 'macos' as const, version: '1', features: () => [] }
  const busy = { on: false }
  const hooks = { onMessage() {}, onConnected() {}, onDisconnected() {}, onChange() {}, onUnpaired() {}, onPhoneUpdated() {}, busy: () => busy.on }
  const link = new PhoneLink(phone, local, discovery, hooks)
  const closed: string[] = []
  const raced: string[][] = []
  const adopted: string[] = []
  Object.assign(link, {
    peer: { close: (error?: Error) => closed.push(error?.message ?? '') },
    host: '100.64.0.7',
    race: async (hosts: string[]) => {
      raced.push(hosts)
      if (answers.slowMs) await Bun.sleep(answers.slowMs)
      if (!answers.on) throw new Error('no address answered')
      return { value: { close() {} }, host: hosts[0] }
    },
    adopt: (peer: unknown, to: string) => {
      adopted.push(to)
      Object.assign(link, { peer, host: to })
    },
  })
  return { link, busy, closed, raced, adopted }
}

const HERE = ['192.168.1.5']

test("the phone's own Wi-Fi addresses from its hello, for a phone that says them", () => {
  expect(phoneLanOf({ t: 'hello' })).toBeNull()
  expect(phoneLanOf({ t: 'hello', lan: [] })).toEqual([])
  expect(phoneLanOf({ t: 'hello', lan: ['192.168.1.20', 7, '100.90.1.2', '8.8.8.8', '192.168.1.20', '10.0.0.2'] })).toEqual(['192.168.1.20', '10.0.0.2'])
  expect(phoneLanOf({ t: 'hello', lan: 'x' })).toBeNull()
})

test('a phone that says it is on this Wi-Fi is moved there, even where mDNS does not see it', async () => {
  const t = tailscaleLink({ on: true })
  t.link.phoneLan = ['192.168.1.20']
  expect(t.link.phoneWifi(HERE)).toBe('here')
  await t.link.reroute(HERE)
  expect(t.raced).toEqual([['192.168.1.20']])
  expect(t.adopted).toEqual(['192.168.1.20'])
  expect(t.closed).toEqual(['moved to the same Wi-Fi'])
  t.link.stop()
})

test('a phone on another Wi-Fi, or none, is left on Tailscale', async () => {
  const t = tailscaleLink({ on: true })
  t.link.phoneLan = ['192.168.7.20']
  expect(t.link.phoneWifi(HERE)).toBe('elsewhere')
  await t.link.reroute(HERE)
  t.link.phoneLan = []
  expect(t.link.phoneWifi(HERE)).toBe('none')
  await t.link.reroute(HERE)
  expect(t.raced).toEqual([])
  t.link.phoneLan = null
  expect(t.link.phoneWifi(HERE)).toBeNull()
  t.link.stop()
})

test('a Wi-Fi address that does not answer is not dialed over and over, and is noted', async () => {
  const t = tailscaleLink({ on: false })
  t.link.phoneLan = ['192.168.1.20']
  await t.link.reroute(HERE)
  expect(t.raced).toHaveLength(1)
  expect(t.link.lanRefused).toBe(true)
  await t.link.reroute(HERE)
  expect(t.raced).toHaveLength(1)
  // A new address is worth a try.
  t.link.phoneLan = ['192.168.1.21']
  await t.link.reroute(HERE)
  expect(t.raced).toHaveLength(2)
  // And the same one again, a while later.
  t.link.phoneLan = ['192.168.1.20']
  const failed = (t.link as unknown as { lanFailed: { key: string; at: number } }).lanFailed
  Object.assign(t.link, { lanFailed: { key: '192.168.1.20', at: failed.at - LAN_RETRY_MS } })
  await t.link.reroute(HERE)
  expect(t.raced).toHaveLength(3)
  t.link.stop()
})

test('news (a change of network, the phone saying its Wi-Fi) dials an address that did not answer a moment ago', async () => {
  const t = tailscaleLink({ on: false })
  t.link.phoneLan = ['192.168.1.20']
  await t.link.reroute(HERE)
  await t.link.reroute(HERE)
  expect(t.raced).toHaveLength(1)
  await t.link.reroute(HERE, true)
  expect(t.raced).toHaveLength(2)
  t.link.stop()
})

test('news while a share runs dials an address that did not answer a moment ago once the share ends', async () => {
  const t = tailscaleLink({ on: false })
  t.link.phoneLan = ['192.168.1.20']
  await t.link.reroute(HERE)
  expect(t.raced).toHaveLength(1)
  t.busy.on = true
  await t.link.reroute(HERE, true)
  expect(t.link.routeHeld).toBe(true)
  t.busy.on = false
  t.link.releaseHeld(HERE)
  await Bun.sleep(0)
  expect(t.raced).toHaveLength(2)
  t.link.stop()
})

test('a share moves its session to the same Wi-Fi before it starts, waiting only briefly', async () => {
  const t = tailscaleLink({ on: true })
  t.link.phoneLan = ['192.168.1.20']
  await t.link.preferLan(HERE)
  expect(t.adopted).toEqual(['192.168.1.20'])
  // Already on the Wi-Fi: nothing to do.
  await t.link.preferLan(HERE)
  expect(t.raced).toHaveLength(1)
  t.link.stop()
})

test('a slow move does not hold a share up, and is dropped once the share runs', async () => {
  const t = tailscaleLink({ on: true, slowMs: 80 })
  t.link.phoneLan = ['192.168.1.20']
  const started = Date.now()
  await t.link.preferLan(HERE, 20)
  expect(Date.now() - started).toBeLessThan(70)
  // The share starts: the move that answers late waits for it to end.
  t.busy.on = true
  await Bun.sleep(100)
  expect(t.adopted).toEqual([])
  expect(t.link.routeHeld).toBe(true)
  t.link.stop()
})

test('no known Wi-Fi address: a share starts at once', async () => {
  const t = tailscaleLink({ on: true })
  await t.link.preferLan(HERE)
  expect(t.raced).toEqual([])
  t.link.stop()
})
