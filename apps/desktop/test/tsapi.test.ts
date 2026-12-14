import { afterEach, expect, test } from 'bun:test'
import { mkdtempSync, rmSync } from 'node:fs'
import { createServer, type IncomingMessage, type Server } from 'node:http'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { androidPeers, isStatusJson } from '../src/main/discovery'
import { askStatus, lsofEndpoint, macsysEndpoint, socketPaths, statusRequest } from '../src/main/tsapi'

const STATUS = JSON.stringify({
  BackendState: 'Running',
  Peer: { a: { HostName: 'pixel', DNSName: 'pixel.tail1234.ts.net.', OS: 'android', Online: true, TailscaleIPs: ['100.101.2.3'] } },
})

const servers: Server[] = []
const dirs: string[] = []
afterEach(() => {
  for (const server of servers.splice(0)) server.close()
  for (const dir of dirs.splice(0)) rmSync(dir, { recursive: true, force: true })
})

function serve(handler: (req: IncomingMessage) => { status: number; body: string }) {
  const seen: IncomingMessage[] = []
  const server = createServer((req, res) => {
    seen.push(req)
    const { status, body } = handler(req)
    res.writeHead(status, { 'content-type': 'application/json' })
    res.end(body)
  })
  servers.push(server)
  return { server, seen }
}

test("tailscaled's socket where each system keeps it", () => {
  expect(socketPaths('darwin')).toEqual(['/var/run/tailscaled.socket'])
  expect(socketPaths('linux')).toEqual(['/var/run/tailscale/tailscaled.sock', '/run/tailscale/tailscaled.sock'])
  expect(socketPaths('win32')[0]).toBe('\\\\.\\pipe\\ProtectedPrefix\\Administrators\\Tailscale\\tailscaled')
})

test('the standalone Mac app: the port from the ipnport link, the token from its proof file', () => {
  const files: Record<string, string> = { '/Library/Tailscale/sameuserproof-49152': 'a1b2c3d4e5\n' }
  const read = {
    link: (path: string) => (path === '/Library/Tailscale/ipnport' ? '49152' : ''),
    file: (path: string) => {
      if (!(path in files)) throw new Error('ENOENT')
      return files[path]
    },
  }
  expect(macsysEndpoint(read)).toEqual({ port: 49152, token: 'a1b2c3d4e5' })
  expect(macsysEndpoint({ ...read, link: () => 'not-a-port' })).toBeNull()
  expect(macsysEndpoint({ ...read, link: () => '70000' })).toBeNull()
  expect(macsysEndpoint({ ...read, link: () => { throw new Error('ENOENT') } })).toBeNull()
  expect(macsysEndpoint({ ...read, file: () => 'has spaces in it' })).toBeNull()
})

test('the App Store app: the proof file its network extension holds open, as lsof -F lists it', () => {
  const output = [
    'p812',
    'cIPNExtension',
    'f12',
    'n/Users/me/Library/Group Containers/W5364U7YZB.io.tailscale.ipn.macos/sameuserproof-61577-2ae2ec9e0aa2005784f1',
  ].join('\n')
  expect(lsofEndpoint(output)).toEqual({ port: 61577, token: '2ae2ec9e0aa2005784f1' })
  expect(lsofEndpoint('p812\nn/dev/null\n')).toBeNull()
  expect(lsofEndpoint('n/x.io.tailscale.ipn.macos/sameuserproof-99999999-abc')).toBeNull()
})

test('the request carries the Host and header Tailscale sends, and the token only on a port', () => {
  const socket = statusRequest({ socketPath: '/var/run/tailscaled.socket' })
  expect(socket).toMatchObject({ socketPath: '/var/run/tailscaled.socket', path: '/localapi/v0/status' })
  expect(socket.headers).toEqual({ Host: 'local-tailscaled.sock', 'Sec-Tailscale': 'localapi' })
  const port = statusRequest({ port: 49152, token: 'tok' })
  expect(port).toMatchObject({ host: '127.0.0.1', port: 49152 })
  expect(port.headers.Authorization).toBe(`Basic ${Buffer.from(':tok').toString('base64')}`)
})

test('status over a Unix socket reads as the CLI output does', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'tsapi-'))
  dirs.push(dir)
  const socketPath = join(dir, 'tailscaled.sock')
  const { server, seen } = serve(() => ({ status: 200, body: STATUS }))
  await new Promise<void>((resolve) => server.listen(socketPath, resolve))
  const out = await askStatus({ socketPath })
  expect(out).not.toBeNull()
  expect(isStatusJson(out!)).toBe(true)
  expect(androidPeers(out!)).toEqual([{ name: 'pixel', dnsName: 'pixel.tail1234.ts.net', ip: '100.101.2.3' }])
  expect(seen[0].url).toBe('/localapi/v0/status')
  expect(seen[0].headers['sec-tailscale']).toBe('localapi')
})

test('status over a localhost port with the token; a refusal or nothing there is null', async () => {
  const { server, seen } = serve((req) =>
    req.headers.authorization === `Basic ${Buffer.from(':tok').toString('base64')}` ? { status: 200, body: STATUS } : { status: 403, body: 'no' },
  )
  const port = await new Promise<number>((resolve) => server.listen(0, '127.0.0.1', () => resolve((server.address() as { port: number }).port)))
  expect(await askStatus({ port, token: 'tok' })).toBe(STATUS)
  expect(await askStatus({ port, token: 'wrong' })).toBeNull()
  expect(seen).toHaveLength(2)
  expect(await askStatus({ socketPath: join(tmpdir(), 'no-such-tailscaled.sock') })).toBeNull()
})
