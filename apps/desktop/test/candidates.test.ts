import { expect, test } from 'bun:test'
import { dialHosts, mergeCandidates } from '../src/main/discovery'

const lan = [{ name: 'Nord', fingerprint: 'aa11', addresses: ['192.168.1.20'], port: 47811 }]
const tailnet = [
  { name: 'oneplus-nord-6', dnsName: 'nord.tail1234.ts.net', ip: '100.90.1.2', fingerprint: 'aa11' },
  { name: 'pixel', dnsName: 'pixel.tail1234.ts.net', ip: '100.90.1.3', fingerprint: 'bb22' },
  { name: 'tv', dnsName: 'tv.tail1234.ts.net', ip: '100.90.1.4' },
]

test('a phone on both Wi-Fi and Tailscale is one entry that dials Wi-Fi and keeps its Tailscale name', () => {
  const list = mergeCandidates(lan, tailnet, new Set(), new Set())
  expect(list.map((c) => c.key)).toEqual(['lan:aa11', 'ts:pixel.tail1234.ts.net'])
  expect(list[0]).toMatchObject({ host: '192.168.1.20', path: 'lan', routes: ['lan', 'tailscale'], tailscaleName: 'nord.tail1234.ts.net' })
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
