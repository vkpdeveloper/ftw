// Where an agent's time goes, call by call: the MCP server on this computer,
// the real phone link (Noise channel, framing, zjson) through the simulated
// networks in netsim.ts, and a phone that answers at once with real-sized
// screens and real JPEG screenshots. The phone's own time (gesture, settle,
// tree walk, screenshot encode) is NOT in these numbers: it is modelled in
// bench/settle-sim.ts and the write-up.
//
//   bun bench/mcp-speed.ts [--profiles loopback,wifi,tailscale] [--runs 60] [--shots dir-of-jpegs]
import { connect, createServer, type AddressInfo, type Server, type Socket } from 'node:net'
import { readdirSync, readFileSync } from 'node:fs'
import { join } from 'node:path'
import { initiate, respond } from '../src/core/channel'
import { SAME, ZJSON } from '../src/core/lean'
import { FINE_ACK } from '../src/core/ackwindow'
import { generateKeyPair } from '../src/core/noise'
import { Peer, type Wire } from '../src/core/peer'
import { makeAgent } from '../src/main/mcp/auth'
import { AgentServer } from '../src/main/mcp/server'
import type { PhonePort } from '../src/main/mcp/phone'
import { PROFILES, startProxy, type LinkProfile, type Proxy } from './netsim'

const args = process.argv.slice(2)
const option = (name: string, fallback: string) => {
  const i = args.indexOf(`--${name}`)
  return i >= 0 && args[i + 1] ? args[i + 1] : fallback
}
const PROFILE_NAMES = option('profiles', 'loopback,wifi,tailscale').split(',')
const RUNS = Number(option('runs', '60'))
const SHOTS = option('shots', '')
const FEATURES = [SAME, ZJSON, FINE_ACK]
const LOOPBACK: LinkProfile = { name: 'loopback', rttMs: 0, mbps: 20_000, loss: 0, bufferBytes: 8 * 1024 * 1024 }

// ---- screens shaped like real ones ------------------------------------------

type Node = Record<string, unknown>
function chat(): Node[] {
  const n: Node[] = [{ i: 0, cls: 'FrameLayout', b: [0, 0, 1080, 2400], depth: 0 }]
  const add = (x: Node) => n.push({ i: n.length, ...x })
  add({ cls: 'ImageButton', desc: 'Navigate up', b: [0, 90, 120, 210], click: true, depth: 2, parent: 0 })
  add({ cls: 'TextView', text: 'Mom', id: 'conversation_contact_name', b: [140, 100, 600, 160], click: true, depth: 2, parent: 0 })
  add({ cls: 'RecyclerView', b: [0, 220, 1080, 2140], scroll: true, depth: 2, parent: 0 })
  for (let k = 0; k < 14; k++) add({ cls: 'TextView', text: `Message number ${k} with a few words in it`, id: 'message_text', b: [40, 260 + k * 130, 700, 360 + k * 130], long: true, depth: 4, parent: 3 })
  add({ cls: 'EditText', hint: 'Message', id: 'entry', b: [120, 2160, 860, 2300], edit: true, click: true, focus: true, depth: 2, parent: 0 })
  add({ cls: 'ImageButton', desc: 'Send', id: 'send', b: [880, 2160, 1060, 2300], click: true, depth: 2, parent: 0 })
  return n
}
function list(rows: number, perRow = 4): Node[] {
  const n: Node[] = [{ i: 0, cls: 'FrameLayout', b: [0, 0, 1080, 2400], depth: 0 }, { i: 1, cls: 'RecyclerView', b: [0, 220, 1080, 2400], scroll: true, depth: 2, parent: 0 }]
  for (let k = 0; k < rows; k++) {
    const row = n.length
    n.push({ i: row, cls: 'LinearLayout', b: [0, 220 + k * 72, 1080, 292 + k * 72], click: true, depth: 3, parent: 1 })
    n.push({ i: row + 1, cls: 'TextView', text: `Row title ${k + 1}`, b: [40, 225 + k * 72, 800, 260 + k * 72], depth: 4, parent: row })
    if (perRow > 2) n.push({ i: row + 2, cls: 'TextView', text: 'A short line about what it does', b: [40, 260 + k * 72, 800, 290 + k * 72], depth: 4, parent: row })
    if (perRow > 3) n.push({ i: row + 3, cls: 'Switch', b: [900, 230 + k * 72, 1040, 282 + k * 72], check: true, checked: k % 3 === 0, click: true, depth: 4, parent: row })
  }
  return n
}
const SCREENS: Record<string, Node[]> = { chat: chat(), list30: list(30), feed80: list(80) }
function screenOf(nodes: Node[], snap: number) {
  return { pkg: 'com.example', app: 'Example', w: 1080, h: 2400, rotation: 0, keyboard: false, nodes, snap }
}

function loadShots(): Buffer[] {
  if (SHOTS) {
    try {
      const files = readdirSync(SHOTS).filter((f) => f.endsWith('.jpg'))
      if (files.length) return files.map((f) => readFileSync(join(SHOTS, f)))
    } catch {}
  }
  // ~28 KB of incompressible bytes: a 1024 px UI screenshot at quality 70.
  return [Buffer.from(Array.from({ length: 28_000 }, (_, i) => (i * 2654435761) >>> 24))]
}
const SHOT_FILES = loadShots()

// ---- the phone side ------------------------------------------------------------

/** What the phone shows now and returns after the next action. */
const phoneState = { now: SCREENS.chat, next: SCREENS.chat, snap: 0, shot: 0, sessionUp: false }

function answer(peer: Peer, m: Wire) {
  if (typeof m.id !== 'number') return
  const reply = (data: object) => peer.replyTo(m, data)
  switch (m.t) {
    case 'agent.start':
      phoneState.sessionUp = true
      return reply({ w: 1080, h: 2400, sdk: 35, typing: true, screenshot: true })
    case 'agent.end':
      return reply({})
    case 'agent.screen':
      return reply(screenOf(phoneState.now, ++phoneState.snap))
    case 'agent.act':
    case 'agent.open':
      phoneState.now = phoneState.next
      return reply({ done: true, how: 'node', screen: screenOf(phoneState.now, ++phoneState.snap) })
    case 'agent.batch': {
      phoneState.now = phoneState.next
      const steps = Array.isArray(m.steps) ? m.steps : []
      return reply({ steps: steps.map(() => ({ done: true, how: 'node' })), screen: screenOf(phoneState.now, ++phoneState.snap) })
    }
    case 'agent.screenshot': {
      const jpg = SHOT_FILES[phoneState.shot++ % SHOT_FILES.length]
      return reply({ mime: 'image/jpeg', data: jpg.toString('base64'), w: 461, h: 1024, sw: 1080, sh: 2400 })
    }
    case 'apps.list':
      return reply({ apps: [{ pkg: 'com.example', label: 'Example' }, { pkg: 'com.whatsapp', label: 'WhatsApp' }] })
    default:
      return peer.replyError(m.id, 'unsupported', m.t)
  }
}

const DESKTOP_KEY = generateKeyPair()
const PHONE_KEY = generateKeyPair()

async function pair(profile: LinkProfile): Promise<{ desktop: Peer; proxy: Proxy; close(): Promise<void> }> {
  let resolvePhone: (p: Peer) => void = () => {}
  const phoneReady = new Promise<Peer>((r) => (resolvePhone = r))
  const server: Server = createServer(async (socket) => {
    socket.setNoDelay(true)
    const { channel } = await respond(socket, PHONE_KEY, Buffer.from(JSON.stringify({ name: 'Bench phone', platform: 'android' })))
    const peer = new Peer(channel, 'phone')
    peer.onMessage = (m) => answer(peer, m)
    peer.send({ t: 'hello', features: ['agent', 'apps', ...FEATURES] })
    resolvePhone(peer)
  })
  await new Promise<void>((r) => server.listen(0, '127.0.0.1', r))
  const proxy = await startProxy((server.address() as AddressInfo).port, profile)
  const socket: Socket = await new Promise((resolve, reject) => {
    const s = connect(proxy.port, '127.0.0.1', () => resolve(s))
    s.setNoDelay(true)
    s.once('error', reject)
  })
  const { channel } = await initiate(socket, DESKTOP_KEY, () => Buffer.from(JSON.stringify({ name: 'Bench computer', platform: 'mac', mode: 'connect' })))
  const desktop = new Peer(channel, 'desktop')
  const hello = new Promise<void>((r) => (desktop.onMessage = (m) => m.t === 'hello' && r()))
  desktop.send({ t: 'hello', features: FEATURES })
  const [phone] = await Promise.all([phoneReady, hello])
  return {
    desktop,
    proxy,
    close: async () => {
      desktop.close()
      phone.close()
      await proxy.close()
      server.close()
    },
  }
}

// ---- measuring ------------------------------------------------------------------

const pct = (v: number[], p: number) => [...v].sort((a, b) => a - b)[Math.min(v.length - 1, Math.floor((p / 100) * v.length))]
const r1 = (n: number) => Math.round(n * 10) / 10

async function run(profile: LinkProfile) {
  const link = await pair(profile)
  const session = {}
  const port: PhonePort = {
    session,
    name: 'Bench phone',
    connected: true,
    features: ['agent', 'apps'],
    request: async (t, params, timeoutMs) => {
      const { t: _t, re: _re, ...data } = await link.desktop.request(t, params, { timeoutMs })
      return data
    },
    send: (t, fields) => link.desktop.send({ ...fields, t }),
  }
  const agent = makeAgent('Bench', 1)
  const server = new AgentServer({ port: 0, version: 'bench', agents: () => [agent.agent], phone: () => port, computerName: () => 'Mac' })
  await server.start()
  const url = `http://127.0.0.1:${server.port}/mcp`
  let id = 0
  const call = async (name: string, a: object = {}) => {
    const body = JSON.stringify({ jsonrpc: '2.0', id: ++id, method: 'tools/call', params: { name, arguments: a } })
    const start = performance.now()
    const res = await fetch(url, { method: 'POST', headers: { 'content-type': 'application/json', authorization: `Bearer ${agent.token}` }, body })
    const text = await res.text()
    return { ms: performance.now() - start, text }
  }
  await call('read_screen')
  const rows: (string | number)[][] = []
  const measure = async (label: string, before: () => void, name: string, a: object) => {
    const times: number[] = []
    let bytes = 0
    for (let k = 0; k < RUNS; k++) {
      before()
      if (name !== 'read_screen' && name !== 'screenshot') await call('read_screen')
      const b0 = link.proxy.bytes()
      times.push((await call(name, a)).ms)
      const b1 = link.proxy.bytes()
      bytes += b1.up - b0.up + (b1.down - b0.down)
    }
    rows.push([label, r1(pct(times, 50)), r1(pct(times, 95)), Math.round(bytes / RUNS)])
  }
  const set = (now: Node[], next: Node[] = now) => () => {
    phoneState.now = now
    phoneState.next = next
  }
  await measure('read_screen, chat (16 lines)', set(SCREENS.chat), 'read_screen', {})
  await measure('read_screen, 30-row list (122)', set(SCREENS.list30), 'read_screen', {})
  await measure('read_screen, 80-row list (322)', set(SCREENS.feed80), 'read_screen', {})
  await measure('tap, opens the 30-row list', set(SCREENS.chat, SCREENS.list30), 'tap', { element: 2 })
  await measure('tap, nothing changes', set(SCREENS.chat), 'tap', { element: 2 })
  await measure('type_text', set(SCREENS.chat), 'type_text', { text: 'On my way' })
  await measure('screenshot 1024 (real JPEGs)', set(SCREENS.chat), 'screenshot', { max_size: 1024 })
  // A texting flow (open the app, tap the chat, type, send) as four calls, then as one do_steps call.
  const flow = [
    { tool: 'open_app', app: 'WhatsApp' },
    { tool: 'tap', text: 'Mom' },
    { tool: 'type_text', text: 'On my way' },
    { tool: 'tap', text: 'Send' },
  ]
  await call('open_app', { app: 'WhatsApp' })
  const flowRun = async (label: string, go: () => Promise<unknown>) => {
    const times: number[] = []
    let bytes = 0
    for (let k = 0; k < RUNS; k++) {
      set(SCREENS.chat)()
      await call('read_screen')
      const b0 = link.proxy.bytes()
      const s0 = performance.now()
      await go()
      times.push(performance.now() - s0)
      const b1 = link.proxy.bytes()
      bytes += b1.up - b0.up + (b1.down - b0.down)
    }
    rows.push([label, r1(pct(times, 50)), r1(pct(times, 95)), Math.round(bytes / RUNS)])
  }
  await flowRun('texting flow, 4 calls', async () => {
    for (const { tool, ...a } of flow) await call(tool, a)
  })
  await flowRun('texting flow, 1 do_steps call', () => call('do_steps', { steps: flow }))
  // A link round trip with nothing in it: what every phone request costs at least.
  const rtts: number[] = []
  for (let k = 0; k < RUNS; k++) {
    const s = performance.now()
    await link.desktop.request('agent.end', {}, { timeoutMs: 5000 })
    rtts.push(performance.now() - s)
  }
  await server.stop()
  await link.close()
  return { rows, rtt: r1(pct(rtts, 50)) }
}

for (const name of PROFILE_NAMES) {
  const profile = name === 'loopback' ? LOOPBACK : PROFILES[name]
  if (!profile) continue
  const { rows, rtt } = await run(profile)
  console.log(`\n## ${name}: empty request round trip p50 ${rtt} ms\n`)
  console.log('| Call | p50 ms | p95 ms | Bytes on the link |\n|---|---|---|---|')
  for (const r of rows) console.log(`| ${r.join(' | ')} |`)
}
process.exit(0)
