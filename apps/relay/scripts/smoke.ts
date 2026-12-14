// Runs a phone and a computer through a relay and times them.
//
//   RELAY_SECRET=... bun scripts/smoke.ts [url]     mints a token with the relay's secret
//   RELAY_TOKEN=...  bun scripts/smoke.ts [url]     uses a token from signing in
//   ... bun scripts/smoke.ts [url] --windows        compares ack window sizes instead
//
// Checks wait/peer, forwarding both ways, acks, the 4 MiB window, replacing a
// connection (4001 and 4000) and the 1 MiB message limit, then prints round
// trips and throughput. Each run uses a fresh random room.

import { accountId, keysFor, signToken } from '../src/keys'

const base = (process.argv.slice(2).find((arg) => !arg.startsWith('--')) ?? 'http://127.0.0.1:8787').replace(/\/$/, '')
const wsBase = base.replace(/^http/, 'ws')
const WINDOW = 4 << 20
const ACK_EVERY = 128 << 10

async function tokenFor(): Promise<string> {
  if (process.env.RELAY_TOKEN) return process.env.RELAY_TOKEN
  const secret = process.env.RELAY_SECRET
  if (!secret) throw new Error('set RELAY_TOKEN or RELAY_SECRET')
  const keys = await keysFor(secret)
  return (await signToken(keys, await accountId(keys, 'smoke-test'), Date.now())).token
}

type Event = { kind: 'text'; text: string } | { kind: 'binary'; data: Uint8Array<ArrayBuffer> } | { kind: 'close'; code: number }

/** A WebSocket whose events can be awaited in order. */
class Side {
  readonly ws: WebSocket
  private readonly queue: Event[] = []
  private waiter: ((event: Event) => void) | null = null
  received = 0
  private lastAck = 0
  /** Answers binary with an ack every 128 KiB, as a device does. */
  autoAck = false

  constructor(url: string, token: string) {
    this.ws = new WebSocket(url, { headers: { authorization: `Bearer ${token}` } } as unknown as string[])
    this.ws.binaryType = 'arraybuffer'
    this.ws.onmessage = (message) => {
      if (typeof message.data === 'string') return this.push({ kind: 'text', text: message.data })
      const data = new Uint8Array(message.data as ArrayBuffer)
      this.received += data.length
      if (this.autoAck && this.received - this.lastAck >= ACK_EVERY) {
        this.lastAck = this.received
        this.ws.send(JSON.stringify({ t: 'ack', n: this.received }))
      }
      this.push({ kind: 'binary', data })
    }
    this.ws.onclose = (event) => this.push({ kind: 'close', code: event.code })
  }

  private push(event: Event) {
    if (this.waiter) {
      const waiter = this.waiter
      this.waiter = null
      waiter(event)
    } else {
      this.queue.push(event)
    }
  }

  next(timeoutMs = 10_000): Promise<Event> {
    const queued = this.queue.shift()
    if (queued) return Promise.resolve(queued)
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error('timed out')), timeoutMs)
      this.waiter = (event) => {
        clearTimeout(timer)
        resolve(event)
      }
    })
  }

  async expectText(t: string) {
    const event = await this.next()
    if (event.kind !== 'text' || JSON.parse(event.text).t !== t) throw new Error(`expected ${t}, got ${JSON.stringify(event)}`)
  }

  async expectClose(code: number) {
    for (;;) {
      const event = await this.next()
      if (event.kind === 'close') {
        if (event.code !== code) throw new Error(`expected close ${code}, got ${event.code}`)
        return
      }
    }
  }
}

function check(label: string) {
  console.log(`ok  ${label}`)
}

function percentile(sorted: number[], p: number) {
  return sorted[Math.min(sorted.length - 1, Math.floor((p / 100) * sorted.length))]!
}

/**
 * Sends [total] bytes phone -> computer in 64 KiB messages, keeping at most
 * [window] unacked. Each message carries its send time, so the computer sees
 * how long a byte waits behind the ones in flight: what a tap or a pong sent
 * during a transfer would wait.
 */
async function bulk(phone: Side, computer: Side, window: number, total: number) {
  computer.autoAck = true
  // Acks count everything since `peer`; what came before this transfer is the base.
  const base = computer.received
  const chunk = new Uint8Array(64 << 10)
  const stamp = new DataView(chunk.buffer)
  let sent = 0
  let acked = 0
  const ackWaiters: (() => void)[] = []
  const acks = (async () => {
    while (acked < total) {
      const event = await phone.next(60_000)
      if (event.kind === 'close') return
      if (event.kind === 'text') {
        acked = JSON.parse(event.text).n - base
        ackWaiters.splice(0).forEach((wake) => wake())
      }
    }
  })()
  const waits: number[] = []
  const start = performance.now()
  const receive = (async () => {
    while (computer.received - base < total) {
      const event = await computer.next(60_000)
      if (event.kind === 'binary') waits.push(performance.now() - new DataView(event.data.buffer, event.data.byteOffset).getFloat64(0))
    }
  })()
  while (sent < total) {
    while (sent - acked + chunk.length > window) await new Promise<void>((wake) => ackWaiters.push(wake))
    stamp.setFloat64(0, performance.now())
    phone.ws.send(chunk)
    sent += chunk.length
  }
  await receive
  const ms = performance.now() - start
  // The last ack may never come when the total is not a multiple of 128 KiB.
  ackWaiters.splice(0).forEach((wake) => wake())
  await Promise.race([acks, Bun.sleep(2000)])
  waits.sort((a, b) => a - b)
  return { mibps: total / (1 << 20) / (ms / 1000), waitP50: percentile(waits, 50), waitP90: percentile(waits, 90) }
}

const token = await tokenFor()
const newRoom = () => [...crypto.getRandomValues(new Uint8Array(16))].map((b) => b.toString(16).padStart(2, '0')).join('')
const room = newRoom()
const connect = (role: string, inRoom = room) => new Side(`${wsBase}/v1/connect?room=${inRoom}&role=${role}`, token)

console.log(`relay ${base}, room ${room}`)
console.log(`where: ${await (await fetch(`${base}/v1/where`)).text()}`)

if (process.argv.includes('--windows')) {
  // What the window size buys: the same transfer with smaller and bigger windows, each in a fresh room.
  console.log('| Window | Throughput | A byte waits, p50 | p90 |')
  console.log('|---|---|---|---|')
  for (const [label, window] of [['256 KiB', 256 << 10], ['1 MiB', 1 << 20], ['2 MiB', 2 << 20], ['4 MiB (the protocol)', 4 << 20], ['none', Infinity]] as const) {
    const inRoom = newRoom()
    const phone = connect('phone', inRoom)
    await phone.expectText('wait')
    const computer = connect('computer', inRoom)
    await computer.expectText('peer')
    await phone.expectText('peer')
    const r = await bulk(phone, computer, window, 8 << 20)
    console.log(`| ${label} | ${r.mibps.toFixed(2)} MiB/s | ${r.waitP50.toFixed(0)} ms | ${r.waitP90.toFixed(0)} ms |`)
    computer.ws.close(1000)
    phone.ws.close(1000)
  }
  process.exit(0)
}

// Refusals.
const upgrade = (bearer: string) => ({
  upgrade: 'websocket',
  connection: 'Upgrade',
  'sec-websocket-version': '13',
  'sec-websocket-key': 'dGhlIHNhbXBsZSBub25jZQ==',
  authorization: `Bearer ${bearer}`,
})
const bad = await fetch(`${base}/v1/connect?room=${room}&role=phone`, { headers: upgrade('nope') })
if (bad.status !== 401) throw new Error(`bad token: ${bad.status}`)
check('a bad token gets 401')
const badRoom = await fetch(`${base}/v1/connect?room=xyz&role=phone`, { headers: upgrade(token) })
if (badRoom.status !== 400) throw new Error(`bad room: ${badRoom.status}`)
check('a bad room gets 400')

// Joining.
const joinStart = performance.now()
const phone = connect('phone')
await phone.expectText('wait')
const phoneJoinMs = performance.now() - joinStart
check(`phone waits (${phoneJoinMs.toFixed(0)} ms to open)`)
const computerStart = performance.now()
const computer = connect('computer')
await computer.expectText('peer')
await phone.expectText('peer')
check(`computer joins and both get peer (${(performance.now() - computerStart).toFixed(0)} ms)`)

// Round trips: computer -> relay -> phone -> relay -> computer, small messages as for a tap.
const rtts: number[] = []
for (let i = 0; i < 40; i++) {
  const payload = crypto.getRandomValues(new Uint8Array(64))
  const sent = performance.now()
  computer.ws.send(payload)
  const atPhone = await phone.next()
  if (atPhone.kind !== 'binary' || atPhone.data.length !== 64) throw new Error('phone got the wrong message')
  phone.ws.send(atPhone.data)
  const back = await computer.next()
  if (back.kind !== 'binary' || !back.data.every((byte, j) => byte === payload[j])) throw new Error('echo differs')
  rtts.push(performance.now() - sent)
}
rtts.sort((a, b) => a - b)
check(`40 round trips through the relay: p50 ${percentile(rtts, 50).toFixed(1)} ms, p90 ${percentile(rtts, 90).toFixed(1)} ms, min ${rtts[0]!.toFixed(1)} ms`)

// Acks pass through.
phone.ws.send(JSON.stringify({ t: 'ack', n: 64 }))
await computer.expectText('ack')
check('a device ack reaches the other side')

// Throughput: 16 MiB phone -> computer in 64 KiB messages within the 4 MiB window.
const flow = await bulk(phone, computer, WINDOW, 16 << 20)
check(`16 MiB phone to computer with a 4 MiB window: ${flow.mibps.toFixed(2)} MiB/s, a byte waits p50 ${flow.waitP50.toFixed(0)} ms`)

// A new phone connection replaces the old one and ends the session.
const phone2 = connect('phone')
await phone.expectClose(4001)
await computer.expectClose(4000)
await phone2.expectText('wait')
check('a new phone connection: old one 4001, computer 4000, new one waits')

// A message over 1 MiB ends the session.
const computer2 = connect('computer')
await computer2.expectText('peer')
await phone2.expectText('peer')
computer2.ws.send(new Uint8Array((1 << 20) + 1))
await computer2.expectClose(1009)
await phone2.expectClose(4000)
check('a message over 1 MiB: sender 1009, other side 4000')

// Leaving ends the other side's session.
const phone3 = connect('phone')
await phone3.expectText('wait')
const computer3 = connect('computer')
await computer3.expectText('peer')
await phone3.expectText('peer')
computer3.ws.close(1000)
await phone3.expectClose(4000)
check('the computer leaving closes the phone with 4000')

console.log('all good')
process.exit(0)
