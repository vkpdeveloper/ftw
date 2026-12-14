import { afterAll, beforeAll, describe, expect, test } from 'bun:test'
import { request as httpRequest } from 'node:http'
import type { AgentToken } from '../src/shared/bridge'
import { makeAgent } from '../src/main/mcp/auth'
import { AGENT_IDLE_MS, AgentServer, MAX_BODY } from '../src/main/mcp/server'
import { FakePhone } from './mcpfake'

// The real server on 127.0.0.1 with a free port, a fake phone behind it, called over HTTP.

const phone = new FakePhone()
const claude = makeAgent('Claude Code', 1)
const codex = makeAgent('Codex', 2)
let agents: AgentToken[] = [claude.agent, codex.agent]
const used: { id: string; at: number }[] = []
let changes = 0
const server = new AgentServer({
  port: 0,
  version: '9.9.9',
  agents: () => agents,
  phone: () => phone,
  computerName: () => 'Studio Mac',
  used: (id, at) => used.push({ id, at }),
  changed: () => changes++,
})
let url = ''

beforeAll(async () => {
  await server.start()
  url = `http://127.0.0.1:${server.port}/mcp`
})
afterAll(async () => {
  await server.stop()
})

const rpc = (body: unknown, token = claude.token, headers: Record<string, string> = {}) =>
  fetch(url, {
    method: 'POST',
    headers: { 'content-type': 'application/json', accept: 'application/json, text/event-stream', authorization: `Bearer ${token}`, ...headers },
    body: typeof body === 'string' ? body : JSON.stringify(body),
  })

/** A request with a Host header of our choosing, which fetch won't send. */
function rawPost(host: string, body: string): Promise<number> {
  return new Promise((resolve, reject) => {
    const req = httpRequest({ host: '127.0.0.1', port: server.port, path: '/mcp', method: 'POST', headers: { host, 'content-type': 'application/json', authorization: `Bearer ${claude.token}` } }, (res) => {
      res.resume()
      resolve(res.statusCode ?? 0)
    })
    req.on('error', reject)
    req.end(body)
  })
}

const call = async (name: string, args: unknown = {}, token = claude.token) => {
  const res = await rpc({ jsonrpc: '2.0', id: 1, method: 'tools/call', params: { name, arguments: args } }, token)
  expect(res.status).toBe(200)
  return ((await res.json()) as { result: { content: { type: string; text?: string; data?: string }[]; isError?: boolean } }).result
}

describe('MCP server over HTTP', () => {
  test('it listens on 127.0.0.1 and says so', () => {
    expect(server.listening).toBe(true)
    expect(server.port).toBeGreaterThan(0)
    expect(server.error).toBeNull()
    expect(changes).toBeGreaterThan(0)
  })

  test('initialize, initialized, tools/list', async () => {
    const init = await rpc({ jsonrpc: '2.0', id: 0, method: 'initialize', params: { protocolVersion: '2025-11-25', capabilities: {}, clientInfo: { name: 'test', version: '1' } } })
    expect(init.status).toBe(200)
    expect(init.headers.get('content-type')).toBe('application/json')
    const body = (await init.json()) as { result: { protocolVersion: string; serverInfo: { name: string; version: string }; instructions: string } }
    expect(body.result.protocolVersion).toBe('2025-11-25')
    expect(body.result.serverInfo).toMatchObject({ name: 'calmos', version: '9.9.9' })
    expect(body.result.instructions).toContain('read_screen')
    const note = await rpc({ jsonrpc: '2.0', method: 'notifications/initialized' })
    expect(note.status).toBe(202)
    expect(await note.text()).toBe('')
    const list = await rpc({ jsonrpc: '2.0', id: 2, method: 'tools/list' })
    const tools = ((await list.json()) as { result: { tools: { name: string }[] } }).result.tools
    expect(tools.map((t) => t.name)).toContain('read_screen')
  })

  test('the screen loop end to end', async () => {
    const screen = await call('read_screen')
    expect(screen.isError).toBeUndefined()
    expect(screen.content[0].text).toContain('[5] ImageButton desc="Send" click')
    const tapped = await call('tap', { element: 5 })
    expect(tapped.content[0].text).toStartWith('Tapped [5] ImageButton "Send".')
    const act = phone.last('agent.act')!
    expect(act.params).toMatchObject({ agent: 'Claude Code', action: 'tap', i: 5, settle: true })
    const shot = await call('screenshot', { max_size: 640 })
    expect(shot.content[0] as unknown).toEqual({ type: 'image', data: 'SlBFRw==', mimeType: 'image/jpeg' })
  })

  test('each agent has its own name, session and element numbers', async () => {
    phone.calls = []
    await call('read_screen', {}, codex.token)
    expect(phone.calls.map((c) => [c.t, c.params.agent])).toEqual([
      ['agent.start', 'Codex'],
      ['agent.screen', 'Codex'],
    ])
    const tapped = await call('tap', { element: 1 }, codex.token)
    expect(tapped.isError).toBeUndefined()
    expect(phone.last('agent.act')!.params.snap).toBe(phone.snap - 1)
  })

  test('a phone refusal is a tool result with isError', async () => {
    const result = await call('send_text', { to: '+1555', body: 'card 4111 1111 1111 1111' })
    expect(result.isError).toBe(true)
    expect(result.content[0].text).toStartWith('This step is for the person to do on the phone')
  })

  test('batches over HTTP', async () => {
    const res = await rpc([
      { jsonrpc: '2.0', id: 'a', method: 'ping' },
      { jsonrpc: '2.0', id: 'b', method: 'tools/call', params: { name: 'find', arguments: { text: 'mom' } } },
    ])
    const body = (await res.json()) as { id: string; result: { content: { text: string }[] } }[]
    expect(body.map((r) => r.id)).toEqual(['a', 'b'])
    expect(body[1].result.content[0].text).toContain('[1] "Mom"')
  })

  test('no token, a wrong token or a removed agent: 401', async () => {
    const none = await fetch(url, { method: 'POST', headers: { 'content-type': 'application/json' }, body: '{}' })
    expect(none.status).toBe(401)
    expect(none.headers.get('www-authenticate')).toContain('Bearer')
    expect((await rpc({ jsonrpc: '2.0', id: 1, method: 'ping' }, 'calmos_wrong')).status).toBe(401)
    agents = [claude.agent]
    expect((await rpc({ jsonrpc: '2.0', id: 1, method: 'ping' }, codex.token)).status).toBe(401)
    agents = [claude.agent, codex.agent]
    expect((await rpc({ jsonrpc: '2.0', id: 1, method: 'ping' }, codex.token)).status).toBe(200)
  })

  test('web pages and other host names are turned away', async () => {
    expect((await rpc({ jsonrpc: '2.0', id: 1, method: 'ping' }, claude.token, { origin: 'https://evil.example' })).status).toBe(403)
    expect((await rpc({ jsonrpc: '2.0', id: 1, method: 'ping' }, claude.token, { origin: 'null' })).status).toBe(403)
    const ping = JSON.stringify({ jsonrpc: '2.0', id: 1, method: 'ping' })
    expect(await rawPost(`evil.example:${server.port}`, ping)).toBe(403)
    expect(await rawPost(`localhost:${server.port}`, ping)).toBe(200)
    expect(await rawPost(`127.0.0.1:${server.port}`, ping)).toBe(200)
  })

  test('GET, other paths, other content types and big bodies', async () => {
    const get = await fetch(url, { headers: { authorization: `Bearer ${claude.token}` } })
    expect(get.status).toBe(405)
    expect(get.headers.get('allow')).toBe('POST')
    expect((await fetch(url, { method: 'DELETE' })).status).toBe(405)
    expect((await fetch(url.replace('/mcp', '/other'), { method: 'POST' })).status).toBe(404)
    expect((await fetch(url.replace('/mcp', '/.well-known/oauth-protected-resource'))).status).toBe(404)
    expect((await rpc('x', claude.token, { 'content-type': 'text/plain' })).status).toBe(415)
    const big = await rpc(JSON.stringify({ jsonrpc: '2.0', id: 1, method: 'ping', params: { pad: 'x'.repeat(MAX_BODY) } }))
    expect(big.status).toBe(413)
    const bad = await rpc('{not json')
    expect(bad.status).toBe(400)
    expect(((await bad.json()) as { error: { code: number } }).error.code).toBe(-32700)
  })

  test('last used is reported at most once a minute per agent', () => {
    const ids = used.map((u) => u.id)
    expect(ids.filter((id) => id === claude.agent.id).length).toBe(1)
    expect(ids.filter((id) => id === codex.agent.id).length).toBe(1)
  })

  test('forgetting an agent ends its session on the phone', async () => {
    phone.calls = []
    await server.forget(codex.agent.id)
    expect(phone.calls.map((c) => [c.t, c.params.agent])).toEqual([['agent.end', 'Codex']])
  })
})

describe('starting and stopping', () => {
  test('a taken port is reported, not thrown', async () => {
    const other = new AgentServer({ port: server.port, version: '1', agents: () => [], phone: () => null, computerName: () => 'Mac' })
    await other.start()
    expect(other.listening).toBe(false)
    expect(other.error).toContain(`Port ${server.port} is taken`)
  })

  test('stop ends every session and closes the port', async () => {
    const own = new FakePhone()
    const one = makeAgent('Claude Code', 1)
    const s = new AgentServer({ port: 0, version: '1', agents: () => [one.agent], phone: () => own, computerName: () => 'Mac' })
    await s.start()
    const port = s.port
    const res = await fetch(`http://127.0.0.1:${port}/mcp`, {
      method: 'POST',
      headers: { 'content-type': 'application/json', authorization: `Bearer ${one.token}` },
      body: JSON.stringify({ jsonrpc: '2.0', id: 1, method: 'tools/call', params: { name: 'read_screen' } }),
    })
    expect(res.status).toBe(200)
    await s.stop()
    expect(s.listening).toBe(false)
    expect(own.types(true).at(-1)).toBe('agent.end')
    await expect(fetch(`http://127.0.0.1:${port}/mcp`, { method: 'POST' })).rejects.toThrow()
  })
})

describe('an idle agent', () => {
  const post = (port: number, token: string, name: string, id = 1) =>
    fetch(`http://127.0.0.1:${port}/mcp`, {
      method: 'POST',
      headers: { 'content-type': 'application/json', authorization: `Bearer ${token}` },
      body: JSON.stringify({ jsonrpc: '2.0', id, method: 'tools/call', params: { name } }),
    })
  const sleep = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms))

  test('the agent is idle after a minute by default', () => {
    expect(AGENT_IDLE_MS).toBe(60_000)
  })

  test('its session on the phone ends once it makes no calls for a while, and its next call starts one', async () => {
    const own = new FakePhone()
    const one = makeAgent('Claude Code', 1)
    const s = new AgentServer({ port: 0, version: '1', agents: () => [one.agent], phone: () => own, computerName: () => 'Mac', idleMs: 40 })
    await s.start()
    try {
      expect((await post(s.port, one.token, 'read_screen')).status).toBe(200)
      expect(own.types(true)).toEqual(['agent.start', 'agent.screen'])
      await sleep(120)
      expect(own.types(true)).toEqual(['agent.start', 'agent.screen', 'agent.end'])
      expect(own.last('agent.end')?.params.agent).toBe('Claude Code')
      expect(own.sessionUp).toBe(false)
      expect((await post(s.port, one.token, 'read_screen', 2)).status).toBe(200)
      expect(own.types(true).slice(3)).toEqual(['agent.start', 'agent.screen'])
    } finally {
      await s.stop()
    }
  })

  test('a call still under way keeps the session, and the wait starts again after it', async () => {
    const own = new FakePhone()
    const one = makeAgent('Claude Code', 1)
    let release = () => {}
    own.handlers['agent.screenshot'] = () => new Promise((resolve) => (release = () => resolve({ mime: 'image/jpeg', data: 'SlBFRw==', w: 576, h: 1280 })))
    const s = new AgentServer({ port: 0, version: '1', agents: () => [one.agent], phone: () => own, computerName: () => 'Mac', idleMs: 40 })
    await s.start()
    try {
      expect((await post(s.port, one.token, 'read_screen')).status).toBe(200)
      const slow = post(s.port, one.token, 'screenshot', 2)
      await sleep(120)
      expect(own.types(true)).not.toContain('agent.end')
      release()
      expect((await slow).status).toBe(200)
      await sleep(10)
      expect(own.types(true)).not.toContain('agent.end')
      await sleep(120)
      expect(own.types(true).at(-1)).toBe('agent.end')
    } finally {
      await s.stop()
    }
  })
})

test('a quick on, off and on opens the port once', async () => {
  const s = new AgentServer({ port: 0, version: '1', agents: () => [], phone: () => null, computerName: () => 'Mac' })
  await Promise.all([s.start(), s.start()])
  expect(s.listening).toBe(true)
  expect(s.error).toBeNull()
  const stopping = s.stop()
  await stopping
  await s.start()
  expect(s.listening).toBe(true)
  await s.stop()
  expect(s.listening).toBe(false)
})
