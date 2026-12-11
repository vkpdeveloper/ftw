import { expect, test } from 'bun:test'
import { dialHosts, keepKnownRoutes, tailnetNameOf } from '../src/main/discovery'

const tailnet = [
  { name: 'pixel', dnsName: 'pixel.tail1234.ts.net', ip: '100.101.2.3' },
  { name: 'tablet', dnsName: 'tablet.tail1234.ts.net', ip: '100.88.7.6' },
]

test('a phone paired on Wi-Fi still gets its Tailscale address tried, after the Wi-Fi ones', () => {
  const hosts = dialHosts({ addresses: ['192.168.1.20'] }, [], tailnet, new Set())
  expect(hosts).toEqual(['192.168.1.20', '100.101.2.3', '100.88.7.6'])
})

test('a tailnet peer another paired phone holds is not dialed', () => {
  const hosts = dialHosts({ addresses: ['192.168.1.20'] }, [], tailnet, new Set(['tablet.tail1234.ts.net']))
  expect(hosts).toEqual(['192.168.1.20', '100.101.2.3'])
})

test('a phone with a Tailscale name dials only its own tailnet address', () => {
  const hosts = dialHosts({ addresses: [], tailscaleName: 'Pixel.tail1234.ts.net.' }, ['192.168.1.20'], tailnet, new Set())
  expect(hosts).toEqual(['192.168.1.20', '100.101.2.3'])
})

test('a Tailscale name that is gone from the tailnet falls back to the unclaimed peers', () => {
  const hosts = dialHosts({ addresses: [], tailscaleName: 'old.tail1234.ts.net' }, [], tailnet, new Set(['pixel.tail1234.ts.net']))
  expect(hosts).toEqual(['100.88.7.6'])
})

test('the Tailscale name of a tailnet address is found', () => {
  expect(tailnetNameOf('100.101.2.3', tailnet)).toBe('pixel.tail1234.ts.net')
  expect(tailnetNameOf('192.168.1.20', tailnet)).toBeUndefined()
})

test('pairing the same phone again keeps its Tailscale name and addresses', () => {
  type Known = { publicKey: string; addresses: string[]; tailscaleName?: string }
  const before: Known = { publicKey: 'aa', addresses: ['100.101.2.3'], tailscaleName: 'pixel.tail1234.ts.net' }
  const fresh: Known = { publicKey: 'aa', addresses: ['192.168.1.20'] }
  expect(keepKnownRoutes(fresh, before)).toEqual({
    publicKey: 'aa',
    addresses: ['192.168.1.20', '100.101.2.3'],
    tailscaleName: 'pixel.tail1234.ts.net',
  })
  // A different key is a different phone: nothing carries over.
  expect(keepKnownRoutes(fresh, { ...before, publicKey: 'bb' })).toBe(fresh)
})
