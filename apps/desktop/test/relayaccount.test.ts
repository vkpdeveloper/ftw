import { afterEach, expect, test } from 'bun:test'
import type { IncomingMessage } from 'node:http'
import type { AddressInfo } from 'node:net'
import WebSocket, { WebSocketServer } from 'ws'
import { RelayAccount, type AccountDevice } from '../src/core/relayaccount'

const wait = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms))
async function until(check: () => boolean, ms = 2000) {
  const end = Date.now() + ms
  while (!check()) {
    if (Date.now() > end) throw new Error('timed out')
    await wait(5)
  }
}

const servers: WebSocketServer[] = []
const accounts: RelayAccount[] = []
afterEach(() => {
  for (const account of accounts.splice(0)) account.stop()
  for (const server of servers.splice(0)) {
    for (const client of server.clients) client.terminate()
    server.close()
  }
})

const MY_KEY = 'aa'.repeat(32)
const PHONE = 'bb'.repeat(32)

async function fakeAccountRelay(status?: number) {
  const sockets: { ws: WebSocket; request: IncomingMessage }[] = []
  const heard: unknown[] = []
  const server = new WebSocketServer({ port: 0, host: '127.0.0.1', verifyClient: (_info, done) => (status ? done(false, status) : done(true)) })
  servers.push(server)
  server.on('connection', (ws, request) => {
    sockets.push({ ws, request })
    ws.on('message', (data) => heard.push(JSON.parse(String(data))))
  })
  await new Promise((resolve) => server.once('listening', resolve))
  return { url: `http://127.0.0.1:${(server.address() as AddressInfo).port}`, sockets, heard }
}

function account(url: string, hooks: { onPair?: (from: string) => void; onRefused?: () => void } = {}) {
  const lists: (readonly AccountDevice[])[] = []
  const client = new RelayAccount({
    access: () => ({ url, token: 'tok' }),
    key: MY_KEY,
    name: "Vee's Mac",
    platform: 'macos',
    role: 'computer',
    onDevices: (devices) => lists.push(devices),
    ...hooks,
  })
  accounts.push(client)
  return { client, lists }
}

test('the account connection says who this computer is, keeps the device list, calls and hears a phone ask to pair', async () => {
  const relay = await fakeAccountRelay()
  const asked: string[] = []
  const { client, lists } = account(relay.url, { onPair: (from) => asked.push(from) })
  client.start()
  await until(() => relay.sockets.length === 1)
  const { ws, request } = relay.sockets[0]!
  const url = new URL(request.url ?? '/', 'http://relay')
  expect(url.pathname).toBe('/v1/account')
  expect(Object.fromEntries(url.searchParams)).toEqual({ key: MY_KEY, role: 'computer', platform: 'macos', name: "Vee's Mac" })
  expect(request.headers.authorization).toBe('Bearer tok')

  ws.send(
    JSON.stringify({
      t: 'devices',
      devices: [
        { key: MY_KEY, name: "Vee's Mac", platform: 'macos', role: 'computer', since: 1 },
        { key: PHONE, name: 'Pixel', platform: 'android', role: 'phone', since: 2 },
        { key: 'not a key', name: 'x', platform: 'android', role: 'phone', since: 3 },
      ],
    }),
  )
  await until(() => lists.length === 1)
  expect(lists[0]!.map((d) => d.key)).toEqual([MY_KEY, PHONE])
  expect(client.device(PHONE)).toMatchObject({ name: 'Pixel', role: 'phone', since: 2 })

  expect(client.call(PHONE, 'apac-se', true)).toBe(true)
  expect(client.call(PHONE, 'weur')).toBe(true)
  await until(() => relay.heard.length === 2)
  expect(relay.heard).toEqual([
    { t: 'call', to: PHONE, region: 'apac-se', pair: true },
    { t: 'call', to: PHONE, region: 'weur' },
  ])

  ws.send(JSON.stringify({ t: 'pair', from: 'nope' }))
  ws.send(JSON.stringify({ t: 'pair', from: PHONE }))
  await until(() => asked.length === 1)
  expect(asked).toEqual([PHONE])

  // A change of network: a new connection at once, and the list is empty until it says again.
  client.kick()
  expect(client.devices).toEqual([])
  expect(lists.at(-1)).toEqual([])
  expect(client.call(PHONE, 'apac-se')).toBe(false)
  await until(() => relay.sockets.length === 2)
  await until(() => ws.readyState === WebSocket.CLOSED)
  await until(() => client.connected)
})

test('a refused token signs out and is not tried again; signed out, nothing opens', async () => {
  const relay = await fakeAccountRelay(401)
  let refused = 0
  const { client } = account(relay.url, { onRefused: () => refused++ })
  client.start()
  await until(() => refused === 1)
  await wait(2500)
  expect(refused).toBe(1)

  const open = await fakeAccountRelay()
  const signedOut = new RelayAccount({ access: () => null, key: MY_KEY, name: 'Mac', platform: 'macos', role: 'computer' })
  accounts.push(signedOut)
  signedOut.start()
  await wait(50)
  expect(open.sockets).toHaveLength(0)
})

test('a dropped connection opens again', async () => {
  const relay = await fakeAccountRelay()
  const { client } = account(relay.url)
  client.start()
  await until(() => relay.sockets.length === 1)
  relay.sockets[0]!.ws.terminate()
  await until(() => relay.sockets.length === 2, 3500)
  // The relay takes the socket a moment before the client hears the upgrade answer and counts itself open.
  await until(() => client.connected)
  expect(client.connected).toBe(true)
})
