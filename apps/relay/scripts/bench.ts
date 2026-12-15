// Times a relay the way a phone and a computer use it, one fresh room per run:
//
//   setup      the computer opens a room and gets `wait`, calls the phone on
//              its account connection, the phone joins and both get `peer`;
//              then three messages c->p, p->c, c->p, as a Noise_XX handshake
//   round trip 64-byte message computer -> phone -> computer, as a tap and its answer
//   typing     100-byte messages 30 ms apart, computer -> phone, one-way delay
//   transfer   16 MiB phone -> computer within the ack window, and meanwhile a
//              64-byte round trip every 100 ms (a tap while a file comes in)
//
//   RELAY_SECRET=... bun scripts/bench.ts <url> [--runs 3] [--window 4]
//   RELAY_TOKEN=...  bun scripts/bench.ts <url>
//
// Both devices run in this process, so one-way delays use one clock. Prints a
// row per run and the median of each column.

import { accountId, keysFor, signToken } from '../src/keys'

const args = process.argv.slice(2)
const flag = (name: string, fallback: number) => {
  const at = args.indexOf(`--${name}`)
  return at >= 0 ? Number(args[at + 1]) : fallback
}
const base = (args.find((arg, i) => !arg.startsWith('--') && !args[i - 1]?.startsWith('--')) ?? 'http://127.0.0.1:8787').replace(/\/$/, '')
const RUNS = flag('runs', 3)
const WINDOW = flag('window', 4) * (1 << 20)
const ACK_EVERY = 128 << 10

type Event = { kind: 'text'; text: string } | { kind: 'binary'; data: Uint8Array<ArrayBuffer>; at: number } | { kind: 'close'; code: number }

/** A WebSocket whose events can be awaited in order; acks binary every 128 KiB, as a device does. */
class Side {
  readonly ws: WebSocket
  private readonly queue: Event[] = []
  private waiter: ((event: Event) => void) | null = null
  /** Binary bytes received and sent since `peer`, as acks count them. */
  received = 0
  sent = 0
  /** The last ack from the other side. */
  acked = 0
  /** Bytes of untagged binary received. */
  bulk = 0
  private lastAck = 0
  /** Called when an ack comes. */
  onAck: (() => void) | null = null
  /** Binary messages that start with this byte are handled here instead of queued. */
  onTagged: ((data: Uint8Array<ArrayBuffer>, at: number) => void) | null = null

  constructor(url: string, token: string) {
    this.ws = new WebSocket(url, { headers: { authorization: `Bearer ${token}` } } as unknown as string[])
    this.ws.binaryType = 'arraybuffer'
    this.ws.onmessage = (message) => {
      const at = performance.now()
      if (typeof message.data === 'string') {
        const parsed = JSON.parse(message.data)
        if (parsed.t !== 'ack') return this.push({ kind: 'text', text: message.data })
        this.acked = parsed.n
        return this.onAck?.()
      }
      const data = new Uint8Array(message.data as ArrayBuffer)
      this.received += data.length
      if (this.received - this.lastAck >= ACK_EVERY) {
        this.lastAck = this.received
        this.ws.send(JSON.stringify({ t: 'ack', n: this.received }))
      }
      if (this.onTagged && data[0] === TAG) return this.onTagged(data, at)
      this.bulk += data.length
      this.push({ kind: 'binary', data, at })
    }
    this.ws.onclose = (event) => this.push({ kind: 'close', code: event.code })
  }

  send(data: Uint8Array<ArrayBuffer>) {
    this.sent += data.length
    this.ws.send(data)
  }

  private push(event: Event) {
    const waiter = this.waiter
    this.waiter = null
    if (waiter) waiter(event)
    else this.queue.push(event)
  }

  next(timeoutMs = 30_000): Promise<Event> {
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

  async binary(): Promise<{ data: Uint8Array<ArrayBuffer>; at: number }> {
    for (;;) {
      const event = await this.next()
      if (event.kind === 'binary') return event
      if (event.kind === 'close') throw new Error(`closed ${event.code}`)
    }
  }

  async text(t: string): Promise<Record<string, unknown>> {
    const event = await this.next()
    if (event.kind !== 'text' || JSON.parse(event.text).t !== t) throw new Error(`expected ${t}, got ${JSON.stringify(event)}`)
    return JSON.parse(event.text)
  }
}

/** First byte of the round trips sent during a transfer. */
const TAG = 0xee

const median = (xs: number[]) => {
  const s = [...xs].sort((a, b) => a - b)
  return s[Math.floor((s.length - 1) / 2)]!
}
const percentile = (xs: number[], p: number) => {
  const s = [...xs].sort((a, b) => a - b)
  return s[Math.min(s.length - 1, Math.floor((p / 100) * s.length))]!
}
const stamped = (size: number, first = 0) => {
  const data = new Uint8Array(size)
  data[0] = first
  new DataView(data.buffer).setFloat64(8, performance.now())
  return data
}
const stampOf = (data: Uint8Array<ArrayBuffer>) => new DataView(data.buffer, data.byteOffset).getFloat64(8)

async function tokenFor(): Promise<string> {
  if (process.env.RELAY_TOKEN) return process.env.RELAY_TOKEN
  const secret = process.env.RELAY_SECRET
  if (!secret) throw new Error('set RELAY_TOKEN or RELAY_SECRET')
  const keys = await keysFor(secret)
  return (await signToken(keys, await accountId(keys, 'bench'), Date.now())).token
}

const token = await tokenFor()
const wsBase = base.replace(/^http/, 'ws')
const hex = (bytes: number) => [...crypto.getRandomValues(new Uint8Array(bytes))].map((b) => b.toString(16).padStart(2, '0')).join('')

// Both devices hold their account connection for the whole run, as they do while signed in.
const phoneKey = hex(32)
const phoneAccount = new Side(`${wsBase}/v1/account?key=${phoneKey}&role=phone&platform=android&name=Bench`, token)
await phoneAccount.text('devices')
const computerAccount = new Side(`${wsBase}/v1/account?key=${hex(32)}&role=computer&platform=linux&name=Bench`, token)
await computerAccount.text('devices')
await phoneAccount.text('devices')

async function run() {
  const url = `${wsBase}/v1/connect?room=${hex(16)}`

  const t = performance.now()
  const computer = new Side(`${url}&role=computer`, token)
  const { region } = await computer.text('wait')
  const roomOpen = performance.now() - t
  computerAccount.ws.send(JSON.stringify({ t: 'call', to: phoneKey, region }))
  await phoneAccount.text('call')
  const phone = new Side(`${url}&role=phone&region=${region}`, token)
  await computer.text('peer')
  const computerPeer = performance.now() - t
  await phone.text('peer')

  const shake = performance.now()
  computer.send(new Uint8Array(32))
  await phone.binary()
  phone.send(new Uint8Array(96))
  await computer.binary()
  computer.send(new Uint8Array(64))
  await phone.binary()
  const handshake = performance.now() - shake

  const rtts: number[] = []
  for (let i = 0; i < 40; i++) {
    const sent = performance.now()
    computer.send(new Uint8Array(64))
    phone.send((await phone.binary()).data)
    await computer.binary()
    rtts.push(performance.now() - sent)
  }

  const typing: number[] = []
  for (let i = 0; i < 20; i++) {
    computer.send(stamped(100))
    await Bun.sleep(30)
  }
  for (let i = 0; i < 20; i++) {
    const { data, at } = await phone.binary()
    typing.push(at - stampOf(data))
  }

  // Transfer phone -> computer; the computer's pings go to the phone, whose answers queue behind the file.
  const total = 16 << 20
  const busy: number[] = []
  phone.onTagged = (data) => phone.send(data)
  computer.onTagged = (data, at) => busy.push(at - stampOf(data))
  const pinger = setInterval(() => computer.send(stamped(64, TAG)), 100)
  const start = performance.now()
  const bulk0 = computer.bulk
  const chunk = new Uint8Array(64 << 10)
  for (let sent = 0; sent < total; sent += chunk.length) {
    while (phone.sent - phone.acked + chunk.length > WINDOW) await new Promise<void>((resolve) => (phone.onAck = resolve))
    phone.send(chunk)
  }
  while (computer.bulk - bulk0 < total) await computer.binary()
  const seconds = (performance.now() - start) / 1000
  clearInterval(pinger)

  computer.ws.close(1000)
  phone.ws.close(1000)
  return {
    roomOpen,
    computerPeer,
    handshake,
    session: computerPeer + handshake,
    rttP50: median(rtts),
    rttMin: Math.min(...rtts),
    typingP50: median(typing),
    typingMax: Math.max(...typing),
    mibps: total / (1 << 20) / seconds,
    busyP50: median(busy),
    busyP90: percentile(busy, 90),
  }
}

console.log(`relay ${base}, where ${await (await fetch(`${base}/v1/where`)).text()}, window ${WINDOW / (1 << 20)} MiB`)
const columns = [
  ['roomOpen', 'Room open'],
  ['computerPeer', 'Dial to peer'],
  ['handshake', 'Handshake (1.5 RT)'],
  ['session', 'Session ready'],
  ['rttP50', 'Round trip p50'],
  ['rttMin', 'Round trip min'],
  ['typingP50', 'One-way p50'],
  ['typingMax', 'One-way max'],
  ['mibps', 'MiB/s'],
  ['busyP50', 'RT in transfer p50'],
  ['busyP90', 'RT in transfer p90'],
] as const
console.log(`| Run | ${columns.map(([, label]) => label).join(' | ')} |`)
console.log(`|---|${columns.map(() => '---').join('|')}|`)
const results: Awaited<ReturnType<typeof run>>[] = []
for (let i = 0; i < RUNS; i++) {
  const r = await run()
  results.push(r)
  console.log(`| ${i + 1} | ${columns.map(([key]) => r[key].toFixed(key === 'mibps' ? 2 : 0)).join(' | ')} |`)
}
console.log(`| median | ${columns.map(([key]) => median(results.map((r) => r[key])).toFixed(key === 'mibps' ? 2 : 0)).join(' | ')} |`)
process.exit(0)
