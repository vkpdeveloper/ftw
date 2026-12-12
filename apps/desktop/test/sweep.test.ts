import { expect, test } from 'bun:test'
import { createServer } from 'node:net'
import { respond } from '../src/core/channel'
import { fingerprint, generateKeyPair } from '../src/core/noise'
import { peekPhone, sweepTargets } from '../src/main/sweep'

test('the sweep covers the /24 of each private address, not Tailscale or loopback', () => {
  const targets = sweepTargets({
    en0: [{ address: '192.168.1.20', family: 'IPv4', internal: false }],
    utun4: [{ address: '100.72.30.98', family: 'IPv4', internal: false }],
    lo0: [{ address: '127.0.0.1', family: 'IPv4', internal: true }],
    en1: [{ address: 'fe80::1', family: 'IPv6', internal: false }],
  })
  expect(targets.length).toBe(253)
  expect(targets).toContain('192.168.1.1')
  expect(targets).toContain('192.168.1.254')
  expect(targets).not.toContain('192.168.1.20')
  expect(targets.some((t) => t.startsWith('100.'))).toBe(false)
})

test('no private network, no sweep', () => {
  expect(sweepTargets({ utun4: [{ address: '100.72.30.98', family: 'IPv4', internal: false }] })).toEqual([])
})

test('a peek reads the phone name and key from msg 2 and goes no further', async () => {
  const phoneKey = generateKeyPair()
  let finished = false
  const server = createServer((socket) => {
    respond(socket, phoneKey, Buffer.from(JSON.stringify({ name: 'Nord', platform: 'android' })))
      .then(() => (finished = true))
      .catch(() => socket.destroy())
  })
  await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve))
  const port = (server.address() as { port: number }).port
  const phone = await peekPhone('127.0.0.1', port)
  server.close()
  expect(phone).toEqual({ name: 'Nord', fingerprint: fingerprint(phoneKey.publicKey), addresses: ['127.0.0.1'], port })
  // The computer stopped before msg 3: the phone never finished a handshake.
  expect(finished).toBe(false)
})
