import { expect, test } from 'bun:test'
import { generateKeyPair } from '../src/core/noise'
import { addressOf, androidPeers, dialHosts, inSubnets, isPrivateV4, isRelayed, lanAddressesOf, lanAddressOf, tailnetVia, v6Prefix64, type Discovery, type TailscalePeer } from '../src/main/discovery'
import { PhoneLink } from '../src/main/link'
import type { PairedPhone } from '../src/main/store'
import { delayReadout, NO_DELAY } from '../src/shared/delay'
import { BITRATE_MIN, RELAY_START_BITRATE, startBitrate } from '../src/shared/mirrorframe'

const status = (peer: Record<string, unknown>) =>
  JSON.stringify({
    Self: { HostName: 'macmini', OS: 'macOS' },
    Peer: { a: { HostName: 'pixel', DNSName: 'pixel.tail1234.ts.net.', OS: 'android', Online: true, TailscaleIPs: ['100.90.1.2'], ...peer } },
  })

test('a direct peer keeps where Tailscale reaches it', () => {
  const [peer] = androidPeers(status({ CurAddr: '192.168.1.20:41641', Relay: 'blr', Active: true }))
  expect(peer).toEqual({ name: 'pixel', dnsName: 'pixel.tail1234.ts.net', ip: '100.90.1.2', curAddr: '192.168.1.20:41641', relay: 'blr' })
  expect(isRelayed(peer)).toBe(false)
})

test('no direct address and a relay is a relayed peer', () => {
  const [peer] = androidPeers(status({ CurAddr: '', Relay: 'blr', Active: true }))
  expect(peer.curAddr).toBeUndefined()
  expect(isRelayed(peer)).toBe(true)
  // A peer relay counts too, on versions that name one.
  expect(isRelayed(androidPeers(status({ PeerRelay: '10.0.0.9:7777', Active: true }))[0])).toBe(true)
})

test('an idle peer, or one with no relay named, is not called relayed', () => {
  expect(isRelayed(androidPeers(status({ CurAddr: '', Relay: 'blr', Active: false }))[0])).toBe(false)
  expect(isRelayed(androidPeers(status({}))[0])).toBe(false)
  expect(isRelayed(undefined)).toBe(false)
})

test('fields of the wrong kind or missing are left out, as on older Tailscale versions', () => {
  const [peer] = androidPeers(status({ CurAddr: 42, Relay: null, Active: 'yes' }))
  expect(peer).toEqual({ name: 'pixel', dnsName: 'pixel.tail1234.ts.net', ip: '100.90.1.2' })
  expect(Object.keys(peer)).toEqual(['name', 'dnsName', 'ip'])
})

test('the address part of CurAddr', () => {
  expect(addressOf('192.168.1.20:41641')).toBe('192.168.1.20')
  expect(addressOf('[fd00::2]:41641')).toBe('fd00::2')
  expect(addressOf('192.168.1.20')).toBe('192.168.1.20')
  expect(addressOf('')).toBeNull()
  expect(addressOf(undefined)).toBeNull()
  expect(addressOf('not an address')).toBeNull()
})

test('private IPv4 ranges and subnets', () => {
  for (const a of ['10.1.2.3', '172.16.0.1', '172.31.255.1', '192.168.0.1']) expect(isPrivateV4(a)).toBe(true)
  for (const a of ['172.32.0.1', '100.90.1.2', '8.8.8.8', '192.169.0.1', 'fd00::1', '300.1.1.1']) expect(isPrivateV4(a)).toBe(false)
  expect(inSubnets('192.168.1.20', ['192.168.1.5/24'])).toBe(true)
  expect(inSubnets('192.168.2.20', ['192.168.1.5/24'])).toBe(false)
  expect(inSubnets('10.0.200.1', ['10.0.0.4/16'])).toBe(true)
  expect(inSubnets('192.168.1.20', ['fe80::1/64', 'junk'])).toBe(false)
})

test('a direct address on this computer’s Wi-Fi becomes one to dial; a public or other network’s does not', () => {
  const peer = (curAddr?: string): TailscalePeer => ({ name: 'pixel', dnsName: 'pixel.tail1234.ts.net', ip: '100.90.1.2', curAddr })
  const here = ['192.168.1.5/24']
  expect(lanAddressOf(peer('192.168.1.20:41641'), here)).toBe('192.168.1.20')
  expect(lanAddressOf(peer('192.168.7.20:41641'), here)).toBeNull()
  expect(lanAddressOf(peer('49.36.1.2:41641'), ['49.36.1.5/24'])).toBeNull()
  expect(lanAddressOf(peer(undefined), here)).toBeNull()
})

test('dialHosts adds the phone’s own direct Tailscale address on this Wi-Fi, ahead of Tailscale', () => {
  const tailnet: TailscalePeer[] = [
    { name: 'pixel', dnsName: 'pixel.tail1234.ts.net', ip: '100.90.1.2', curAddr: '192.168.1.20:41641' },
    { name: 'tablet', dnsName: 'tablet.tail1234.ts.net', ip: '100.90.1.3', curAddr: '192.168.1.30:41641' },
  ]
  const phone = { addresses: [], tailscaleName: 'pixel.tail1234.ts.net' }
  expect(dialHosts(phone, [], tailnet, new Set(), [], ['192.168.1.5/24'])).toEqual(['192.168.1.20', '100.90.1.2'])
  // Without this computer's subnets (older callers), as before.
  expect(dialHosts(phone, [], tailnet, new Set())).toEqual(['100.90.1.2'])
  // A phone not yet known on the tailnet does not dial other peers' Wi-Fi addresses.
  expect(dialHosts({ addresses: [] }, [], tailnet, new Set(), [], ['192.168.1.5/24'])).toEqual(['100.90.1.2', '100.90.1.3'])
})

test('the first 64 bits of an IPv6 address', () => {
  expect(v6Prefix64('2401:4900:1c2a:7f10:abcd::1')).toBe('2401:4900:1c2a:7f10')
  expect(v6Prefix64('2401:4900:01c2a:7f10::1')).toBeNull()
  expect(v6Prefix64('2401:4900::1')).toBe('2401:4900:0:0')
  expect(v6Prefix64('2401:4900:1C2A:0007:1:2:3:4')).toBe('2401:4900:1c2a:7')
  expect(v6Prefix64('fe80::1%en0')).toBe('fe80:0:0:0')
  expect(v6Prefix64('::ffff:192.168.1.2')).toBe('0:0:0:0')
  expect(v6Prefix64('192.168.1.2')).toBeNull()
  expect(v6Prefix64('1:2:3')).toBeNull()
  expect(v6Prefix64('1::2::3')).toBeNull()
})

test('where Tailscale reaches the phone: this network, another, the internet, a relay, or not said', () => {
  const peer = (curAddr?: string, extra: Partial<TailscalePeer> = {}): TailscalePeer => ({ name: 'pixel', dnsName: 'pixel.tail1234.ts.net', ip: '100.90.1.2', curAddr, ...extra })
  const here = ['192.168.1.5/24']
  const v6 = ['2401:4900:1c2a:7f10']
  expect(tailnetVia(undefined, here)).toBe('unknown')
  expect(tailnetVia(peer(undefined), here)).toBe('unknown')
  expect(tailnetVia(peer(undefined, { relay: 'blr' }), here)).toBe('relay')
  expect(tailnetVia(peer('192.168.1.20:41641'), here)).toBe('lan')
  expect(tailnetVia(peer('192.168.7.20:41641'), here)).toBe('private')
  expect(tailnetVia(peer('49.36.1.2:41641'), here)).toBe('internet')
  // Tailscale often picks IPv6 on a home network that has it.
  expect(tailnetVia(peer('[2401:4900:1c2a:7f10:1234:5678:9abc:def0]:41641'), here, v6)).toBe('lan')
  expect(tailnetVia(peer('[2409:40f2:1:2:3:4:5:6]:41641'), here, v6)).toBe('internet')
  expect(lanAddressesOf(peer('[2401:4900:1c2a:7f10:1234:5678:9abc:def0]:41641'), here, v6)).toEqual(['2401:4900:1c2a:7f10:1234:5678:9abc:def0'])
  expect(lanAddressesOf(peer('[2409:40f2:1:2:3:4:5:6]:41641'), here, v6)).toEqual([])
  expect(lanAddressesOf(peer('192.168.1.20:41641'), here, v6)).toEqual(['192.168.1.20'])
  expect(lanAddressesOf(peer('[fd7a:115c:a1e0::5]:41641'), here, ['fd7a:115c:a1e0:0'])).toEqual([])
})

test('dialHosts adds the phone’s IPv6 address on this network too', () => {
  const tailnet: TailscalePeer[] = [{ name: 'pixel', dnsName: 'pixel.tail1234.ts.net', ip: '100.90.1.2', curAddr: '[2401:4900:1c2a:7f10::20]:41641' }]
  const phone = { addresses: [], tailscaleName: 'pixel.tail1234.ts.net' }
  expect(dialHosts(phone, [], tailnet, new Set(), [], ['192.168.1.5/24'], ['2401:4900:1c2a:7f10'])).toEqual(['2401:4900:1c2a:7f10::20', '100.90.1.2'])
  expect(dialHosts(phone, [], tailnet, new Set(), [], ['192.168.1.5/24'])).toEqual(['100.90.1.2'])
})

test('a relayed path starts a share low under the same ceiling; any other starts at the ceiling', () => {
  expect(startBitrate(12_000_000, true)).toBe(RELAY_START_BITRATE)
  expect(startBitrate(2_500_000, true)).toBe(1_500_000)
  expect(startBitrate(12_000_000, false)).toBeNull()
  expect(startBitrate(undefined, true)).toBeNull()
  expect(startBitrate(Number.NaN, true)).toBeNull()
  // Never under the lowest rate the computer asks for, and never at or over the ceiling.
  expect(startBitrate(BITRATE_MIN, true)).toBeNull()
  expect(startBitrate(1_000_000, true)).toBe(BITRATE_MIN)
})

test('the delay readout notes a relayed path', () => {
  const plain = delayReadout(NO_DELAY, true)
  const relayed = delayReadout(NO_DELAY, true, true)
  expect(relayed.text).toBe(`${plain.text} · relayed`)
  expect(relayed.lines.slice(0, plain.lines.length)).toEqual(plain.lines)
  expect(relayed.lines.at(-1)).toContain('relay server')
})

test('a link knows when its session runs over a relayed Tailscale path', () => {
  const tailnet: TailscalePeer[] = [{ name: 'pixel', dnsName: 'pixel.tail1234.ts.net', ip: '100.90.1.2', relay: 'blr' }]
  const discovery = { lanPhones: () => [], tailnetPhones: () => tailnet, usbPhones: () => [] } as unknown as Discovery
  const phone: PairedPhone = { id: 'aa11', publicKey: '00', name: 'Pixel', platform: 'android', pairedAt: 0, lastSeen: 0, lastPath: null, addresses: [] }
  const local = { key: generateKeyPair(), name: 'Mac', platform: 'macos' as const, version: '1', features: () => [] }
  const hooks = { onMessage() {}, onConnected() {}, onDisconnected() {}, onChange() {}, onUnpaired() {}, onPhoneUpdated() {} }
  const link = new PhoneLink(phone, local, discovery, hooks)
  expect(link.relayed).toBe(false)
  Object.assign(link, { peer: { close() {} }, host: '100.90.1.2' })
  expect(link.relayed).toBe(true)
  tailnet[0].curAddr = '49.36.1.2:41641'
  expect(link.relayed).toBe(false)
  tailnet[0].curAddr = undefined
  Object.assign(link, { host: '192.168.1.20' })
  expect(link.relayed).toBe(false)
  link.stop()
})
