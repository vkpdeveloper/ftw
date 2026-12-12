import { expect, test } from 'bun:test'
import { androidPeers, isStatusJson, tailscaleCommands } from '../src/main/discovery'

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

test('only real status output counts as an answer from the CLI', () => {
  expect(isStatusJson('{"BackendState":"Running","Peer":{}}')).toBe(true)
  expect(isStatusJson('')).toBe(false)
  expect(isStatusJson('{"error":"x"}')).toBe(false)
})

test('every platform looks for the CLI by full path before PATH', () => {
  expect(tailscaleCommands('darwin')[0]).toBe('/Applications/Tailscale.app/Contents/MacOS/Tailscale')
  expect(tailscaleCommands('win32')[0]).toEndWith('\\Tailscale\\tailscale.exe')
  expect(tailscaleCommands('linux')).toContain('/usr/bin/tailscale')
  for (const platform of ['darwin', 'win32', 'linux'] as const) expect(tailscaleCommands(platform).at(-1)).toBe('tailscale')
})
