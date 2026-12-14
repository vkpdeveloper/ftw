// Runs a phone and a computer through a relay and times them.
//
//   RELAY_SECRET=... bun scripts/smoke.ts [url]     mints a token with the relay's secret
//   RELAY_TOKEN=...  bun scripts/smoke.ts [url]     uses a token from signing in
//
// Checks wait/peer, forwarding both ways, acks, the 1 MiB window, replacing a
// connection (4001 and 4000) and the 1 MiB message limit, then prints round
// trips and throughput. Each run uses a fresh random room.

import { accountId, keysFor, signToken } from '../src/keys'

const base = (process.argv[2] ?? 'http://127.0.0.1:8787').replace(/\/$/, '')
const wsBase = base.replace(/^http/, 'ws')
const WINDOW = 1 << 20
const ACK_EVERY = 128 << 10

async function tokenFor(): Promise<string> {
  if (process.env.RELAY_TOKEN) return process.env.RELAY_TOKEN
  const secret = process.env.RELAY_SECRET
  if (!secret) throw new Error('set RELAY_TOKEN or RELAY_SECRET')
  const keys = await keysFor(secret)
  return (await signToken(keys, await accountId(keys, 'smoke-test'), Date.now())).token
}

type Event = { kind: 'text'; text: string } | { kind: 'binary'; data: Uint8Array } | { kind: 'close'; code: number }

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

const token = await tokenFor()
const room = [...crypto.getRandomValues(new Uint8Array(16))].map((b) => b.toString(16).padStart(2, '0')).join('')
const connect = (role: string) => new Side(`${wsBase}/v1/connect?room=${room}&role=${role}`, token)

console.log(`relay ${base}, room ${room}`)
console.log(`where: ${await (await fetch(`${base}/v1/where`)).text()}`)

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

// Throughput: 16 MiB phone -> computer in 64 KiB messages within the 1 MiB window.
computer.autoAck = true
const total = 16 << 20
const chunk = new Uint8Array(64 << 10)
let sent = 0
let acked = 0
const ackWaiters: (() => void)[] = []
const phoneListen = (async () => {
  for (;;) {
    const event = await phone.next(30_000)
    if (event.kind === 'close') return
    if (event.kind === 'text') {
      acked = JSON.parse(event.text).n
      ackWaiters.splice(0).forEach((wake) => wake())
      if (acked >= total) return
    }
  }
})()
const received0 = computer.received
const flowStart = performance.now()
while (sent < total) {
  while (sent - acked + chunk.length > WINDOW) await new Promise<void>((wake) => ackWaiters.push(wake))
  phone.ws.send(chunk)
  sent += chunk.length
}
while (computer.received - received0 < total) await computer.next(30_000)
const flowMs = performance.now() - flowStart
await phoneListen
check(`16 MiB phone to computer with a 1 MiB window: ${((total / (1 << 20)) / (flowMs / 1000)).toFixed(1)} MiB/s`)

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
