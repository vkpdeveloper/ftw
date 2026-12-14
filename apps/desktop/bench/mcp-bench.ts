// Size and speed of the MCP server's answers, with a fake phone that answers at once.
// What it measures: bytes an agent reads per call (tokens estimated at 4 characters each),
// and the computer's own time per call over HTTP. The phone's time (link round trip, settle) adds on top.
// Run: bun bench/mcp-bench.ts
import { makeAgent } from '../src/main/mcp/auth'
import { AgentServer } from '../src/main/mcp/server'
import { FakePhone } from '../test/mcpfake'

type Node = Record<string, unknown>

/** A chat screen like a messaging app's: header, 14 messages, entry, send. */
function chatScreen(): Node[] {
  const nodes: Node[] = [{ i: 0, cls: 'FrameLayout', b: [0, 0, 1080, 2400], depth: 0 }]
  nodes.push({ i: 1, cls: 'ImageButton', desc: 'Navigate up', b: [0, 90, 120, 210], click: true, depth: 2, parent: 0 })
  nodes.push({ i: 2, cls: 'TextView', text: 'Mom', id: 'conversation_contact_name', b: [140, 100, 600, 160], click: true, depth: 2, parent: 0 })
  nodes.push({ i: 3, cls: 'TextView', text: 'online', b: [140, 160, 400, 200], depth: 2, parent: 0 })
  nodes.push({ i: 4, cls: 'ImageButton', desc: 'Video call', b: [780, 90, 900, 210], click: true, depth: 2, parent: 0 })
  nodes.push({ i: 5, cls: 'ImageButton', desc: 'Voice call', b: [900, 90, 1020, 210], click: true, depth: 2, parent: 0 })
  nodes.push({ i: 6, cls: 'RecyclerView', b: [0, 220, 1080, 2140], scroll: true, depth: 2, parent: 0 })
  const lines = ['Did you eat?', 'Yes, just now', 'What did you have', 'Dal and rice', 'Nice. Call me later', 'Ok will do', 'Papa is asking about Sunday', 'Sunday works, lunch at 1?', 'Yes, come early', 'Will try', 'Bring the photos from the trip', 'Sure, I have them on my phone', 'Good night', 'Good night Ma']
  lines.forEach((text, k) => {
    nodes.push({ i: nodes.length, cls: 'TextView', text, id: 'message_text', b: [k % 2 ? 420 : 40, 260 + k * 130, k % 2 ? 1040 : 700, 360 + k * 130], long: true, depth: 4, parent: 6 })
  })
  nodes.push({ i: nodes.length, cls: 'ImageButton', desc: 'Emoji', b: [10, 2170, 120, 2290], click: true, depth: 2, parent: 0 })
  nodes.push({ i: nodes.length, cls: 'EditText', hint: 'Message', id: 'entry', b: [120, 2160, 860, 2300], edit: true, click: true, focus: true, depth: 2, parent: 0 })
  nodes.push({ i: nodes.length, cls: 'ImageButton', desc: 'Attach', b: [760, 2170, 860, 2290], click: true, depth: 2, parent: 0 })
  nodes.push({ i: nodes.length, cls: 'ImageButton', desc: 'Send', id: 'send', b: [880, 2160, 1060, 2300], click: true, depth: 2, parent: 0 })
  return nodes
}

/** A long settings list: 30 rows of title, summary and a switch. */
function listScreen(): Node[] {
  const nodes: Node[] = [{ i: 0, cls: 'FrameLayout', b: [0, 0, 1080, 2400], depth: 0 }]
  nodes.push({ i: 1, cls: 'TextView', text: 'Settings', b: [40, 100, 600, 200], depth: 2, parent: 0 })
  nodes.push({ i: 2, cls: 'RecyclerView', b: [0, 220, 1080, 2400], scroll: true, depth: 2, parent: 0 })
  for (let k = 0; k < 30; k++) {
    const row = nodes.length
    nodes.push({ i: row, cls: 'LinearLayout', b: [0, 220 + k * 72, 1080, 292 + k * 72], click: true, depth: 3, parent: 2 })
    nodes.push({ i: row + 1, cls: 'TextView', text: `Setting number ${k + 1}`, b: [40, 225 + k * 72, 800, 260 + k * 72], depth: 4, parent: row })
    nodes.push({ i: row + 2, cls: 'TextView', text: 'A short line about what it does', b: [40, 260 + k * 72, 800, 290 + k * 72], depth: 4, parent: row })
    nodes.push({ i: row + 3, cls: 'Switch', b: [900, 230 + k * 72, 1040, 282 + k * 72], check: true, checked: k % 3 === 0, click: true, depth: 4, parent: row })
  }
  return nodes
}

const phone = new FakePhone()
const claude = makeAgent('Claude Code', 1)
const server = new AgentServer({
  port: 0,
  version: 'bench',
  agents: () => [claude.agent],
  phone: () => phone,
  computerName: () => 'Mac',
  used: () => {},
  changed: () => {},
})
await server.start()
const url = `http://127.0.0.1:${server.port}/mcp`
let id = 0
async function rpc(method: string, params: unknown = {}): Promise<{ text: string; ms: number }> {
  const start = performance.now()
  const res = await fetch(url, {
    method: 'POST',
    headers: { 'content-type': 'application/json', accept: 'application/json, text/event-stream', authorization: `Bearer ${claude.token}` },
    body: JSON.stringify({ jsonrpc: '2.0', id: ++id, method, params }),
  })
  const text = await res.text()
  return { text, ms: performance.now() - start }
}
const tokens = (s: string) => Math.ceil(s.length / 4)
/** What the agent's model reads from a tool call: the content texts (images counted apart). */
function shown(body: string): string {
  const reply = JSON.parse(body)
  const content = reply.result?.content ?? []
  return content.filter((c: { type: string }) => c.type === 'text').map((c: { text: string }) => c.text).join('\n')
}

const init = await rpc('initialize', { protocolVersion: '2025-06-18', capabilities: {}, clientInfo: { name: 'bench', version: '1' } })
const instructions = JSON.parse(init.text).result.instructions as string
const list = await rpc('tools/list')
const tools = JSON.parse(list.text).result.tools as { name: string }[]
// What the model is shown of each tool: name, description and input schema (titles and hints stay in the client).
const visible = tools.map((t) => ({ name: t.name, description: (t as { description?: string }).description, input_schema: (t as { inputSchema?: unknown }).inputSchema }))
console.log(`Setup cost (read once per session): instructions ${tokens(instructions)} tokens, ${tools.length} tools ${tokens(JSON.stringify(visible))} tokens`)

const rows: string[][] = []
/** How the fake phone's screen looks after the action: unchanged, one element edited, or a new screen. */
type After = (nodes: Node[]) => Node[]
const same: After = (nodes) => nodes
async function measure(label: string, nodes: Node[], method: string, params: unknown, after: After = same, runs = 300) {
  phone.nodes = nodes
  phone.handlers['agent.act'] = (_p, fake) => {
    fake.nodes = after(nodes)
    return { done: true, how: 'node', screen: fake.screen() }
  }
  await rpc('tools/call', { name: 'read_screen', arguments: {} })
  phone.nodes = nodes
  const first = await rpc('tools/call', params as object)
  const out = shown(first.text)
  const times: number[] = []
  for (let k = 0; k < runs; k++) {
    phone.nodes = nodes
    if (method !== 'read_screen') await rpc('tools/call', { name: 'read_screen', arguments: {} })
    times.push((await rpc('tools/call', params as object)).ms)
  }
  times.sort((a, b) => a - b)
  const p50 = times[Math.floor(runs / 2)]
  const p95 = times[Math.floor(runs * 0.95)]
  rows.push([label, String(nodes.length), String(tokens(out)), p50.toFixed(2), p95.toFixed(2)])
  return out
}

const chat = chatScreen()
const settings = listScreen()
const sample = await measure('read_screen, chat', chat, 'read_screen', { name: 'read_screen', arguments: {} })
await measure('read_screen, 30-row list', settings, 'read_screen', { name: 'read_screen', arguments: {} })
const typed: After = (nodes) => nodes.map((n) => (n.cls === 'EditText' ? { ...n, text: 'On my way', hint: undefined } : n))
const scrolled: After = (nodes) => nodes.map((n) => (typeof n.text === 'string' && n.text.startsWith('Setting number') ? { ...n, text: n.text.replace(/\d+/, (d) => String(Number(d) + 30)) } : n))
await measure('tap that opens a new screen (the list)', chat, 'tap', { name: 'tap', arguments: { element: 2 } }, () => settings)
await measure('type_text, chat (field changes)', chat, 'type_text', { name: 'type_text', arguments: { text: 'On my way' } }, typed)
await measure('tap that changes nothing', chat, 'tap', { name: 'tap', arguments: { element: 19 } })
await measure('scroll, 30-row list (new rows)', settings, 'scroll', { name: 'scroll', arguments: { direction: 'down' } }, scrolled)
await measure('find "Send"', chat, 'find', { name: 'find', arguments: { text: 'Send' } })
await measure('screenshot (fake 1 KB image)', chat, 'screenshot', { name: 'screenshot', arguments: {} })

// A texting flow: open the app, tap the chat, type, send. Each step opens a new screen here (chat list, chat, typed, sent),
// as one call each (four answers) or one do_steps call (one answer).
const typedChat = typed(chat)
const flow = [
  { tool: 'open_app', app: 'WhatsApp' },
  { tool: 'tap', text: 'Mom' },
  { tool: 'type_text', text: 'On my way' },
  { tool: 'tap', text: 'Send' },
]
const sent = [...chat.slice(0, 21), { i: 21, cls: 'TextView', text: 'On my way', id: 'message_text', b: [420, 2010, 1040, 2110], long: true, depth: 4, parent: 6 }, ...chat.slice(21).map((n) => ({ ...n, i: (n.i as number) + 1 }))]
const screensAfter = [settings, chat, typedChat, sent]
async function flowTokens(batched: boolean): Promise<number> {
  phone.nodes = chat
  await rpc('tools/call', { name: 'read_screen', arguments: {} })
  let step = 0
  const next = (fake: FakePhone) => {
    fake.nodes = screensAfter[Math.min(step++, screensAfter.length - 1)]
    return fake.screen()
  }
  phone.handlers['agent.act'] = (_p, fake) => ({ done: true, how: 'node', screen: next(fake) })
  phone.handlers['agent.open'] = (_p, fake) => ({ done: true, how: 'app', screen: next(fake) })
  phone.handlers['agent.batch'] = (p, fake) => {
    const steps = p.steps as unknown[]
    step = steps.length - 1
    return { steps: steps.map(() => ({ done: true, how: 'node' })), screen: next(fake) }
  }
  if (batched) return tokens(shown((await rpc('tools/call', { name: 'do_steps', arguments: { steps: flow } })).text))
  let total = 0
  for (const { tool, ...args } of flow) total += tokens(shown((await rpc('tools/call', { name: tool, arguments: args })).text))
  return total
}
const oneByOne = await flowTokens(false)
const batched = await flowTokens(true)
rows.push(['texting flow, 4 calls (4 answers)', String(chat.length), String(oneByOne), '', ''])
rows.push(['texting flow, one do_steps call', String(chat.length), String(batched), '', ''])
delete phone.handlers['agent.open']
delete phone.handlers['agent.batch']

console.log('\n| Call | Elements | Tokens the agent reads | Computer p50 ms | p95 ms |\n|---|---|---|---|---|')
for (const r of rows) console.log(`| ${r.join(' | ')} |`)
console.log('\nread_screen on the chat screen, as the agent sees it:\n')
console.log(sample)
await server.stop()
