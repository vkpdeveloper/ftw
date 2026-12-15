import { expect, test } from 'bun:test'
import type { Socket } from 'node:net'
import { fingerprint } from '../src/core/noise'
import { dialHosts, mergeCandidates, tailnetNameOf, withAccountPhones } from '../src/main/discovery'
import { dialFirst } from '../src/main/link'

const lan = [{ name: 'Nord', fingerprint: 'aa11', addresses: ['192.168.1.20'], port: 47811 }]
const tailnet = [
  { name: 'oneplus-nord-6', dnsName: 'nord.tail1234.ts.net', ip: '100.90.1.2', fingerprint: 'aa11' },
  { name: 'pixel', dnsName: 'pixel.tail1234.ts.net', ip: '100.90.1.3', fingerprint: 'bb22' },
  { name: 'tv', dnsName: 'tv.tail1234.ts.net', ip: '100.90.1.4' },
]

test('a phone on both Wi-Fi and Tailscale is one entry that dials Wi-Fi and keeps its Tailscale name', () => {
  const list = mergeCandidates(lan, tailnet, new Set(), new Set())
  expect(list.map((c) => c.key)).toEqual(['lan:aa11', 'ts:pixel.tail1234.ts.net'])
  expect(list[0]).toMatchObject({ host: '192.168.1.20', path: 'lan', routes: ['lan', 'tailscale'], tailscaleName: 'nord.tail1234.ts.net', tailscaleHost: '100.90.1.2' })
  expect(list[1]).toMatchObject({ host: '100.90.1.3', path: 'tailscale', routes: ['tailscale'], fingerprint: 'bb22' })
})

test('a tailnet device whose key could not be read is not listed', () => {
  expect(mergeCandidates([], tailnet, new Set(), new Set()).some((c) => c.name === 'tv')).toBe(false)
})

test('a phone paired on one route counts as paired on the other', () => {
  const list = mergeCandidates([], tailnet, new Set(['aa11']), new Set())
  expect(list.find((c) => c.fingerprint === 'aa11')?.paired).toBe(true)
})

test('a paired phone finds its tailnet address by key even without a Tailscale name', () => {
  expect(dialHosts({ id: 'aa11', addresses: ['192.168.1.20'] }, [], tailnet, new Set(['pixel.tail1234.ts.net']))).toEqual([
    '192.168.1.20',
    '100.90.1.2',
  ])
})

test('a typed Tailscale name is matched like its address', () => {
  const tailnet = [{ name: 'nord', dnsName: 'nord.tail1234.ts.net.', ip: '100.101.102.103' }]
  expect(tailnetNameOf('NORD.tail1234.ts.net', tailnet)).toBe('nord.tail1234.ts.net.')
  expect(tailnetNameOf('100.101.102.103', tailnet)).toBe('nord.tail1234.ts.net.')
  expect(tailnetNameOf('pixel.tail1234.ts.net', tailnet)).toBeUndefined()
})

test('pairing dials the Tailscale address when Wi-Fi does not answer', async () => {
  const tried: string[] = []
  const dialer = async (host: string) => {
    tried.push(host)
    if (host.startsWith('192.168.')) throw new Error('timed out')
    return {} as Socket
  }
  const result = await dialFirst('192.168.1.20', '100.101.102.103', 47811, dialer)
  expect(result.host).toBe('100.101.102.103')
  expect(tried).toEqual(['192.168.1.20', '100.101.102.103'])
  await expect(dialFirst('192.168.1.20', undefined, 47811, dialer)).rejects.toThrow('timed out')
})

test('a phone on the relay account is one more route of the same phone, or its own entry found nowhere else', () => {
  const nordKey = Buffer.alloc(32, 1)
  const awayKey = Buffer.alloc(32, 2)
  const found = mergeCandidates([{ name: 'Nord', fingerprint: fingerprint(nordKey), addresses: ['192.168.1.20'], port: 47811 }], [], new Set(), new Set())
  const devices = [
    { key: nordKey.toString('hex'), name: 'OnePlus Nord 6', role: 'phone' },
    { key: awayKey.toString('hex'), name: 'Pixel', role: 'phone' },
    { key: Buffer.alloc(32, 3).toString('hex'), name: 'Mac mini', role: 'computer' },
  ]
  const list = withAccountPhones(found, devices, new Set([fingerprint(awayKey)]))
  expect(list).toHaveLength(2)
  expect(list[0]).toMatchObject({ key: found[0]!.key, host: '192.168.1.20', path: 'lan', routes: ['lan', 'relay'], relayKey: nordKey.toString('hex') })
  expect(list[1]).toMatchObject({ key: `relay:${fingerprint(awayKey)}`, name: 'Pixel', host: 'relay', path: 'relay', routes: ['relay'], paired: true })
  // The list discovery keeps is not changed.
  expect(found[0]!.routes).toEqual(['lan'])
})
