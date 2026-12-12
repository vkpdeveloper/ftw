import { expect, test } from 'bun:test'
import { androidPeers } from '../src/main/discovery'

test('online Android peers come out of tailscale status --json', () => {
  const json = JSON.stringify({
    Self: { HostName: 'macmini', OS: 'macOS' },
    Peer: {
      a: { HostName: 'oneplus-nord-6', DNSName: 'nord.tail1234.ts.net.', OS: 'android', Online: true, TailscaleIPs: ['100.90.1.2', 'fd7a:115c:a1e0::1'] },
      b: { HostName: 'iphone-11', DNSName: 'iphone-11.tail1234.ts.net.', OS: 'iOS', Online: true, TailscaleIPs: ['100.90.1.3'] },
      c: { HostName: 'old-pixel', DNSName: 'old-pixel.tail1234.ts.net.', OS: 'android', Online: false, TailscaleIPs: ['100.90.1.4'] },
    },
  })
  expect(androidPeers(json)).toEqual([{ name: 'oneplus-nord-6', dnsName: 'nord.tail1234.ts.net', ip: '100.90.1.2' }])
})

test('output that is not status JSON gives no peers', () => {
  expect(androidPeers('')).toEqual([])
  expect(androidPeers('Tailscale is stopped.')).toEqual([])
})
