import { expect, test } from 'bun:test'
import { createServer, connect, type AddressInfo, type Socket } from 'node:net'
import { startProxy } from '../bench/netsim'

/** An echo server, and a client through a proxy with [rttMs] and [mbps]. */
async function through(rttMs: number, mbps: number) {
  const server = createServer((s) => s.pipe(s))
  await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve))
  const proxy = await startProxy((server.address() as AddressInfo).port, { name: 't', rttMs, mbps, loss: 0, bufferBytes: 256 * 1024 })
  const client: Socket = await new Promise((resolve) => {
    const s = connect(proxy.port, '127.0.0.1', () => resolve(s))
  })
  return {
    client,
    proxy,
    close: async () => {
      client.destroy()
      await proxy.close()
      server.close()
    },
  }
}

test('a byte comes back one round trip later', async () => {
  const { client, close } = await through(300, 1000)
  const start = performance.now()
  const back = new Promise<void>((resolve) => client.once('data', () => resolve()))
  client.write('x')
  await back
  const ms = performance.now() - start
  expect(ms).toBeGreaterThanOrEqual(298)
  // Two round trips would take 600.
  expect(ms).toBeLessThan(590)
  await close()
})

test('bytes move no faster than the link rate', async () => {
  const { client, proxy, close } = await through(0, 8)
  const total = 400_000
  let got = 0
  const start = performance.now()
  const done = new Promise<void>((resolve) =>
    client.on('data', (c: Buffer) => {
      got += c.length
      if (got >= total) resolve()
    }),
  )
  client.write(Buffer.alloc(total))
  await done
  // 400 KB at 8 Mbit/s (1 MB/s) is 0.4 s one way, and again on the way back, overlapped.
  expect(performance.now() - start).toBeGreaterThanOrEqual(380)
  expect(proxy.bytes().up).toBe(total)
  await close()
})
