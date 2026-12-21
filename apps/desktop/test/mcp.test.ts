import { describe, expect, test } from 'bun:test'
import type { AgentToken } from '../src/shared/bridge'
import { agentForToken, bearerToken, cleanAgentName, cleanAgents, hashToken, hostAllowed, makeAgent, newToken, TOKEN_PREFIX } from '../src/main/mcp/auth'
import { checkArgs, type ObjectSchema } from '../src/main/mcp/schema'
import { findNodes, nodeLine, parseScreen, renderChanges, renderScreen, screenLines } from '../src/main/mcp/screen'
import { isKind, knownPackage, parseApps, resolveApp } from '../src/main/mcp/apps'
import { BURST, explainFailure, hasCardNumber, timeoutFor } from '../src/main/mcp/phone'
import { AgentTimes } from '../src/main/mcp/timings'
import { callTool, countdownSeconds, hasTool, timerFits, MAX_APK, MAX_STEPS, missingFeature, NOTE_WAIT_MS, POINTER_MOTIONS, toolList, toolNeeds, WAIT_STEP_MAX_MS, type AgentState, type ToolDeps, type ToolResult } from '../src/main/mcp/tools'
import { mkdtempSync, readFileSync, writeFileSync } from 'node:fs'
import { FEATURES } from '../src/shared/protocol'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { DEFAULT_PROTOCOL, handleBody, handleMessage, INSTRUCTIONS, type RpcHandlers } from '../src/main/mcp/rpc'
import { FakePhone, NODES, PhoneErr } from './mcpfake'

const textOf = (result: ToolResult) => result.content.map((c) => (c.type === 'text' ? c.text : `<image ${c.mimeType}>`)).join('\n')

function setup(phone = new FakePhone()) {
  const state: AgentState = {}
  let now = Date.now()
  const deps: ToolDeps = { phone: () => phone, computerName: () => 'Studio Mac', now: () => now, sleep: async (ms) => void (now += ms) }
  const agent = { name: 'Claude Code', state }
  const call = (name: string, args: unknown = {}) => callTool(name, args, agent, deps)
  return { phone, state, deps, agent, call, tick: (ms: number) => void (now += ms) }
}

describe('auth', () => {
  test('tokens are calmos_ and 32 random bytes in base64url', () => {
    const token = newToken()
    expect(token.startsWith(TOKEN_PREFIX)).toBe(true)
    expect(Buffer.from(token.slice(TOKEN_PREFIX.length), 'base64url').length).toBe(32)
    expect(token.slice(TOKEN_PREFIX.length)).toMatch(/^[A-Za-z0-9_-]{43}$/)
    expect(newToken()).not.toBe(token)
  })

  test('only the hash is kept, and the token finds its agent', () => {
    const { agent, token } = makeAgent('Codex', 5)
    expect(agent.hash).toBe(hashToken(token))
    expect(agent.hash).toMatch(/^[0-9a-f]{64}$/)
    expect(JSON.stringify(agent)).not.toContain(token)
    const other = makeAgent('Claude Code', 6)
    const agents = [other.agent, agent]
    expect(agentForToken(agents, token)?.id).toBe(agent.id)
    expect(agentForToken(agents, other.token)?.id).toBe(other.agent.id)
    expect(agentForToken(agents, `${token}x`)).toBeNull()
    expect(agentForToken(agents, 'calmos_nope')).toBeNull()
    expect(agentForToken(agents, null)).toBeNull()
    expect(agentForToken([], token)).toBeNull()
    expect(agentForToken([{ ...agent, hash: 'short' }], token)).toBeNull()
  })

  test('the bearer header', () => {
    expect(bearerToken('Bearer calmos_abc')).toBe('calmos_abc')
    expect(bearerToken('bearer  calmos_abc ')).toBe('calmos_abc')
    expect(bearerToken('Basic abc')).toBeNull()
    expect(bearerToken(undefined)).toBeNull()
    expect(bearerToken(['Bearer calmos_x'])).toBe('calmos_x')
  })

  test('only 127.0.0.1 and localhost on the server port', () => {
    expect(hostAllowed('127.0.0.1:47813', 47813)).toBe(true)
    expect(hostAllowed('localhost:47813', 47813)).toBe(true)
    expect(hostAllowed('LOCALHOST:47813', 47813)).toBe(true)
    expect(hostAllowed('127.0.0.1', 47813)).toBe(false)
    expect(hostAllowed('evil.example:47813', 47813)).toBe(false)
    expect(hostAllowed('127.0.0.1:80', 47813)).toBe(false)
    expect(hostAllowed(undefined, 47813)).toBe(false)
  })

  test('agent names are one short printable line', () => {
    expect(cleanAgentName('  Claude\n Code ')).toBe('Claude Code')
    expect(cleanAgentName('')).toBe('Claude Code')
    expect(cleanAgentName(5)).toBe('Claude Code')
    expect([...cleanAgentName('x'.repeat(100))].length).toBe(40)
    expect(cleanAgentName('a\u202eb')).toBe('a b')
  })

  test('saved agents are checked one by one', () => {
    const good: AgentToken = { id: 'a', name: 'Codex', hash: 'a'.repeat(64), createdAt: 1, lastUsed: 2 }
    expect(cleanAgents([good, { ...good }, { id: 'b', name: 'x', hash: 'nothex', createdAt: 1 }, null, 'x'])).toEqual([good])
    expect(cleanAgents('nope')).toEqual([])
    expect(cleanAgents([{ id: 'c', hash: 'b'.repeat(64) }])).toEqual([{ id: 'c', name: 'Claude Code', hash: 'b'.repeat(64), createdAt: 0 }])
  })
})

describe('arguments', () => {
  const schema: ObjectSchema = {
    type: 'object',
    properties: {
      n: { type: 'integer', minimum: 0, maximum: 10, description: 'n' },
      x: { type: 'number', description: 'x' },
      on: { type: 'boolean', description: 'on' },
      dir: { type: 'string', enum: ['up', 'down'], description: 'dir' },
      text: { type: 'string', minLength: 1, description: 'Some text.' },
    },
    required: ['text'],
    additionalProperties: false,
  }

  test('good arguments pass, and text numbers and booleans are mended', () => {
    expect(checkArgs(schema, { text: 'a', n: '3', x: '1.5', on: 'true', dir: 'up' })).toEqual({ ok: true, args: { text: 'a', n: 3, x: 1.5, on: true, dir: 'up' } })
    expect(checkArgs(schema, { text: 'a', n: null })).toEqual({ ok: true, args: { text: 'a' } })
  })

  test('errors say what to send', () => {
    expect(checkArgs(schema, {})).toEqual({ ok: false, error: '"text" is required: Some text.' })
    expect(checkArgs(schema, { text: 'a', n: 1.5 })).toEqual({ ok: false, error: '"n" should be a whole number.' })
    expect(checkArgs(schema, { text: 'a', n: 11 })).toEqual({ ok: false, error: '"n" should be at most 10.' })
    expect(checkArgs(schema, { text: 'a', dir: 'sideways' })).toEqual({ ok: false, error: '"dir" should be one of "up", "down".' })
    expect(checkArgs(schema, { text: '' })).toEqual({ ok: false, error: '"text" should not be empty.' })
    expect(checkArgs(schema, { text: 'a', what: 1 })).toEqual({ ok: false, error: 'Unknown argument "what". This tool takes: n, x, on, dir, text.' })
    expect(checkArgs(schema, [1])).toEqual({ ok: false, error: 'Arguments must be an object.' })
    expect(checkArgs(schema, { text: 'a', on: 'yes' })).toEqual({ ok: false, error: '"on" should be true or false.' })
  })
})

describe('read_screen rendering', () => {
  const screen = parseScreen({ pkg: 'com.whatsapp', app: 'WhatsApp', w: 1080, h: 2400, keyboard: true, nodes: NODES, snap: 7 })!

  test('one line per element worth one, indented by what it sits in, with flags', () => {
    expect(renderScreen(screen)).toBe(
      [
        'App: WhatsApp (com.whatsapp) · 1080×2400 · keyboard open · 6 elements',
        '[1] "Mom"',
        '[2] RecyclerView box=0,200,1080,2100 scroll',
        ' [3] "See you at 3"',
        '[4] EditText hint="Message" click edit focused',
        '[5] ImageButton desc="Send" click',
      ].join('\n'),
    )
    expect(renderScreen(screen, true).split('\n')[1]).toBe('[0] FrameLayout')
  })

  test('a tappable row carries its plain text, and keeps what does something on its own line', () => {
    const rows = parseScreen({
      pkg: 'com.android.settings',
      app: 'Settings',
      w: 1080,
      h: 2400,
      nodes: [
        { i: 0, cls: 'RecyclerView', b: [0, 0, 1080, 2400], scroll: true, depth: 0 },
        { i: 1, cls: 'LinearLayout', b: [0, 0, 1080, 100], click: true, depth: 1, parent: 0 },
        { i: 2, cls: 'TextView', text: 'Wi-Fi', b: [0, 0, 800, 50], depth: 2, parent: 1 },
        { i: 3, cls: 'TextView', text: 'Home network', b: [0, 50, 800, 100], depth: 2, parent: 1 },
        { i: 4, cls: 'Switch', check: true, checked: true, click: true, b: [900, 0, 1080, 100], depth: 2, parent: 1 },
        { i: 5, cls: 'SeekBar', desc: 'Brightness', b: [0, 200, 1080, 260], depth: 1, parent: 0 },
        { i: 6, cls: 'ImageView', id: 'avatar', b: [0, 300, 100, 400], depth: 1, parent: 0 },
        { i: 7, cls: 'ImageButton', id: 'more', b: [980, 300, 1080, 400], click: true, depth: 1, parent: 0 },
      ],
      snap: 1,
    })!
    expect(renderScreen(rows).split('\n').slice(1)).toEqual([
      '[0] RecyclerView box=0,0,1080,2400 scroll',
      ' [1] "Wi-Fi" · "Home network" click',
      '  [4] Switch click on',
      ' [5] SeekBar desc="Brightness" box=0,200,1080,260',
      ' [7] ImageButton id=more click',
    ])
  })

  test('a row keeps a child that is selected or a slider, and a description that says more', () => {
    const row = parseScreen({
      pkg: 'p',
      app: 'A',
      w: 1080,
      h: 2400,
      nodes: [
        { i: 0, cls: 'LinearLayout', b: [0, 0, 1080, 300], click: true, depth: 0 },
        { i: 1, cls: 'TextView', text: 'Alice', desc: 'Alice, unread', b: [0, 0, 500, 50], depth: 1, parent: 0 },
        { i: 2, cls: 'TextView', text: 'Bob', desc: 'Online', b: [0, 50, 500, 100], depth: 1, parent: 0 },
        { i: 3, cls: 'TextView', text: 'Tab', sel: true, b: [0, 100, 500, 150], depth: 1, parent: 0 },
        { i: 4, cls: 'SeekBar', desc: 'Volume', b: [0, 200, 1080, 260], depth: 1, parent: 0 },
      ],
      snap: 1,
    })!
    expect(renderScreen(row).split('\n').slice(1)).toEqual([
      '[0] "Alice, unread" · "Bob" · "Online" click',
      ' [3] "Tab" selected',
      ' [4] SeekBar desc="Volume" box=0,200,1080,260',
    ])
  })

  test('a row keeps a focused or disabled child on its own line unless its own line already says so', () => {
    const nodes = (child: Record<string, unknown>, row: Record<string, unknown> = {}) => [
      { i: 0, cls: 'LinearLayout', b: [0, 0, 1080, 100], click: true, depth: 0, ...row },
      { i: 1, cls: 'TextView', text: 'Mobile data', b: [0, 0, 800, 50], depth: 1, parent: 0, ...child },
      { i: 2, cls: 'TextView', text: 'Off', b: [0, 50, 800, 100], depth: 1, parent: 0 },
    ]
    const lines = (child: Record<string, unknown>, row?: Record<string, unknown>) =>
      [...screenLines(parseScreen({ pkg: 'p', app: 'A', w: 1080, h: 2400, nodes: nodes(child, row), snap: 1 })!).values()]
    expect(lines({})).toEqual(['[0] "Mobile data" · "Off" click'])
    expect(lines({ dis: true })).toEqual(['[0] "Off" click', '[1] "Mobile data" disabled'])
    expect(lines({ focus: true })).toEqual(['[0] "Off" click', '[1] "Mobile data" focused'])
    expect(lines({ dis: true }, { dis: true })).toEqual(['[0] "Mobile data" · "Off" click disabled'])
    expect(lines({ focus: true }, { focus: true })).toEqual(['[0] "Mobile data" · "Off" click focused'])
  })

  test('a merged child turning disabled or focused shows in the changes', () => {
    const screen = (child: Record<string, unknown>) =>
      parseScreen({
        pkg: 'p',
        app: 'A',
        w: 1080,
        h: 2400,
        nodes: [
          { i: 0, cls: 'RecyclerView', b: [0, 0, 1080, 2400], scroll: true, depth: 0 },
          ...Array.from({ length: 4 }, (_, k) => [
            { i: 1 + k * 3, cls: 'LinearLayout', b: [0, k * 100, 1080, k * 100 + 100], click: true, depth: 1, parent: 0 },
            { i: 2 + k * 3, cls: 'TextView', text: `Setting ${k}`, b: [0, k * 100, 800, k * 100 + 50], depth: 2, parent: 1 + k * 3, ...(k === 1 ? child : {}) },
            { i: 3 + k * 3, cls: 'TextView', text: 'On', b: [0, k * 100 + 50, 800, k * 100 + 100], depth: 2, parent: 1 + k * 3 },
          ]).flat(),
        ],
        snap: 1,
      })!
    const before = { pkg: 'p', lines: screenLines(screen({})) }
    expect(renderChanges(before, screen({}))).toContain('Nothing on screen changed.')
    for (const [state, flag] of [[{ dis: true }, 'disabled'], [{ focus: true }, 'focused']] as const) {
      const changes = renderChanges(before, screen(state))!.split('\n').slice(1)
      expect(changes).toEqual(['Changes only (2 of 13); every other element keeps its number and line:', '~ [4] "On" click', `~ [5] "Setting 1" ${flag}`])
      const back = renderChanges({ pkg: 'p', lines: screenLines(screen(state)) }, screen({}))!.split('\n').slice(1)
      expect(back).toEqual(['Changes only (2 of 13); every other element keeps its number and line:', '~ [4] "Setting 1" · "On" click', '- gone: [5]'])
    }
  })

  test('password fields never carry their text, and checkboxes say their state', () => {
    const parsed = parseScreen({ pkg: 'p', app: 'A', w: 100, h: 100, nodes: [{ i: 1, cls: 'EditText', text: 'hunter2', desc: 'pw', pw: true, edit: true, b: [0, 0, 10, 10], depth: 0 }, { i: 2, cls: 'CheckBox', text: 'Wi-Fi', check: true, checked: false, b: [0, 10, 10, 20], depth: 0 }], snap: 1 })!
    const text = renderScreen(parsed)
    expect(text).not.toContain('hunter2')
    expect(text).toContain('[1] EditText edit password')
    expect(text).toContain('[2] CheckBox "Wi-Fi" off')
  })

  test('a thin screen points to screenshots', () => {
    const thin = parseScreen({ pkg: 'com.game', app: 'Game', w: 1080, h: 2400, nodes: [{ i: 0, cls: 'SurfaceView', b: [0, 0, 1080, 2400], click: true, depth: 0 }], snap: 1 })!
    expect(renderScreen(thin)).toContain('call screenshot and tap by coordinates')
    expect(renderScreen(screen)).not.toContain('screenshot')
    expect(renderScreen({ ...thin, nodes: [] })).toContain('(nothing readable on screen)')
  })

  test('bad nodes are skipped and text is tidied', () => {
    const parsed = parseScreen({ nodes: [{ i: 1 }, { i: 'x', b: [0, 0, 1, 1] }, { i: 2, cls: 'TextView', text: '  a \n  b ', b: [0, 0, 2, 2], depth: 1 }, null], snap: 3 })!
    expect(parsed.nodes.length).toBe(1)
    expect(nodeLine(parsed.nodes[0])).toBe('[2] "a b"')
    expect(parseScreen({ nodes: 'no' })).toBeNull()
    expect(parseScreen(null)).toBeNull()
  })

  test('parent loops do not hang', () => {
    const looped = parseScreen({ w: 10, h: 10, nodes: [{ i: 1, cls: 'A', text: 'a', b: [0, 0, 1, 1], depth: 0, parent: 2 }, { i: 2, cls: 'B', text: 'b', b: [0, 0, 1, 1], depth: 0, parent: 1 }], snap: 1 })!
    expect(renderScreen(looped).split('\n').length).toBe(4)
  })

  test('find prefers exact matches, then tappable ones', () => {
    const found = findNodes(screen.nodes, 'send')
    expect(found.map((n) => n.i)).toEqual([5])
    const nodes = parseScreen({ nodes: [{ i: 1, cls: 'T', text: 'Send it later', b: [0, 0, 1, 1] }, { i: 2, cls: 'B', text: 'Send later', click: true, b: [0, 0, 1, 1] }, { i: 3, cls: 'T', text: 'send', b: [0, 0, 1, 1] }], snap: 1 })!.nodes
    expect(findNodes(nodes, 'SEND').map((n) => n.i)).toEqual([3, 2, 1])
    expect(findNodes(nodes, '  ')).toEqual([])
  })
})

describe('apps', () => {
  const apps = parseApps([
    { pkg: 'com.whatsapp', label: 'WhatsApp' },
    { pkg: 'com.android.settings', label: 'Settings' },
    { pkg: 'com.example.mail', label: 'Mail' },
    { pkg: 'com.example.mailbox', label: 'Mailbox' },
    { pkg: 'com.google.android.gm', label: 'Gmail' },
    { pkg: 'com.x.maps', label: 'Maps' },
    { pkg: 'com.y.maps', label: 'Maps Go' },
    { bad: true },
  ])

  test('package, then exact name, then start, then anywhere', () => {
    expect(apps.length).toBe(7)
    expect(resolveApp(apps, 'com.android.settings')).toEqual({ ok: true, app: { pkg: 'com.android.settings', label: 'Settings' } })
    expect(resolveApp(apps, 'settings')).toEqual({ ok: true, app: { pkg: 'com.android.settings', label: 'Settings' } })
    expect(resolveApp(apps, 'whats app')).toEqual({ ok: true, app: { pkg: 'com.whatsapp', label: 'WhatsApp' } })
    expect(resolveApp(apps, 'Mail')).toEqual({ ok: true, app: { pkg: 'com.example.mail', label: 'Mail' } })
    expect(resolveApp(apps, 'Gma')).toEqual({ ok: true, app: { pkg: 'com.google.android.gm', label: 'Gmail' } })
    expect(resolveApp(apps, 'maps')).toEqual({ ok: true, app: { pkg: 'com.x.maps', label: 'Maps' } })
  })

  test('several at one level is an error that lists them', () => {
    const result = resolveApp(apps, 'mai')
    expect(result.ok).toBe(false)
    if (!result.ok) expect(result.error).toBe('Several apps match "mai": Mail (com.example.mail), Mailbox (com.example.mailbox). Call open_app again with the package name of the one you mean.')
    const none = resolveApp(apps, 'Telegram')
    expect(none.ok).toBe(false)
    if (!none.ok) expect(none.error).toBe('No app on the phone matches "Telegram". Call list_apps to see what is installed.')
    const close = resolveApp(apps, 'Gmali')
    expect(close.ok).toBe(false)
    if (!close.ok) expect(close.error).toBe('No app on the phone matches "Gmali". Closest: Gmail (com.google.android.gm). Call list_apps to see what is installed.')
    expect(resolveApp(apps, '  ').ok).toBe(false)
  })
})

describe('tools', () => {
  test('every tool has a name, a description and a closed object schema', () => {
    const tools = toolList()
    const names = tools.map((t) => t.name)
    for (const name of ['read_screen', 'tap', 'type_text', 'scroll', 'swipe', 'press_key', 'navigate', 'open_app', 'wait', 'wait_for', 'hand_off', 'find', 'screenshot', 'phone_status', 'list_apps', 'list_notifications', 'open_notification', 'dismiss_notification', 'reply_notification', 'notification_action', 'list_text_threads', 'read_text_thread', 'send_text', 'call', 'answer_call', 'decline_call', 'call_log', 'search_contacts', 'list_files', 'search_files', 'recent_photos', 'get_photo', 'media_control', 'set_volume', 'set_dnd', 'ring_phone', 'unlock_phone', 'set_clipboard', 'open_link'])
      expect(names).toContain(name)
    expect(new Set(names).size).toBe(names.length)
    for (const tool of tools) {
      expect(tool.name).toMatch(/^[a-z_]+$/)
      expect(tool.description.length).toBeGreaterThan(20)
      expect(tool.inputSchema.type).toBe('object')
      expect(tool.inputSchema.additionalProperties).toBe(false)
      for (const key of tool.inputSchema.required ?? []) expect(Object.keys(tool.inputSchema.properties)).toContain(key)
      expect(tool.description).not.toMatch(/ — | – /)
    }
    expect(hasTool('tap')).toBe(true)
    expect(hasTool('nope')).toBe(false)
  })

  test('read_screen starts the agent session once, then reads', async () => {
    const { phone, call, state } = setup()
    const result = await call('read_screen')
    expect(result.isError).toBeUndefined()
    expect(textOf(result)).toContain('[5] ImageButton desc="Send" click')
    expect(phone.types(true)).toEqual(['agent.start', 'agent.screen'])
    expect(phone.calls[0].params).toEqual({ agent: 'Claude Code' })
    expect(phone.calls[0].timeoutMs).toBe(75_000)
    expect(phone.calls[1].params).toEqual({ agent: 'Claude Code' })
    expect(phone.calls[1].timeoutMs).toBe(15_000)
    expect(state.snap).toBe(1)
    await call('read_screen', { all: true })
    expect(phone.types(true)).toEqual(['agent.start', 'agent.screen', 'agent.screen'])
    expect(phone.last('agent.screen')?.params).toEqual({ agent: 'Claude Code', all: true })
  })

  test('agent.start names the coding agent its key was made for, so the phone shows its mark', async () => {
    const { phone, deps } = setup()
    await callTool('read_screen', {}, { name: 'Codex', state: {}, app: 'codex' }, deps)
    expect(phone.calls[0].params).toEqual({ agent: 'Codex', app: 'codex' })
    expect(phone.calls[1].params).toEqual({ agent: 'Codex' })
    const other = setup()
    await callTool('read_screen', {}, { name: 'T3 Code', state: {}, app: 'other' }, other.deps)
    expect(other.phone.calls[0].params).toEqual({ agent: 'T3 Code' })
  })

  test('read_screen with all remembers the lines it gave', async () => {
    const { phone, call, state } = setup()
    phone.nodes = [...phone.nodes, { i: 99, cls: 'FrameLayout', b: [0, 0, 10, 10], depth: 0 }]
    await call('read_screen')
    expect(state.seen?.lines.has(99)).toBe(false)
    expect(textOf(await call('read_screen', { all: true }))).toContain('[99] FrameLayout')
    expect(state.seen?.lines.has(99)).toBe(true)
  })

  test('agent.start again after a minute, and on a new connection', async () => {
    const { phone, call, tick } = setup()
    await call('read_screen')
    tick(30_000)
    await call('read_screen')
    expect(phone.types(true).filter((t) => t === 'agent.start').length).toBe(1)
    tick(31_000)
    await call('read_screen')
    expect(phone.types(true).filter((t) => t === 'agent.start').length).toBe(2)
    phone.session = {}
    await call('read_screen')
    expect(phone.types(true).filter((t) => t === 'agent.start').length).toBe(3)
  })

  test('"No agent session" starts it once more and retries', async () => {
    const { phone, call } = setup()
    await call('read_screen')
    phone.sessionUp = false
    const result = await call('read_screen')
    expect(result.isError).toBeUndefined()
    expect(phone.types(true)).toEqual(['agent.start', 'agent.screen', 'agent.screen', 'agent.start', 'agent.screen'])
  })

  test('a second "No agent session" is an error, not a loop', async () => {
    const { phone, call } = setup()
    phone.handlers['agent.screen'] = () => {
      throw new PhoneErr('failed', 'No agent session')
    }
    const result = await call('read_screen')
    expect(result.isError).toBe(true)
    expect(phone.types(true)).toEqual(['agent.start', 'agent.screen', 'agent.start', 'agent.screen'])
  })

  test('tap by element sends the snapshot and returns the settled screen', async () => {
    const { phone, call, state } = setup()
    const before = await call('tap', { element: 5 })
    expect(before.isError).toBe(true)
    expect(textOf(before)).toContain('Call read_screen first')
    await call('read_screen')
    const result = await call('tap', { element: 5 })
    expect(phone.last('agent.act')?.params).toEqual({ agent: 'Claude Code', action: 'tap', i: 5, snap: 1, settle: true })
    expect(phone.last('agent.act')?.timeoutMs).toBe(75_000)
    const text = textOf(result)
    expect(text.split('\n')[0]).toBe('Tapped [5] ImageButton "Send".')
    expect(text).toContain('App: WhatsApp (com.whatsapp)')
    expect(state.snap).toBe(2)
    const missing = await call('tap', { element: 99 })
    expect(textOf(missing)).toContain('There is no element [99]')
  })

  test('a row named only by its text says that text when tapped', async () => {
    const { phone, call } = setup()
    phone.nodes = [
      { i: 0, cls: 'LinearLayout', b: [0, 0, 1080, 100], click: true, depth: 0 },
      { i: 1, cls: 'TextView', text: 'Wi-Fi', b: [0, 0, 800, 100], depth: 1, parent: 0 },
    ]
    expect(textOf(await call('read_screen'))).toContain('[0] "Wi-Fi" click')
    expect(textOf(await call('tap', { element: 0 })).split('\n')[0]).toBe('Tapped [0] LinearLayout "Wi-Fi".')
  })

  test('tap by text or coordinates, and one target only', async () => {
    const { phone, call } = setup()
    await call('tap', { text: 'Send' })
    expect(phone.last('agent.act')?.params).toEqual({ agent: 'Claude Code', action: 'tap', text: 'Send', settle: true })
    await call('tap', { x: 100.4, y: '200', long: true, settle: false })
    expect(phone.last('agent.act')?.params).toEqual({ agent: 'Claude Code', action: 'long_press', x: 100, y: 200, settle: false })
    expect(textOf(await call('tap', { x: 1 }))).toBe('Give both x and y, or use element instead.')
    expect(textOf(await call('tap', { text: 'a', x: 1, y: 2 }))).toBe('Give one target: element, text, or x and y.')
    expect(textOf(await call('tap', {}))).toContain('Say what to tap')
    await call('read_screen')
    expect(textOf(await call('tap', { x: 5000, y: 10 }))).toContain('off the screen, which is 1080×2400')
  })

  test('screenshot coordinates are scaled to the screen', async () => {
    const { phone, call } = setup()
    expect(textOf(await call('tap', { x: 10, y: 10, coords: 'screenshot' }))).toContain('needs a screenshot first')
    const shot = await call('screenshot')
    expect(shot.content[0]).toEqual({ type: 'image', data: 'SlBFRw==', mimeType: 'image/jpeg' })
    expect(textOf(shot)).toContain('Screenshot, 576×1280 pixels, of the 1080×2400 screen.')
    expect(textOf(shot)).toContain('multiply by 1.875')
    expect(phone.last('agent.screenshot')?.params).toEqual({ agent: 'Claude Code', maxSize: 1024, quality: 70 })
    await call('tap', { x: 288, y: 640, coords: 'screenshot' })
    expect(phone.last('agent.act')?.params).toMatchObject({ x: 540, y: 1200 })
    await call('swipe', { x1: 288, y1: 1000, x2: 288, y2: 200, coords: 'screenshot', duration_ms: 500 })
    expect(phone.last('agent.act')?.params).toMatchObject({ action: 'swipe', x1: 540, y1: 1875, x2: 540, y2: 375, ms: 500 })
  })

  test('swipe with zoom pinches, round a point or the middle, on a phone that pinches', async () => {
    const { phone, call } = setup()
    phone.acts = ['pinch']
    const out = await call('swipe', { zoom: 'in', x1: 300, y1: 500 })
    expect(textOf(out)).toContain('Pinched to zoom in')
    expect(phone.last('agent.act')?.params).toMatchObject({ action: 'pinch', zoom: 'in', x: 300, y: 500 })
    await call('swipe', { zoom: 'out' })
    expect(phone.last('agent.act')?.params).toMatchObject({ action: 'pinch', zoom: 'out' })
    expect(phone.last('agent.act')?.params.x).toBeUndefined()
    // An element goes by its number and snap, for the phone to find again.
    await call('read_screen')
    const snap = phone.snap
    await call('swipe', { zoom: 'in', element: 3 })
    expect(phone.last('agent.act')?.params).toMatchObject({ action: 'pinch', zoom: 'in', i: 3, snap })
    expect(phone.last('agent.act')?.params.x).toBeUndefined()
  })

  test('swipe with zoom on a phone that does not pinch says to update', async () => {
    const { phone, call } = setup()
    expect(textOf(await call('swipe', { zoom: 'in' }))).toStartWith('Pinching needs a newer CalmOS on the phone')
    expect(phone.types()).not.toContain('agent.act')
  })

  test('screenshots refused on old phones', async () => {
    const { phone, call } = setup()
    phone.handlers['agent.start'] = (_, p) => ((p.sessionUp = true), { w: 720, h: 1280, sdk: 29, typing: false, screenshot: false })
    const result = await call('screenshot')
    expect(result.isError).toBe(true)
    expect(textOf(result)).toContain('Android 11')
    expect(phone.types()).toEqual([])
  })

  test('type_text, clearing, keys and navigation', async () => {
    const { phone, call } = setup()
    await call('read_screen')
    const typed = await call('type_text', { text: 'On my way', element: 4, submit: true })
    expect(phone.last('agent.act')?.params).toEqual({ agent: 'Claude Code', action: 'type', i: 4, snap: 1, text: 'On my way', replace: true, submit: true, settle: true })
    expect(textOf(typed).split('\n')[0]).toBe('Typed "On my way" into [4] EditText "Message" and pressed Enter.')
    await call('type_text', { text: '!', replace: false })
    expect(phone.last('agent.act')?.params).toEqual({ agent: 'Claude Code', action: 'type', text: '!', replace: false, submit: false, settle: true })
    await call('type_text', { text: '' })
    expect(phone.last('agent.act')?.params).toEqual({ agent: 'Claude Code', action: 'clear', settle: true })
    await call('press_key', { key: 'enter' })
    expect(phone.last('agent.act')?.params).toEqual({ agent: 'Claude Code', action: 'key', key: 'enter', settle: true })
    expect((await call('press_key', { key: 'paste' })).isError).toBe(true)
    const back = await call('navigate', { action: 'quick_settings' })
    expect(phone.last('agent.act')?.params).toEqual({ agent: 'Claude Code', action: 'nav', nav: 'quick_settings', settle: true })
    expect(textOf(back).split('\n')[0]).toBe('Pressed quick settings.')
  })

  test('scroll says when nothing changed', async () => {
    const { phone, call } = setup()
    await call('read_screen')
    const first = await call('scroll', { direction: 'down' })
    expect(phone.last('agent.act')?.params).toEqual({ agent: 'Claude Code', action: 'scroll', direction: 'down', amount: 'page', settle: true })
    expect(textOf(first)).toContain('Nothing changed')
    phone.nodes = [...NODES, { i: 6, cls: 'TextView', text: 'Older', b: [0, 400, 100, 500], depth: 4, parent: 2 }]
    const second = await call('scroll', { direction: 'up', element: 3, amount: 'half' })
    expect(textOf(second).split('\n')[0]).toBe('Scrolled up in [3] TextView "See you at 3".')
  })

  test('an action that lands in a payment app shows no screen', async () => {
    const { phone, call, state } = setup()
    await call('read_screen')
    phone.handlers['agent.act'] = () => ({ done: true, screen: null, blocked: 'Payment and banking apps are off-limits to agents' })
    const result = await call('tap', { element: 5 })
    expect(result.isError).toBeUndefined()
    expect(textOf(result)).toContain("Payment and banking apps are off-limits to agents. The screen now shows an app agents can't use.")
    expect(state.snap).toBeUndefined()
  })

  test('phone refusals come back as tool errors with what to do next', async () => {
    const { phone, call } = setup()
    phone.handlers['agent.screen'] = () => {
      throw new PhoneErr('denied', 'Payment and banking apps are off-limits to agents')
    }
    const money = await call('read_screen')
    expect(money.isError).toBe(true)
    expect(textOf(money)).toBe('Payment and banking apps are off-limits to agents. These apps stay off-limits to agents. Tell the person if the task needs one; they can do that part themselves.')
    phone.handlers['agent.act'] = () => {
      throw new PhoneErr('denied', 'Not allowed on the phone')
    }
    const denied = await call('tap', { text: 'Send' })
    expect(textOf(denied)).toStartWith('Not allowed on the phone. The person said no')
    phone.handlers['agent.start'] = () => {
      throw new PhoneErr('denied', 'Turn on Control from computers on the phone first')
    }
    phone.session = {}
    expect(textOf(await call('read_screen'))).toContain('Control from computers')
  })

  test('not connected, no agent feature, and a missing feature', async () => {
    const { phone, call, deps } = setup()
    phone.connected = false
    expect(textOf(await call('read_screen'))).toStartWith("Pixel 9 isn't connected to CalmOS on this computer.")
    expect((await callTool('read_screen', {}, { name: 'x', state: {} }, { ...deps, phone: () => null })).isError).toBe(true)
    phone.connected = true
    phone.features = ['notifications']
    expect(textOf(await call('read_screen'))).toBe(
      "Agents can't use Pixel 9 yet. On the phone, turn on Settings > Computers > Studio Mac > AI agents. If that switch isn't there, this phone's CalmOS build can't be controlled by agents: install the full build from the releases page.",
    )
    phone.features = ['agent']
    expect(textOf(await call('send_text', { to: '1', body: 'x' }))).toBe(
      "Text messages are off for this computer. On the phone, turn on Settings > Computers > Studio Mac > Text messages. If it isn't listed there, it needs the full build of CalmOS on the phone.",
    )
    expect(phone.calls).toEqual([])
    expect(missingFeature('calllog', 'Mac')).toContain('and Settings > Computers > Call history')
  })

  test('bad arguments never reach the phone', async () => {
    const { phone, call } = setup()
    const result = await call('scroll', { direction: 'sideways' })
    expect(result.isError).toBe(true)
    expect(textOf(result)).toBe('"direction" should be one of "down", "up", "left", "right".')
    expect(textOf(await call('tap', { elemnt: 3 }))).toStartWith('Unknown argument "elemnt".')
    expect(phone.calls).toEqual([])
    expect(textOf(await call('nope'))).toBe('There is no tool "nope".')
  })

  test('open_app resolves names through apps.list', async () => {
    const { phone, call } = setup()
    const result = await call('open_app', { app: 'settings' })
    expect(phone.last('agent.open')?.params).toEqual({ agent: 'Claude Code', pkg: 'com.android.settings', settle: true })
    expect(phone.last('agent.open')?.timeoutMs).toBe(75_000)
    expect(textOf(result).split('\n')[0]).toBe('Opened Settings (com.android.settings).')
    const ambiguous = await call('open_app', { app: 'mai' })
    expect(ambiguous.isError).toBe(true)
    expect(textOf(ambiguous)).toContain('Mail (com.example.mail), Mailbox (com.example.mailbox)')
    expect(phone.types().filter((t) => t === 'apps.list').length).toBeLessThanOrEqual(2)
    phone.features = phone.features.filter((f) => f !== 'apps')
    await call('open_app', { app: 'org.example.app' })
    expect(phone.last('agent.open')?.params).toMatchObject({ pkg: 'org.example.app' })
    expect(textOf(await call('open_app', { app: 'Foo' }))).toContain('Or call open_app with the app')
    await call('open_app', { app: 'Google Maps' })
    expect(phone.last('agent.open')?.params).toMatchObject({ pkg: 'com.google.android.apps.maps' })
  })

  test('wait polls until the text shows', async () => {
    const { phone, call } = setup()
    let reads = 0
    phone.handlers['agent.screen'] = (_, p) => {
      reads++
      p.nodes = reads >= 3 ? [...NODES, { i: 9, cls: 'TextView', text: 'Delivered', b: [0, 0, 10, 10], depth: 1, parent: 0 }] : NODES
      return p.screen()
    }
    const found = await call('wait', { ms: 5000, until_text: 'delivered' })
    expect(reads).toBe(3)
    // Each read waits longer than the last: 400 ms, then 800 ms.
    expect(textOf(found).split('\n')[0]).toBe('"delivered" is on screen after 1200 ms.')
    reads = -100
    const missed = await call('wait', { ms: 1000, until_text: 'delivered' })
    expect(textOf(missed).split('\n')[0]).toBe('"delivered" did not show within 1000 ms.')
    const plain = await call('wait', {})
    expect(textOf(plain).split('\n')[0]).toBe('Waited 1000 ms.')
    expect(textOf(await call('wait', { ms: 50 })).split('\n')[0]).toBe('Waited 100 ms.')
    // Seconds, and waits past the phone's 10 s, wait as long as they can rather than failing.
    expect(textOf(await call('wait', { seconds: 2 })).split('\n')[0]).toBe('Waited 2000 ms.')
    expect(textOf(await call('wait', { ms: 30000 })).split('\n')[0]).toBe('Waited 10000 ms.')
  })

  test('a view id given as text is sent as view_id when no element shows those words', async () => {
    const { phone, call } = setup()
    await call('read_screen')
    await call('tap', { text: 'entry' })
    expect(phone.last('agent.act')?.params).toMatchObject({ action: 'tap', view_id: 'entry' })
    // Words on screen still go as words.
    await call('tap', { text: 'Mom' })
    expect(phone.last('agent.act')?.params).toMatchObject({ action: 'tap', text: 'Mom' })
  })

  test('a field known only by its hint carries the hint as its words', async () => {
    const { phone, call } = setup()
    phone.acts = ['was']
    await call('read_screen')
    await call('tap', { element: 4 })
    expect(phone.last('agent.act')?.params).toMatchObject({ i: 4, was: 'Message' })
  })

  test('the keyboard opening or closing says the element numbers changed', async () => {
    const { phone, call } = setup()
    await call('read_screen')
    const open = phone.screen.bind(phone)
    phone.screen = () => ({ ...open(), keyboard: false, nodes: [NODES[0], { i: 1, cls: 'EditText', hint: 'Message', b: [0, 1500, 900, 1650], edit: true, click: true, depth: 1, parent: 0 }, { i: 2, cls: 'ImageButton', desc: 'Send', b: [900, 1500, 1080, 1650], click: true, depth: 1, parent: 0 }] })
    const lines = textOf(await call('tap', { element: 5 })).split('\n')
    expect(lines).toContain('The keyboard closed, so element numbers changed: use the ones below.')
  })

  test('wait slows down to one read every 1.5 s on a phone that cannot wait itself', async () => {
    const { phone, call } = setup()
    let reads = 0
    phone.handlers['agent.screen'] = (_, p) => (reads++, p.screen())
    await call('wait', { ms: 10000, until_text: 'never' })
    // 0, 0.4, 1.2, 2.7, 4.2, 5.7, 7.2, 8.7 s, and a last one at 10 s: nine reads in ten seconds, not 25.
    expect(reads).toBe(9)
    expect(WAIT_STEP_MAX_MS).toBe(1500)
  })

  test('wait lets a phone that can wait watch its own screen, and reads it once at the end', async () => {
    const { phone, call, tick } = setup()
    phone.features = [...phone.features, 'agentWait']
    let reads = 0
    phone.handlers['agent.screen'] = (_, p) => {
      reads++
      p.nodes = [...NODES, { i: 9, cls: 'TextView', text: 'Delivered', b: [0, 0, 10, 10], depth: 1, parent: 0 }]
      return p.screen()
    }
    phone.handlers['agent.wait'] = (p) => (tick(700), { met: true, waited: 700, what: 'on screen' })
    const found = await call('wait', { ms: 5000, until_text: 'delivered' })
    expect(textOf(found).split('\n')[0]).toBe('"delivered" is on screen after 700 ms.')
    expect(phone.last('agent.wait')?.params).toMatchObject({ until: 'text', text: 'delivered', ms: 5000 })
    expect(reads).toBe(1)
    phone.handlers['agent.wait'] = (p) => (tick(Number(p.ms)), { met: false, waited: p.ms })
    phone.handlers['agent.screen'] = (_, p) => (reads++, (p.nodes = NODES), p.screen())
    const missed = await call('wait', { ms: 1000, until_text: 'delivered' })
    expect(textOf(missed).split('\n')[0]).toBe('"delivered" did not show within 1000 ms.')
    expect(reads).toBe(2)
  })

  test('wait falls back to reading the screen when the phone does not know text waits', async () => {
    const { phone, call } = setup()
    phone.features = [...phone.features, 'agentWait']
    phone.handlers['agent.wait'] = () => {
      throw new PhoneErr('unsupported', 'Unknown wait')
    }
    let reads = 0
    phone.handlers['agent.screen'] = (_, p) => (reads++, p.screen())
    const missed = await call('wait', { ms: 1000, until_text: 'delivered' })
    expect(textOf(missed).split('\n')[0]).toBe('"delivered" did not show within 1000 ms.')
    // 0, 0.4 and a last read at 1 s, once the whole second has passed.
    expect(reads).toBe(3)
  })

  test('find lists matches with their numbers', async () => {
    const { call, state } = setup()
    expect(textOf(await call('find', { text: 'mom' }))).toBe('1 element matches "mom" in WhatsApp:\n[1] "Mom"')
    expect(state.snap).toBe(1)
    expect(textOf(await call('find', { text: 'zebra' }))).toStartWith('Nothing on screen in WhatsApp matches "zebra".')
  })

  test('in Auto, sending, calling and replying just happen', async () => {
    const { phone, call } = setup()
    const sent = await call('send_text', { to: '+15551234', body: 'Running late' })
    expect(textOf(sent)).toBe('Text sent to +15551234.')
    expect(phone.types()).toEqual(['sms.send'])
    expect(phone.last('sms.send')?.params).toEqual({ address: '+15551234', body: 'Running late' })

    phone.calls = []
    // A phone from before call.dial said whether the call started.
    expect(textOf(await call('call', { number: '+15551234' }))).toBe("Asked the phone to call +15551234. It can't say whether the call started: read the screen to check.")
    expect(phone.types()).toEqual(['call.dial'])
    expect(phone.last('call.dial')?.params).toEqual({ number: '+15551234' })
    phone.calls = []
    expect(textOf(await call('call', { number: '+15551234', sim: '1' }))).toStartWith('Asked the phone to call +15551234. CalmOS on the phone is too old to pick a SIM')
    expect(phone.last('call.dial')?.params).toEqual({ number: '+15551234', sim: '1' })
    const sims = [{ slot: 1, label: 'Jio' }, { slot: 2, label: 'Airtel' }]
    phone.handlers['call.dial'] = () => ({ sims, sim: { slot: 1, label: 'Jio' }, placed: true })
    expect(textOf(await call('call', { number: '+15551234', sim: '1' }))).toBe('Calling +15551234 from SIM 1 (Jio): the call has started.')
    phone.handlers['call.dial'] = () => ({ sims, placed: false })
    const stuck = await call('call', { number: '+15551234' })
    expect(stuck.isError).toBe(true)
    expect(textOf(stuck)).toStartWith('Asked the phone to call +15551234, but no call started within 4 s.')
    phone.handlers['call.dial'] = () => {
      throw new PhoneErr('failed', 'The phone asks which SIM to call from each time. Say which: sim 1 (Jio), sim 2 (Airtel).')
    }
    expect(textOf(await call('call', { number: '+15551234' }))).toContain('sim 1 (Jio), sim 2 (Airtel)')
    delete phone.handlers['call.dial']

    phone.calls = []
    const reply = await call('reply_notification', { key: 'k1', text: 'Calling now' })
    expect(textOf(reply)).toBe('Reply sent.')
    expect(phone.types()).toEqual(['notif.list', 'notif.reply'])
    expect(textOf(await call('reply_notification', { key: 'k2', text: 'x' }))).toContain("doesn't take a reply")

    phone.calls = []
    await call('notification_action', { key: 'k1', action_id: 'read' })
    expect(phone.types()).toEqual(['notif.list', 'notif.action'])
    expect(phone.last('notif.action')?.params).toEqual({ key: 'k1', actionId: 'read' })
    expect(textOf(await call('notification_action', { key: 'k1', action_id: 'nope' }))).toContain('no button "nope"')
  })

  test('card numbers stay with the person', async () => {
    const { phone, call } = setup()
    const refused = await call('send_text', { to: '+15551234', body: 'It is 4111-1111-1111-1111, exp 12/29' })
    expect(refused.isError).toBe(true)
    expect(textOf(refused)).toStartWith('This step is for the person to do on the phone')
    expect(textOf(refused)).toContain("Don't look for another way")
    expect(phone.types()).toEqual([])
    expect(hasCardNumber('Call me on +91 98765 43210')).toBe(false)
    expect(hasCardNumber('4111 1111 1111 1112')).toBe(false)
    expect(hasCardNumber('5555555555554444')).toBe(true)
  })

  test('a burst of sends waits for the person', async () => {
    const { phone, call } = setup()
    for (let i = 0; i < BURST; i++) await call('send_text', { to: '+15551234', body: `n${i}` })
    expect(phone.types().filter((t) => t === 'agent.ask')).toEqual([])
    phone.allow = false
    const refused = await call('send_text', { to: '+15551234', body: 'one more' })
    expect(refused.isError).toBe(true)
    expect(textOf(refused)).toStartWith('Not allowed on the phone.')
    expect(phone.last('agent.ask')?.params).toMatchObject({ action: `keep sending after ${BURST} messages in a minute` })
    phone.allow = true
    expect(textOf(await call('send_text', { to: '+15551234', body: 'ok now' }))).toBe('Text sent to +15551234.')
  })

  test('the other tools map to the link requests', async () => {
    const { phone, call } = setup()
    const notifs = textOf(await call('list_notifications'))
    expect(notifs).toContain('key=k1 · WhatsApp · 2 min ago · can reply')
    expect(notifs).toContain('buttons: read "Mark as read"')
    expect(notifs.indexOf('k1')).toBeLessThan(notifs.indexOf('k2'))
    phone.features = phone.features.filter((f) => f !== 'agentDo')
    // A key the phone doesn't list is refused, and one is Dismissed only once the list no longer has it.
    const made = await call('dismiss_notification', { key: 'made-up' })
    expect(made.isError).toBe(true)
    expect(textOf(made)).toStartWith('No notification has that key now.')
    expect(phone.sent).toEqual([])
    const listed = async () => (await new FakePhone().request('notif.list', {}, 1000)).items as Record<string, unknown>[]
    const items = await listed()
    phone.handlers['notif.list'] = (_params, p) => ({ items: items.filter((item) => !p.sent.some((m) => m.t === 'notif.dismiss' && m.fields.key === item.key && item.key !== 'k1')) })
    const kept = await call('dismiss_notification', { key: 'k1' })
    expect(textOf(kept)).toStartWith('Asked the phone to clear it, but it still shows')
    phone.sent = []
    expect(textOf(await call('dismiss_notification', { key: 'k2' }))).toBe('Dismissed.')
    delete phone.handlers['notif.list']
    await call('set_clipboard', { text: 'hello' })
    await call('open_link', { url: 'https://example.com/a' })
    expect(phone.sent).toEqual([
      { t: 'notif.dismiss', fields: { key: 'k2' } },
      { t: 'clip.set', fields: { text: 'hello' } },
      { t: 'link.open', fields: { url: 'https://example.com/a' } },
    ])
    expect(textOf(await call('open_link', { url: 'javascript:alert(1)' }))).toBe('Only http and https links can be opened.')
    expect(textOf(await call('open_link', { url: 'not a link' }))).toContain('not a link')
    await call('set_volume', { level: 7 })
    expect(phone.last('device.volume')?.params).toEqual({ level: 7 })
    await call('set_volume', { step: -1 })
    expect(phone.last('device.volume')?.params).toEqual({ step: -1 })
    expect((await call('set_volume', {})).isError).toBe(true)
    // A step that left it where it was says why: at the end of the range, or kept by the phone.
    phone.handlers['device.volume'] = () => ({ level: 160, min: 0, max: 160, was: 160 })
    expect(textOf(await call('set_volume', { step: 1 }))).toBe('Volume 160 (from 0 to 160): already at the top.')
    const held = await call('set_volume', { step: -1 })
    expect(held.isError).toBe(true)
    expect(textOf(held)).toBe('Volume 160 (from 0 to 160): the phone kept it where it was. Try a level instead.')
    phone.handlers['device.volume'] = () => ({ level: 150, min: 0, max: 160, was: 160 })
    expect(textOf(await call('set_volume', { step: -1 }))).toBe('Volume 150 (from 0 to 160).')
    expect(textOf(await call('set_volume', { level: 160 }))).toBe('Volume 150 (from 0 to 160).')
    delete phone.handlers['device.volume']
    await call('set_dnd', { on: true })
    expect(phone.last('dnd.set')?.params).toEqual({ on: true })
    await call('ring_phone', { on: false })
    expect(phone.last('find.ring')?.params).toEqual({ on: false })
    await call('media_control', { action: 'next' })
    expect(phone.last('media.control')?.params).toEqual({ action: 'next' })
    await call('search_contacts', { query: 'mom' })
    expect(phone.last('contacts.search')?.params).toEqual({ q: 'mom' })
    await call('list_text_threads', { limit: 5 })
    expect(phone.last('sms.threads')?.params).toEqual({ limit: 5 })
    await call('read_text_thread', { thread_id: '12' })
    expect(phone.last('sms.messages')?.params).toEqual({ threadId: '12', limit: 30 })
    await call('call_log')
    expect(phone.last('calllog.list')?.params).toEqual({ limit: 30 })
    await call('list_files')
    expect(phone.last('files.roots')).toBeDefined()
    await call('list_files', { path: '/storage/emulated/0' })
    expect(phone.last('files.list')?.params).toEqual({ path: '/storage/emulated/0' })
    await call('search_files', { query: 'invoice' })
    expect(phone.last('files.search')?.params).toEqual({ q: 'invoice', limit: 50 })
    await call('recent_photos')
    expect(phone.last('photos.recent')?.params).toEqual({ limit: 20 })
    await call('answer_call')
    await call('decline_call')
    await call('open_notification', { key: 'k1' })
    expect(phone.types()).toContain('call.answer')
    expect(phone.types()).toContain('call.decline')
    expect(phone.last('notif.open')?.params).toEqual({ key: 'k1' })
    expect(phone.last('notif.list')?.timeoutMs).toBe(20_000)
  })

  test('lists read well', async () => {
    const { phone, call } = setup()
    phone.handlers['sms.threads'] = () => ({ threads: [{ threadId: '7', address: '+1555', name: 'Mom', snippet: 'See you', time: Date.now(), unread: true }] })
    expect(textOf(await call('list_text_threads'))).toMatch(/^thread_id=7 · Mom \(\+1555\) · (just now|\d+ min ago) · unread\n {2}"See you"$/)
    phone.handlers['sms.messages'] = () => ({ messages: [{ id: '2', threadId: '7', address: '+1555', body: 'Later', time: 2000, out: true }, { id: '1', threadId: '7', address: '+1555', name: 'Mom', body: 'Hi', time: 1000, out: false }] })
    const thread = textOf(await call('read_text_thread', { thread_id: '7' })).split('\n')
    expect(thread[0]).toEndWith('Mom: Hi')
    expect(thread[1]).toEndWith('Me: Later')
    phone.handlers['files.list'] = () => ({ path: '/sd', entries: [{ name: 'DCIM', path: '/sd/DCIM', dir: true, size: 0, modified: 0 }, { name: 'a.pdf', path: '/sd/a.pdf', dir: false, size: 2048, modified: 0 }] })
    const files = textOf(await call('list_files', { path: '/sd' })).split('\n')
    expect(files[0]).toBe('/sd: 2 items')
    expect(files[1]).toBe('/sd/DCIM/')
    expect(files[2]).toStartWith('/sd/a.pdf · 2.0 KB · ')
    phone.handlers['photos.thumb'] = () => ({ data: 'AAAA' })
    const photo = await call('get_photo', { photo_id: '42' })
    expect(photo.content[0]).toEqual({ type: 'image', data: 'AAAA', mimeType: 'image/jpeg' })
    const apps = textOf(await call('list_apps', { query: 'mail' }))
    expect(apps).toBe('3 apps:\nGmail (com.google.android.gm)\nMail (com.example.mail)\nMailbox (com.example.mailbox)')
  })

  test('phone_status says what works and how to turn on the rest', async () => {
    const { phone, call } = setup()
    phone.features = ['agent', 'device', 'notifications']
    const text = textOf(await call('phone_status'))
    expect(text).toContain('Phone: Pixel 9, connected.')
    expect(text).toContain('Battery 81%, charging. Ringer normal. Do not disturb off.')
    expect(text).toContain('Android API 34.')
    expect(text).toContain('Screen control: on, 1080×2400; screenshots yes.')
    expect(text).toContain('need a newer CalmOS on the phone')
    expect(text).toContain('Also works: notifications, Do not disturb and ringing.')
    expect(text).toContain('- Text messages are off for this computer.')
  })
})

describe('failures', () => {
  test('timeouts by request', () => {
    expect(timeoutFor('agent.act')).toBe(75_000)
    expect(timeoutFor('agent.ask')).toBe(75_000)
    expect(timeoutFor('agent.open')).toBe(75_000)
    expect(timeoutFor('agent.start')).toBe(75_000)
    expect(timeoutFor('agent.screen')).toBe(15_000)
    expect(timeoutFor('agent.screenshot')).toBe(15_000)
    expect(timeoutFor('agent.batch')).toBe(240_000)
    expect(timeoutFor('sms.send')).toBe(20_000)
  })

  test('the phone’s words, then what to do', () => {
    expect(explainFailure({ code: 'failed', message: 'Unlock the phone first' })).toBe('Unlock the phone first. Ask the person to unlock their phone, then try again.')
    expect(explainFailure({ code: 'failed', message: 'Something odd.' })).toBe('Something odd.')
    expect(explainFailure({ code: 'denied', message: 'This step is for the person to do on the phone. App installs and removals stay with them.' })).toContain('call wait_for with until "person"')
  })
})

describe('JSON-RPC', () => {
  const calls: { name: string; args: unknown }[] = []
  const h: RpcHandlers = {
    version: '1.2.3',
    listTools: toolList,
    hasTool,
    callTool: async (name, args) => {
      calls.push({ name, args })
      if (name === 'find') throw new Error('boom')
      return { content: [{ type: 'text', text: `ran ${name}` }] }
    },
  }

  test('initialize echoes a known protocol version and teaches the loop', async () => {
    const reply = (await handleMessage({ jsonrpc: '2.0', id: 1, method: 'initialize', params: { protocolVersion: '2025-03-26', capabilities: {}, clientInfo: { name: 'x', version: '1' } } }, h)) as { result: Record<string, unknown> }
    expect(reply.result.protocolVersion).toBe('2025-03-26')
    expect(reply.result.capabilities).toEqual({ tools: { listChanged: false } })
    expect(reply.result.serverInfo).toEqual({ name: 'calmos', title: 'CalmOS', version: '1.2.3' })
    expect(reply.result.instructions).toBe(INSTRUCTIONS)
    const unknown = (await handleMessage({ jsonrpc: '2.0', id: 2, method: 'initialize', params: { protocolVersion: '1999-01-01' } }, h)) as { result: Record<string, unknown> }
    expect(unknown.result.protocolVersion).toBe(DEFAULT_PROTOCOL)
    expect(INSTRUCTIONS).toContain('Put a whole flow in it')
    expect(INSTRUCTIONS).toContain('pass fresh: true. Typing replaces old text unless replace: false.')
    expect(INSTRUCTIONS).not.toContain('clear old input')
    expect(toolList().find((t) => t.name === 'open_app')!.description).not.toContain('clear old input')
    expect(INSTRUCTIONS).toContain('Payment and banking apps are off-limits')
    expect(INSTRUCTIONS).toContain('Auto mode')
    expect(INSTRUCTIONS).not.toMatch(/ — | – /)
  })

  test('ping, tools/list and tools/call', async () => {
    expect(await handleMessage({ jsonrpc: '2.0', id: 'a', method: 'ping' }, h)).toEqual({ jsonrpc: '2.0', id: 'a', result: {} })
    const list = (await handleMessage({ jsonrpc: '2.0', id: 3, method: 'tools/list', params: {} }, h)) as { result: { tools: unknown[] } }
    expect(list.result.tools.length).toBe(toolList().length)
    expect(await handleMessage({ jsonrpc: '2.0', id: 4, method: 'tools/call', params: { name: 'tap', arguments: { element: 1 } } }, h)).toEqual({ jsonrpc: '2.0', id: 4, result: { content: [{ type: 'text', text: 'ran tap' }] } })
    expect(calls.at(-1)).toEqual({ name: 'tap', args: { element: 1 } })
  })

  test('errors are JSON-RPC errors only for the protocol itself', async () => {
    expect(await handleMessage({ jsonrpc: '2.0', id: 5, method: 'tools/call', params: { name: 'nope' } }, h)).toEqual({ jsonrpc: '2.0', id: 5, error: { code: -32602, message: 'Unknown tool: nope' } })
    expect(await handleMessage({ jsonrpc: '2.0', id: 6, method: 'tools/call', params: {} }, h)).toMatchObject({ error: { code: -32602 } })
    expect(await handleMessage({ jsonrpc: '2.0', id: 7, method: 'resources/list' }, h)).toMatchObject({ error: { code: -32601 } })
    expect(await handleMessage({ jsonrpc: '2.0', id: 8, method: 'tools/call', params: { name: 'find' } }, h)).toEqual({ jsonrpc: '2.0', id: 8, error: { code: -32603, message: 'Internal error' } })
    expect(await handleMessage({ jsonrpc: '1.0', id: 9, method: 'ping' }, h)).toMatchObject({ id: 9, error: { code: -32600 } })
    expect(await handleMessage({ jsonrpc: '2.0', id: {}, method: 'ping' }, h)).toMatchObject({ id: null, error: { code: -32600 } })
    expect(await handleMessage({ jsonrpc: '2.0', id: 10, method: 'ping', params: [1] }, h)).toMatchObject({ error: { code: -32602 } })
    expect(await handleMessage('x', h)).toMatchObject({ id: null, error: { code: -32600 } })
  })

  test('notifications and client responses get no answer', async () => {
    expect(await handleMessage({ jsonrpc: '2.0', method: 'notifications/initialized' }, h)).toBeNull()
    expect(await handleMessage({ jsonrpc: '2.0', method: 'notifications/cancelled', params: { requestId: 1 } }, h)).toBeNull()
    expect(await handleMessage({ jsonrpc: '2.0', id: 3, result: {} }, h)).toBeNull()
    expect(await handleBody(JSON.stringify({ jsonrpc: '2.0', method: 'notifications/initialized' }), h)).toEqual({ status: 202 })
  })

  test('bodies: parse errors, batches and empty batches', async () => {
    expect(await handleBody('{nope', h)).toEqual({ status: 400, body: { jsonrpc: '2.0', id: null, error: { code: -32700, message: 'Parse error' } } })
    expect(await handleBody('[]', h)).toMatchObject({ status: 400, body: { error: { code: -32600 } } })
    const batch = await handleBody(
      JSON.stringify([
        { jsonrpc: '2.0', id: 1, method: 'ping' },
        { jsonrpc: '2.0', method: 'notifications/initialized' },
        { jsonrpc: '2.0', id: 2, method: 'tools/call', params: { name: 'read_screen' } },
      ]),
      h,
    )
    expect(batch).toEqual({
      status: 200,
      body: [
        { jsonrpc: '2.0', id: 1, result: {} },
        { jsonrpc: '2.0', id: 2, result: { content: [{ type: 'text', text: 'ran read_screen' }] } },
      ],
    })
    expect(await handleBody(JSON.stringify([{ jsonrpc: '2.0', method: 'notifications/initialized' }]), h)).toEqual({ status: 202 })
  })
})

describe('changes after an action', () => {
  const screen = (nodes: Record<string, unknown>[], pkg = 'com.whatsapp') => parseScreen({ pkg, app: 'WhatsApp', w: 1080, h: 2400, keyboard: false, nodes, snap: 1 })!
  const rows = Array.from({ length: 10 }, (_, k) => ({ i: k, cls: 'TextView', text: `Row ${k}`, id: 'row', b: [0, k * 100, 1080, k * 100 + 90], depth: 1 }))

  test('ids show only on elements that say nothing else, and never when many share them', () => {
    const bare = rows.map((r) => ({ ...r, text: undefined, click: true }))
    const text = renderScreen(screen([...bare, { i: 10, cls: 'ImageButton', id: 'send', b: [0, 2000, 200, 2100], click: true, depth: 1 }, { i: 11, cls: 'Button', text: 'Call', id: 'call', b: [0, 2100, 200, 2200], click: true, depth: 1 }]))
    expect(text).not.toContain('id=row')
    expect(text).toContain('[10] ImageButton id=send click')
    expect(text).toContain('[11] Button "Call" click')
  })

  test('a few changes are listed alone, many send the whole screen', () => {
    const before = { pkg: 'com.whatsapp', lines: screenLines(screen(rows)) }
    expect(renderChanges(before, screen(rows))).toContain('Nothing on screen changed.')
    const edited = rows.map((r) => (r.i === 3 ? { ...r, text: 'Row three' } : r)).filter((r) => r.i !== 9)
    const changes = renderChanges(before, screen(edited))!
    expect(changes).toContain('Changes only (2 of 9)')
    expect(changes).toContain('~ [3] "Row three"')
    expect(changes).toContain('- gone: [9]')
    const shifted = rows.map((r) => ({ ...r, text: `Other ${r.i}` }))
    expect(renderChanges(before, screen(shifted))).toBeNull()
    expect(renderChanges(before, screen(rows, 'com.other'))).toBeNull()
    expect(renderChanges(undefined, screen(rows))).toBeNull()
  })
})

describe('several phones', () => {
  function two() {
    const nord = new FakePhone()
    nord.id = 'nord'
    nord.name = 'Nord 6'
    nord.path = 'lan'
    const pixel = new FakePhone()
    pixel.id = 'pixel'
    pixel.name = 'Pixel 9'
    pixel.path = 'tailscale'
    const state: AgentState = {}
    const deps: ToolDeps = { phones: () => [nord, pixel], computerName: () => 'Studio Mac', sleep: async () => {} }
    const call = (name: string, args: unknown = {}) => callTool(name, args, { name: 'Codex', state }, deps)
    return { nord, pixel, state, call }
  }

  test('with two connected, a tool asks which one and touches neither', async () => {
    const { nord, pixel, call } = two()
    const result = await call('read_screen')
    expect(result.isError).toBe(true)
    expect(textOf(result)).toBe(
      '2 phones are connected to CalmOS on this computer. Ask the person which one to use, then call again with device set to its name:\n- Nord 6 (connected over Wi-Fi)\n- Pixel 9 (connected over Tailscale)',
    )
    expect(nord.calls).toEqual([])
    expect(pixel.calls).toEqual([])
  })

  test('device picks one, and later calls keep it', async () => {
    const { nord, pixel, state, call } = two()
    expect((await call('read_screen', { device: 'pixel 9' })).isError).toBeUndefined()
    expect(state.phoneId).toBe('pixel')
    expect((await call('read_screen')).isError).toBeUndefined()
    expect(nord.calls).toEqual([])
    expect(pixel.types()).toEqual(['agent.screen', 'agent.screen'])
    expect(textOf(await call('list_phones'))).toBe('2 phones, 2 connected:\n- Nord 6 (connected over Wi-Fi)\n- Pixel 9 (connected over Tailscale), in use')
  })

  test('a part of the name works, an unknown one lists the phones', async () => {
    const { state, call } = two()
    expect((await call('read_screen', { device: 'nord' })).isError).toBeUndefined()
    expect(state.phoneId).toBe('nord')
    expect(textOf(await call('read_screen', { device: 'iPhone' }))).toStartWith('No phone called "iPhone". Phones on this computer:\n- Nord 6')
  })

  test('switching phones forgets the old screen', async () => {
    const { state, call } = two()
    await call('read_screen', { device: 'Nord 6' })
    expect(state.nodes?.size).toBeGreaterThan(0)
    await call('phone_status', { device: 'Pixel 9' })
    expect(state.phoneId).toBe('pixel')
    expect(state.nodes).toBeUndefined()
  })

  test('only one connected is used without asking', async () => {
    const { nord, pixel, call } = two()
    pixel.connected = false
    expect((await call('read_screen')).isError).toBeUndefined()
    expect(nord.types()).toEqual(['agent.screen'])
  })
})

describe('do_steps', () => {
  const texting = [
    { tool: 'open_app', app: 'whatsapp' },
    { tool: 'tap', text: 'Mom' },
    { tool: 'type_text', text: 'On my way', element: 4 },
    { tool: 'tap', element: 5 },
  ]

  test('several steps go to the phone as one agent.batch, each planned as its own tool would', async () => {
    const { phone, call } = setup()
    await call('read_screen')
    phone.calls = []
    const result = await call('do_steps', { steps: [...texting, { tool: 'wait', ms: 2000, until_text: 'Delivered' }, { tool: 'navigate', action: 'back', settle: false }] })
    expect(result.isError).toBeUndefined()
    expect(phone.types()).toEqual(['apps.list', 'agent.batch'])
    const batch = phone.last('agent.batch')!
    expect(batch.timeoutMs).toBe(240_000)
    expect(batch.params).toEqual({
      agent: 'Claude Code',
      // The read every step was planned on, kept on the phone in case the steps go in several batches.
      keep: [1],
      steps: [
        { action: 'open', pkg: 'com.whatsapp' },
        { action: 'tap', text: 'Mom' },
        { action: 'type', i: 4, snap: 1, text: 'On my way', replace: true, submit: false },
        { action: 'tap', i: 5, snap: 1 },
        { action: 'wait', ms: 2000, until: 'Delivered' },
        { action: 'nav', nav: 'back', settle: false },
      ],
    })
    const lines = textOf(result).split('\n')
    expect(lines.slice(0, 6)).toEqual([
      '1. Opened WhatsApp (com.whatsapp).',
      '2. Tapped the element matching "Mom".',
      '3. Typed "On my way" into [4] EditText "Message".',
      '4. Tapped [5] ImageButton "Send".',
      '5. "Delivered" showed.',
      '6. Pressed back.',
    ])
    expect(textOf(result)).toContain('Nothing on screen changed.')
  })

  test('a step the phone stops at ends the call there, as an error with what to do', async () => {
    const { phone, call, state } = setup()
    await call('read_screen')
    phone.handlers['agent.batch'] = (_, p) => ({
      steps: [{ done: true, how: 'app' }, { error: 'This step is for the person to do on the phone. Paying and buying stay with them.', code: 'denied' }],
      screen: p.screen(),
    })
    const result = await call('do_steps', { steps: texting })
    expect(result.isError).toBe(true)
    const text = textOf(result)
    expect(text).toContain('1. Opened WhatsApp (com.whatsapp).')
    expect(text).toContain('2. Stopped: This step is for the person to do on the phone. Paying and buying stay with them. It wasn\'t done')
    expect(text).toContain('Steps 3 to 4 were not run.')
    expect(state.snap).toBe(2)
  })

  test('a bad step never reaches the phone', async () => {
    const { phone, call } = setup()
    await call('read_screen')
    phone.calls = []
    expect(textOf(await call('do_steps', { steps: [{ tool: 'tap', element: 5 }, { tool: 'send_text', to: '1' }] }))).toStartWith('"steps" item 2: "tool" should be one of "tap", "type_text", "scroll", "swipe",')
    expect(textOf(await call('do_steps', { steps: [{ tool: 'scroll', direction: 'sideways' }] }))).toBe('Step 1 (scroll): "direction" should be one of "down", "up", "left", "right".')
    expect(textOf(await call('do_steps', { steps: [{ tool: 'tap', element: 99 }] }))).toStartWith('Step 1 (tap): There is no element [99]')
    expect(textOf(await call('do_steps', { steps: [{ tool: 'tap', element: 1, device: 'x' }] }))).toBe('Step 1: device goes on do_steps itself, not on a step.')
    expect(textOf(await call('do_steps', { steps: [] }))).toBe('"steps" should hold at least 1.')
    expect(textOf(await call('do_steps', { steps: Array.from({ length: MAX_STEPS + 1 }, () => ({ tool: 'press_key', key: 'tab' })) }))).toBe(`"steps" should hold at most ${MAX_STEPS}.`)
    expect(textOf(await call('do_steps', { steps: ['tap'] }))).toBe('"steps" item 1: Arguments must be an object.')
    expect(phone.calls).toEqual([])
  })

  test('steps sent as JSON text are read too', async () => {
    const { phone, call } = setup()
    await call('do_steps', { steps: JSON.stringify([{ tool: 'press_key', key: 'tab' }]) })
    expect(phone.last('agent.batch')?.params.steps).toEqual([{ action: 'key', key: 'tab' }])
  })

  test('an older phone says to go one step at a time', async () => {
    const { phone, call } = setup()
    phone.handlers['agent.batch'] = () => {
      throw new PhoneErr('unsupported', 'Not on this phone')
    }
    expect(textOf(await call('do_steps', { steps: [{ tool: 'press_key', key: 'tab' }] }))).toStartWith("CalmOS on this phone can't run several steps in one call yet.")
  })
})

describe('timings', () => {
  test('each phone answer is timed by tool, with the phone\'s own parts, and kept out of what agents read', async () => {
    const times = new AgentTimes()
    const phone = new FakePhone()
    phone.handlers['agent.act'] = (_, p) => ({ done: true, how: 'node', screen: p.screen(), ms: { act: 12, settle: 300, read: 40, nodes: 6 } })
    const deps: ToolDeps = { phone: () => phone, computerName: () => 'Mac', timings: times }
    const state: AgentState = {}
    await callTool('read_screen', {}, { name: 'A', state }, deps)
    const tapped = await callTool('tap', { element: 5 }, { name: 'A', state }, deps)
    await callTool('do_steps', { steps: [{ tool: 'press_key', key: 'tab' }] }, { name: 'A', state }, deps)
    expect(textOf(tapped)).not.toContain('300')
    const text = times.text()
    expect(text.split('\n')[0]).toBe('Phone agents, median/p95 ms')
    expect(text).toMatch(/^tap \(1\): round trip [\d.]+\/[\d.]+, act 12\/12, settle 300\/300, read 40\/40, link [\d.]+\/[\d.]+; 6 elements$/m)
    expect(text).toMatch(/^do_steps \(1\): .*settle 600\/600.*; 6 elements, 1 steps$/m)
    expect(text).toMatch(/^read_screen \(1\): round trip [\d.]+\/[\d.]+$/m)
    expect(new AgentTimes().text()).toBe('')
  })

  test('only sane samples are kept, and only the newest few hundred', () => {
    const times = new AgentTimes()
    times.add('tap', -1, null)
    times.add('Bad Name!', 10, null)
    expect(times.text()).toBe('')
    for (let k = 0; k < 500; k++) times.add('tap', k < 300 ? 1000 : 10, { settle: k < 300 ? 900 : 5, act: 'x' })
    expect(times.text()).toBe('Phone agents, median/p95 ms\ntap (200): round trip 10/10, settle 5.0/5.0, link 5.0/5.0')
  })
})

describe('install_app', () => {
  const dir = mkdtempSync(join(tmpdir(), 'calmos-apk-'))
  const apk = join(dir, 'app-debug.apk')
  writeFileSync(apk, Buffer.alloc(2048, 1))

  test('sends the APK as agent.install and says the person taps Install', async () => {
    const { phone, call } = setup()
    phone.features = [...phone.features, 'agentInstall']
    const result = await call('install_app', { path: apk })
    expect(result.isError).toBeUndefined()
    expect(phone.files).toEqual([{ t: 'agent.install', fields: { name: 'app-debug.apk', size: 2048, agent: 'Claude Code' }, path: apk }])
    expect(textOf(result)).toStartWith("Sent app-debug.apk (2.0 KB) to Pixel 9. Android's Install screen is up there, and installing is the person's step")
  })

  test('only an existing .apk at an absolute path, and only on a phone that takes one', async () => {
    const { phone, call } = setup()
    expect(textOf(await call('install_app', { path: apk }))).toContain('App installs from agents are off for this computer')
    phone.features = [...phone.features, 'agentInstall']
    expect(textOf(await call('install_app', { path: 'app.apk' }))).toBe('Give the absolute path to the .apk on this computer.')
    expect(textOf(await call('install_app', { path: join(dir, 'notes.txt') }))).toStartWith('Only .apk files can be installed.')
    expect(textOf(await call('install_app', { path: join(dir, 'gone.apk') }))).toBe(`There is no file at ${join(dir, 'gone.apk')}.`)
    phone.acceptFiles = false
    expect(textOf(await call('install_app', { path: apk }))).toStartWith("Pixel 9 didn't take app-debug.apk.")
    expect(MAX_APK).toBe(1024 ** 3)
  })
})

describe('wait_for', () => {
  test('waits on the phone in turns and says what happened in one line', async () => {
    const { phone, call, tick } = setup()
    phone.features = [...phone.features, 'agentWait']
    let turns = 0
    phone.handlers['agent.wait'] = (p) => {
      turns++
      tick(Number(p.ms))
      return turns < 2 ? { met: false, waited: p.ms } : { met: true, waited: 1200, what: 'installed Spotify (com.spotify.music)' }
    }
    const result = await call('wait_for', { until: 'person' })
    expect(result.isError).toBeUndefined()
    expect(textOf(result)).toBe('Done: installed Spotify (com.spotify.music), after 50 s. Go on with the task.')
    expect(phone.last('agent.wait')?.params).toEqual({ until: 'person', ms: 25_000, agent: 'Claude Code' })
    expect(phone.last('agent.wait')?.timeoutMs).toBe(35_000)
  })

  test('says still waiting after one call, and the next call carries on the same wait', async () => {
    const { phone, state, call, tick } = setup()
    phone.features = [...phone.features, 'agentWait']
    phone.handlers['agent.wait'] = (p) => (tick(Number(p.ms)), { met: false, waited: p.ms })
    expect(textOf(await call('wait_for', { until: 'installed', app: 'Spotify' }))).toBe('Still waiting for Spotify to be installed (50 s so far). Call wait_for again with the same arguments.')
    expect(phone.last('agent.wait')?.params).toMatchObject({ until: 'installed', name: 'Spotify' })
    expect(state.waiting).toBeDefined()
    expect(textOf(await call('wait_for', { until: 'installed', app: 'Spotify' }))).toContain('(1 min 40 s so far)')
    expect(textOf(await call('wait_for', { until: 'installed', app: 'Spotify', timeout_s: 120 }))).toBe(
      "Still not done after 2 min. Ask the person whether they're on it, then call wait_for again if they are.",
    )
    expect(state.waiting).toBeUndefined()
  })

  test('a package goes as pkg, and text waits need their text', async () => {
    const { phone, call } = setup()
    phone.features = [...phone.features, 'agentWait']
    phone.handlers['agent.wait'] = () => ({ met: true, waited: 300, what: 'Spotify (com.spotify.music) is open' })
    expect(textOf(await call('wait_for', { until: 'open', app: 'com.spotify.music' }))).toStartWith('Done: Spotify (com.spotify.music) is open, after 0 s.')
    expect(phone.last('agent.wait')?.params).toMatchObject({ until: 'open', pkg: 'com.spotify.music' })
    expect(textOf(await call('wait_for', { until: 'text' }))).toBe('Say which text to wait for.')
    phone.handlers['agent.wait'] = () => ({ met: true, waited: 0, what: 'Nothing was handed to the person' })
    expect(textOf(await call('wait_for', { until: 'person' }))).toBe('Nothing is waiting on the person. Read the screen and go on.')
  })

  test('needs a phone that can wait', async () => {
    const { call } = setup()
    expect(textOf(await call('wait_for', { until: 'person' }))).toContain('Waiting on the phone is off for this computer')
  })
})

describe('unlock_phone', () => {
  test('turns the screen on and says what is left for the person', async () => {
    const { phone, call } = setup()
    phone.features.push('screenWake')
    phone.handlers['screen.wake'] = () => ({ wasOn: false, locked: true, asked: true })
    const locked = textOf(await call('unlock_phone'))
    expect(phone.last('screen.wake')?.params).toEqual({})
    expect(locked).toContain('Face unlock may open it')
    expect(locked).toContain('Never type a PIN')
    phone.handlers['screen.wake'] = () => ({ wasOn: false, locked: false, asked: true })
    expect(textOf(await call('unlock_phone'))).toBe('The screen is on.')
    phone.handlers['screen.wake'] = () => ({ wasOn: true, locked: false, asked: false })
    expect(textOf(await call('unlock_phone'))).toBe('The screen is already on and unlocked.')
  })

  test('says which switch to turn on when the phone does not offer it', async () => {
    const { call } = setup()
    const result = await call('unlock_phone')
    expect(result.isError).toBe(true)
    expect(textOf(result)).toContain('The Unlock button is off for this computer')
    expect(textOf(result)).toContain('Phone screen')
  })
})

describe('hand_off and how a wait ends', () => {
  test('an OTP: hand it to the person, then wait; the screen moving on ends it', async () => {
    const { phone, call, tick } = setup()
    phone.features = [...phone.features, 'agentWait', 'agentHandoff']
    phone.handlers['agent.handoff'] = () => ({ id: 3, anchor: 'field' })
    const handed = textOf(await call('hand_off', { reason: 'Type the code we just texted you' }))
    expect(phone.last('agent.handoff')?.params).toEqual({ reason: 'Type the code we just texted you', agent: 'Claude Code' })
    expect(handed).toBe(
      'The phone is showing the person: "Type the code we just texted you". Call wait_for with until "person"; it waits until the field on screen is gone, or for Done or Cancel. Leaving the app doesn\'t count.',
    )
    phone.handlers['agent.wait'] = (p) => (tick(12_000), { met: true, waited: 12_000, why: 'changed', what: 'the field it was on is gone, so the screen moved on' })
    expect(textOf(await call('wait_for', { until: 'person' }))).toBe(
      'The screen moved on after 12 s: the field it was on is gone, so the screen moved on. Read the screen to check the step is done, then go on.',
    )
  })

  test('Done and Cancel', async () => {
    const { phone, call } = setup()
    phone.features = [...phone.features, 'agentWait']
    phone.handlers['agent.wait'] = () => ({ met: true, waited: 0, why: 'done', what: 'the person tapped Done' })
    expect(textOf(await call('wait_for', { until: 'person' }))).toBe('Done: the person tapped Done, after 0 s. Go on with the task.')
    phone.handlers['agent.wait'] = () => ({ met: true, waited: 0, why: 'cancelled', what: 'the person tapped Cancel' })
    expect(textOf(await call('wait_for', { until: 'person' }))).toBe("The person cancelled the step after 0 s. Ask them how they want to go on; don't do it another way.")
  })

  test('a reason with a card number in it does not go, and older phones say what is missing', async () => {
    const { phone, call } = setup()
    expect(textOf(await call('hand_off', { reason: 'Type 4111 1111 1111 1111' }))).toContain('Handing steps to the person is off for this computer')
    phone.features = [...phone.features, 'agentHandoff']
    const result = await call('hand_off', { reason: 'Type 4111 1111 1111 1111' })
    expect(result.isError).toBe(true)
    expect(phone.last('agent.handoff')).toBeUndefined()
  })
})

describe('phones without agentDo', () => {
  const old = () => {
    const phone = new FakePhone()
    phone.features = phone.features.filter((f) => f !== 'agentDo')
    return setup(phone)
  }

  test('a screen action goes as a batch of one step, so the request number is never read as a view id', async () => {
    const { phone, call } = old()
    const result = await call('tap', { x: 540, y: 1200 })
    expect(result.isError).toBeUndefined()
    expect(phone.types()).toEqual(['agent.batch'])
    expect(phone.last('agent.batch')?.params).toEqual({ agent: 'Claude Code', steps: [{ action: 'tap', x: 540, y: 1200 }] })
    expect(textOf(result)).toStartWith('Tapped 540,1200.\n\nApp: WhatsApp (com.whatsapp)')
    await call('scroll', { direction: 'down', settle: false })
    expect(phone.last('agent.batch')?.params.steps).toEqual([{ action: 'scroll', direction: 'down', amount: 'page', settle: false }])
    await call('type_text', { text: 'hi' })
    expect(phone.last('agent.batch')?.params.steps).toEqual([{ action: 'type', text: 'hi', replace: true, submit: false }])
    expect(phone.last('agent.act')).toBeUndefined()
  })

  test('the step\'s failure is the tool\'s error, with the phone\'s code', async () => {
    const { phone, call } = old()
    phone.handlers['agent.batch'] = (_, p) => ({ steps: [{ error: 'Tap a text field first, or say which one to type in', code: 'failed' }], screen: p.screen() })
    const typed = await call('type_text', { text: 'hi' })
    expect(typed.isError).toBe(true)
    expect(textOf(typed)).toBe("Tap a text field first, or say which one to type in. Pass element: the text field's number from the latest screen.")
    phone.handlers['agent.batch'] = () => ({ steps: [{ error: 'Not allowed on the phone', code: 'denied' }], screen: null })
    expect(textOf(await call('tap', { text: 'Send' }))).toStartWith('Not allowed on the phone. The person said no')
    phone.handlers['agent.batch'] = () => ({ steps: [{ done: true, how: 'node' }], screen: null, blocked: 'Payment and banking apps are off-limits to agents' })
    expect(textOf(await call('tap', { text: 'Send' }))).toContain("The screen now shows an app agents can't use.")
  })

  test('a phone too old for batches gets the plain act', async () => {
    const { phone, call } = old()
    phone.handlers['agent.batch'] = () => {
      throw new PhoneErr('unsupported', 'This phone does not know agent.batch')
    }
    const result = await call('navigate', { action: 'home' })
    expect(result.isError).toBeUndefined()
    expect(phone.types()).toEqual(['agent.batch', 'agent.act'])
    expect(phone.last('agent.act')?.params).toEqual({ agent: 'Claude Code', action: 'nav', nav: 'home', settle: true })
  })

  test('the direct tools say to update CalmOS, and never reach the phone', async () => {
    const { phone, call } = old()
    const timer = await call('set_timer', { minutes: 5 })
    expect(timer.isError).toBe(true)
    expect(textOf(timer)).toBe('set_timer needs a newer CalmOS on the phone: ask the person to update it. Until then, open the Clock app and set it on screen.')
    for (const [name, args] of [
      ['set_alarm', { hour: 7, minute: 0 }],
      ['web_search', { query: 'x' }],
      ['search_in_app', { app: 'YouTube', query: 'x' }],
      ['directions', { to: 'Mumbai' }],
      ['create_note', { text: 'x' }],
      ['open_settings', { page: 'about' }],
    ] as const)
      expect(textOf(await call(name, args))).toStartWith(`${name} needs a newer CalmOS on the phone`)
    expect(textOf(await call('open_link', { url: 'https://example.com', new_tab: true }))).toBe(
      'Opening a link in a chosen app or a new tab needs a newer CalmOS on the phone: ask the person to update it. Until then, call open_link with url alone.',
    )
    expect(textOf(await call('do_steps', { steps: [{ tool: 'set_timer', minutes: 5 }] }))).toStartWith('Step 1 (set_timer): set_timer needs a newer CalmOS')
    expect(phone.types()).toEqual([])
  })

  test('do_steps takes as many steps as on a newer phone, sent in batches of at most 10', async () => {
    const { phone, call } = old()
    const result = await call('do_steps', { steps: Array.from({ length: 20 }, () => ({ tool: 'press_key', key: 'tab' })) })
    expect(result.isError).toBeUndefined()
    expect(phone.calls.filter((c) => c.t === 'agent.batch').map((c) => (c.params.steps as unknown[]).length)).toEqual([10, 10])
    expect(textOf(result).split('\n')[19]).toBe('20. Pressed tab.')
  })
})

describe('direct tools', () => {
  /** A calculator's digit keys as buttons, numbered from [from]. */
  const keypad = (from: number, digits: string[]) =>
    digits.map((d, k) => ({ i: from + k, cls: 'Button', text: d, b: [k * 100, 2300, k * 100 + 90, 2390], click: true, depth: 1, parent: 0 }))
  const to = (pkg: string, app: string) => (params: Record<string, unknown>, p: FakePhone) => ({ done: true, how: 'intent', to: { pkg, app }, ...(params.settle === false ? {} : { screen: p.screen() }) })

  const CLOCK = 'com.google.android.deskclock'
  const running = (left: number) => () => ({ now: 1000, access: true, timers: [{ title: 'Timer', text: '5m', when: 1000 + left * 1000, chrono: true, countdown: true, ongoing: true, buttons: ['Pause', '+1:00'] }] })

  test('set_timer is one intent, and says Started only when the clock shows it running', async () => {
    const { phone, call } = setup()
    phone.acts = ['timers']
    phone.handlers['agent.act'] = to(CLOCK, 'Clock')
    phone.handlers['agent.timers'] = running(300)
    const result = await call('set_timer', { minutes: 5 })
    expect(result.isError).toBeUndefined()
    expect(phone.types()).toEqual(['agent.act', 'agent.timers'])
    expect(phone.last('agent.act')?.params).toEqual({ agent: 'Claude Code', action: 'intent', kind: 'timer', seconds: 300, show: true, settle: true })
    expect(phone.last('agent.timers')?.params).toMatchObject({ pkg: CLOCK })
    expect(textOf(result).split('\n')[0]).toBe(`Started a 5 min timer with Clock (${CLOCK}); checked: its notification shows it running, 5 min left.`)
    await call('set_timer', { hours: 1, minutes: 30, seconds: 5, label: 'Tea', show: false })
    expect(phone.last('agent.act')?.params).toMatchObject({ kind: 'timer', seconds: 5405, message: 'Tea', show: false })
    expect(textOf(await call('set_timer', {}))).toStartWith('Give the timer a length')
    expect(textOf(await call('set_timer', { hours: 24, minutes: 1 }))).toBe('A timer can run at most 24 hours.')
  })

  test("a checked result pops the pointer's check, and clipboard text rides it, on a phone that takes cues", async () => {
    const { phone, call } = setup()
    phone.acts = ['timers', 'cue']
    phone.handlers['agent.act'] = to(CLOCK, 'Clock')
    phone.handlers['agent.timers'] = running(300)
    await call('set_timer', { minutes: 5 })
    expect(phone.types()).toEqual(['agent.act', 'agent.timers', 'agent.cue'])
    expect(phone.last('agent.cue')?.params).toEqual({ agent: 'Claude Code', cue: 'done' })
    await call('set_clipboard', { text: 'hello' })
    expect(phone.last('agent.cue')?.params).toEqual({ agent: 'Claude Code', cue: 'carry', text: 'hello' })
    // Only for the pointer: a phone that fails the cue doesn't fail the tool.
    phone.handlers['agent.cue'] = () => {
      throw new PhoneErr('failed', 'No pointer')
    }
    expect((await call('set_clipboard', { text: 'again' })).isError).toBeUndefined()
  })

  test('no cue goes to a phone that does not list it', async () => {
    const { phone, call } = setup()
    phone.acts = ['timers']
    phone.handlers['agent.act'] = to(CLOCK, 'Clock')
    phone.handlers['agent.timers'] = running(300)
    await call('set_timer', { minutes: 5 })
    await call('set_clipboard', { text: 'hello' })
    expect(phone.types()).not.toContain('agent.cue')
  })

  test('set_timer never says Started without a sign, and a paused timer is not running', async () => {
    const { phone, call } = setup()
    phone.handlers['agent.act'] = to(CLOCK, 'Clock')
    // A phone without agent.timers, on another app: nothing to go by.
    const blind = textOf(await call('set_timer', { minutes: 5 })).split('\n')[0]!
    expect(blind).toStartWith(`Asked Clock (${CLOCK}) to start a 5 min timer, but it isn't confirmed running:`)
    expect(blind).toEndWith('Read the screen before saying it started.')
    expect(phone.types()).not.toContain('agent.timers')
    phone.acts = ['timers']
    phone.session = {}
    phone.handlers['agent.timers'] = () => ({ now: 1000, access: true, timers: [{ title: 'Timer', text: 'Paused', countdown: true, ongoing: true, buttons: ['Resume', 'Reset'] }] })
    const paused = textOf(await call('set_timer', { minutes: 5 })).split('\n')[0]!
    expect(paused).toContain("it isn't confirmed running: its notification says it is paused")
  })

  test('set_timer counts only a countdown with about the time asked left, and says when sharing is off', async () => {
    const { phone, call } = setup()
    phone.acts = ['timers']
    phone.handlers['agent.act'] = to(CLOCK, 'Clock')
    // An older timer with 2 min left is not the 5 min one just asked for.
    phone.handlers['agent.timers'] = running(120)
    const old = textOf(await call('set_timer', { minutes: 5 })).split('\n')[0]!
    expect(old).toContain("it isn't confirmed running: the countdown in its notifications has a different time left, so it may be an older timer.")
    // A second or two gone since the intent still matches.
    phone.handlers['agent.timers'] = running(297)
    expect(textOf(await call('set_timer', { minutes: 5 })).split('\n')[0]).toEndWith('its notification shows it running, 4 min 57 s left.')
    phone.handlers['agent.timers'] = () => ({ now: 1000, access: false, off: true, timers: [] })
    const off = textOf(await call('set_timer', { minutes: 5 })).split('\n')[0]!
    expect(off).toContain("the clock's notifications aren't shared with computers in CalmOS (Settings > Computers), and the screen shows no Pause")
  })

  test('set_timer presses Start beside an older running timer, and goes by the new countdown', async () => {
    const { phone, call } = setup()
    phone.acts = ['timers']
    phone.pkg = CLOCK
    phone.app = 'Clock'
    phone.nodes = [
      { i: 0, cls: 'FrameLayout', b: [0, 0, 1080, 2400], depth: 0 },
      { i: 1, cls: 'TextView', text: '00h 05m 00s', b: [100, 600, 980, 800], depth: 2, parent: 0 },
      { i: 2, cls: 'Button', desc: 'Start', b: [400, 2000, 680, 2200], click: true, depth: 2, parent: 0 },
    ]
    let started = false
    phone.handlers['agent.timers'] = () => (started ? running(300)() : running(120)())
    phone.handlers['agent.act'] = (params, p) => {
      if (params.action === 'intent') return to(CLOCK, 'Clock')(params, p)
      started = true
      return { done: true, how: 'node', screen: p.screen() }
    }
    const line = textOf(await call('set_timer', { minutes: 5 })).split('\n')[0]
    expect(line).toBe(`Started a 5 min timer with Clock (${CLOCK}); checked: its notification shows it running, 5 min left.`)
    expect(phone.calls.filter((c) => c.t === 'agent.act').map((c) => c.params.action)).toEqual(['intent', 'tap'])
  })

  test('set_timer presses Start once when the clock only opened its picker', async () => {
    const { phone, call } = setup()
    phone.pkg = CLOCK
    phone.app = 'Clock'
    phone.nodes = [
      { i: 0, cls: 'FrameLayout', b: [0, 0, 1080, 2400], depth: 0 },
      { i: 1, cls: 'TextView', text: '00h 05m 00s', b: [100, 600, 980, 800], depth: 2, parent: 0 },
      { i: 2, cls: 'Button', desc: 'Start', b: [400, 2000, 680, 2200], click: true, depth: 2, parent: 0 },
    ]
    phone.handlers['agent.act'] = (params, p) => {
      if (params.action === 'intent') return to(CLOCK, 'Clock')(params, p)
      p.nodes = [p.nodes[0]!, p.nodes[1]!, { i: 2, cls: 'Button', desc: 'Pause', b: [400, 2000, 680, 2200], click: true, depth: 2, parent: 0 }]
      return { done: true, how: 'node', screen: p.screen() }
    }
    const line = textOf(await call('set_timer', { minutes: 5 })).split('\n')[0]
    expect(line).toBe(`Started a 5 min timer with Clock (${CLOCK}); checked: it shows Pause with 5 min left.`)
    expect(phone.calls.filter((c) => c.t === 'agent.act').map((c) => c.params.action)).toEqual(['intent', 'tap'])
  })

  test('timerFits allows a short timer only a few seconds of drift', () => {
    expect(timerFits(27, 30)).toBe(true)
    expect(timerFits(5, 30)).toBe(false)
    expect(timerFits(19, 30)).toBe(false)
    expect(timerFits(33, 30)).toBe(true)
    expect(timerFits(285, 300)).toBe(true)
    expect(timerFits(565, 600)).toBe(false)
  })

  test('countdownSeconds reads a clock\'s time left, and nothing else', () => {
    expect(countdownSeconds('15 min')).toBe(900)
    expect(countdownSeconds('14 min 58 s')).toBe(898)
    expect(countdownSeconds('29 s')).toBe(29)
    expect(countdownSeconds('1 hr 5 min')).toBe(3900)
    expect(countdownSeconds('00h 05m 00s')).toBe(300)
    expect(countdownSeconds('00:14:58')).toBe(898)
    expect(countdownSeconds('4:59')).toBe(299)
    expect(countdownSeconds('Rings at 16:10')).toBeNull()
    expect(countdownSeconds('Timer')).toBeNull()
    expect(countdownSeconds('+1:00')).toBeNull()
    expect(countdownSeconds('5 apples')).toBeNull()
  })

  test('set_timer resets a clock that started its own wheels, sets them, and checks the time left', async () => {
    // OnePlus Clock: the intent starts whatever its wheels held (15 min), not the 30 s asked.
    const ONEPLUS = 'com.oneplus.deskclock'
    const { phone, call } = setup()
    phone.pkg = ONEPLUS
    phone.app = 'Clock'
    const frame = { i: 0, cls: 'FrameLayout', b: [0, 0, 1272, 2772], depth: 0 }
    const runningScreen = (left: string, button: 'Pause' | 'Start') => [
      frame,
      { i: 1, cls: 'TextView', text: 'Timer', b: [0, 100, 400, 200], depth: 1, parent: 0 },
      { i: 2, cls: 'LinearLayout', desc: left, b: [100, 400, 1100, 900], depth: 1, parent: 0 },
      { i: 3, cls: 'TextView', text: 'Rings at 16:10', b: [100, 950, 1100, 1050], depth: 1, parent: 0 },
      { i: 4, cls: 'ImageView', desc: 'Reset', b: [100, 2000, 300, 2200], click: true, depth: 1, parent: 0 },
      { i: 5, cls: 'ImageView', desc: button, b: [500, 2000, 700, 2200], click: true, depth: 1, parent: 0 },
    ]
    const wheels = { h: 0, m: 15, s: 0 }
    const pickerScreen = () => [
      frame,
      { i: 1, cls: 'COUINumberPicker', text: String(wheels.h).padStart(2, '0'), rng: [-1, 24, wheels.h], b: [105, 357, 389, 1155], scroll: true, pick: true, depth: 1, parent: 0 },
      { i: 2, cls: 'COUINumberPicker', text: String(wheels.m).padStart(2, '0'), rng: [-1, 60, wheels.m], b: [494, 357, 778, 1155], scroll: true, pick: true, depth: 1, parent: 0 },
      { i: 3, cls: 'COUINumberPicker', text: String(wheels.s).padStart(2, '0'), rng: [-1, 60, wheels.s], b: [883, 357, 1167, 1155], scroll: true, pick: true, depth: 1, parent: 0 },
      { i: 4, cls: 'Button', text: 'Add', b: [100, 1300, 300, 1400], click: true, depth: 1, parent: 0 },
      { i: 5, cls: 'ImageView', desc: 'Start', b: [500, 2000, 700, 2200], click: true, depth: 1, parent: 0 },
      { i: 6, cls: 'TextView', text: '00:02:00', b: [100, 1500, 400, 1600], click: true, depth: 1, parent: 0 },
    ]
    phone.nodes = runningScreen('15 min', 'Pause')
    phone.handlers['agent.act'] = (params, p) => {
      if (params.action === 'intent') return { done: true, how: 'intent', to: { pkg: ONEPLUS, app: 'Clock' }, screen: p.screen() }
      if (params.action === 'set') {
        const k = params.i as number
        const key = (['h', 'm', 's'] as const)[k - 1]!
        wheels[key] = Number(params.value)
        p.nodes = pickerScreen()
        return { done: true, how: 'node', value: params.value, screen: p.screen() }
      }
      const node = p.nodes.find((n) => n.i === params.i) as Record<string, unknown>
      if (node.desc === 'Pause') p.nodes = runningScreen('14 min 58 s', 'Start')
      else if (node.desc === 'Reset') p.nodes = pickerScreen()
      else if (node.desc === 'Start') p.nodes = runningScreen(`${wheels.h * 3600 + wheels.m * 60 + wheels.s - 1} s`, 'Pause')
      return { done: true, how: 'node', screen: p.screen() }
    }
    const line = textOf(await call('set_timer', { seconds: 30 })).split('\n')[0]
    expect(line).toBe(`Started a 30 s timer with Clock (${ONEPLUS}); checked: it shows Pause with 29 s left (the clock first started 15 min from its own wheels, so that was reset and the wheels set).`)
    expect(wheels).toEqual({ h: 0, m: 0, s: 30 })
    const acts = phone.calls.filter((c) => c.t === 'agent.act').map((c) => `${c.params.action}${c.params.value !== undefined ? `=${c.params.value}` : ''}`)
    expect(acts).toEqual(['intent', 'tap', 'tap', 'set=00', 'set=30', 'tap'])
  })

  test('set_timer never calls the wrong length started', async () => {
    const { phone, call } = setup()
    phone.acts = ['timers']
    phone.handlers['agent.timers'] = () => ({ now: 1000, access: true, timers: [] })
    phone.pkg = CLOCK
    phone.app = 'Clock'
    // Running 15 min, and no Reset to fix it with.
    phone.nodes = [
      { i: 0, cls: 'FrameLayout', b: [0, 0, 1080, 2400], depth: 0 },
      { i: 1, cls: 'TextView', text: '15:00', b: [100, 600, 980, 800], depth: 1, parent: 0 },
      { i: 2, cls: 'Button', desc: 'Pause', b: [400, 2000, 680, 2200], click: true, depth: 1, parent: 0 },
    ]
    phone.handlers['agent.act'] = to(CLOCK, 'Clock')
    const line = textOf(await call('set_timer', { seconds: 30 })).split('\n')[0]!
    expect(line).toStartWith(`Asked Clock (${CLOCK}) to start a 30 s timer, but the clock is counting down 15 min, not 30 s`)
    expect(line).toEndWith('Read the screen and set the wheels with set_value before saying it started.')
    // Its notification says 15 min too: the screen still decides, so the length is still the problem.
    phone.handlers['agent.timers'] = running(900)
    expect(textOf(await call('set_timer', { seconds: 30 })).split('\n')[0]).toContain('but the clock is counting down 15 min, not 30 s')
    // 5 s left is no 30 s timer.
    ;(phone.nodes[1] as Record<string, unknown>).text = '00:05'
    phone.handlers['agent.timers'] = () => ({ now: 1000, access: true, timers: [] })
    expect(textOf(await call('set_timer', { seconds: 30 })).split('\n')[0]).toContain('but the clock is counting down 5 s, not 30 s')
    // A Pause with no time left on screen is running, its length unchecked.
    phone.nodes = [phone.nodes[0]!, phone.nodes[2]!]
    expect(textOf(await call('set_timer', { seconds: 30 })).split('\n')[0]).toEndWith("it shows Pause, so it is running, but its time left isn't on screen to check the length.")
  })

  test("do_steps checks a step from its batch's screen, so a tap goes by that screen's numbers", async () => {
    const { phone, call } = setup()
    phone.nodes = [{ i: 0, cls: 'FrameLayout', b: [0, 0, 1080, 2400], depth: 0 }]
    await call('read_screen', {})
    const picker = [
      { i: 0, cls: 'FrameLayout', b: [0, 0, 1080, 2400], depth: 0 },
      { i: 1, cls: 'TextView', text: '00h 05m 00s', b: [100, 600, 980, 800], depth: 2, parent: 0 },
      { i: 2, cls: 'Button', desc: 'Start', b: [400, 2000, 680, 2200], click: true, depth: 2, parent: 0 },
    ]
    phone.handlers['agent.batch'] = (params, p) => {
      ;((p.pkg = CLOCK), (p.app = 'Clock'), (p.nodes = picker))
      return { steps: (params.steps as unknown[]).map(() => ({ done: true, how: 'intent', to: { pkg: CLOCK, app: 'Clock' } })), screen: p.screen() }
    }
    phone.handlers['agent.act'] = (_params, p) => {
      p.nodes = [picker[0]!, picker[1]!, { ...picker[2]!, desc: 'Pause' }]
      return { done: true, how: 'node', screen: p.screen() }
    }
    const out = textOf(await call('do_steps', { steps: [{ tool: 'set_timer', minutes: 5 }] }))
    expect(out.split('\n')[0]).toBe(`1. Started a 5 min timer with Clock (${CLOCK}); checked: it shows Pause with 5 min left.`)
    expect(phone.last('agent.act')?.params).toMatchObject({ action: 'tap', i: 2 })
  })

  test('set_alarm', async () => {
    const { phone, call } = setup()
    phone.handlers['agent.act'] = to('com.google.android.deskclock', 'Clock')
    const result = await call('set_alarm', { hour: 7, minute: 5, label: 'Gym' })
    expect(phone.last('agent.act')?.params).toEqual({ agent: 'Claude Code', action: 'intent', kind: 'alarm', hour: 7, minutes: 5, message: 'Gym', show: true, settle: true })
    expect(textOf(result).split('\n')[0]).toBe('Set an alarm for 07:05 "Gym" with Clock (com.google.android.deskclock).')
    expect((await call('set_alarm', { hour: 24, minute: 0 })).isError).toBe(true)
  })

  /** A results page for [query]: the query in the box and enough words to count as loaded. */
  const results = (query: string) => [
    { i: 0, cls: 'FrameLayout', b: [0, 0, 1080, 2400], depth: 0 },
    { i: 1, cls: 'EditText', text: query, b: [0, 100, 1080, 220], edit: true, depth: 2, parent: 0 },
    ...Array.from({ length: 14 }, (_, k) => ({ i: k + 2, cls: 'TextView', text: k === 0 ? 'Tokyo Skytree, 634 m' : `Result ${k}`, b: [40, 300 + k * 120, 1040, 400 + k * 120], depth: 3, parent: 0 })),
  ]

  test('web_search opens a Google search, in the browser asked for, and returns once the results load', async () => {
    const { phone, call } = setup()
    phone.handlers['apps.list'] = () => ({ apps: [{ pkg: 'com.android.chrome', label: 'Chrome' }, { pkg: 'org.mozilla.firefox', label: 'Firefox' }] })
    phone.handlers['agent.act'] = to('com.android.chrome', 'Chrome')
    phone.pkg = 'com.android.chrome'
    phone.app = 'Chrome'
    phone.nodes = results('tallest building in Japan')
    const result = await call('web_search', { query: 'tallest building in Japan' })
    expect(phone.types()[0]).toBe('agent.act')
    expect(phone.last('agent.act')?.params).toEqual({ agent: 'Claude Code', action: 'intent', kind: 'view', url: 'https://www.google.com/search?q=tallest%20building%20in%20Japan', settle: true })
    expect(textOf(result).split('\n')[0]).toBe('Searched Google for "tallest building in Japan" in Chrome (com.android.chrome); the results have loaded.')
    await call('web_search', { query: 'x', app: 'Google Chrome' })
    expect(phone.last('agent.act')?.params).toMatchObject({ pkg: 'com.android.chrome' })
    await call('web_search', { query: 'x', app: 'browser' })
    expect(phone.last('agent.act')?.params).toMatchObject({ pkg: 'com.android.chrome' })
  })

  test('web_search says so when the results never load', async () => {
    const { phone, call } = setup()
    phone.handlers['agent.act'] = to('com.android.chrome', 'Chrome')
    const line = textOf(await call('web_search', { query: 'tallest building in Japan' })).split('\n')[0]
    expect(line).toBe("Searched Google for \"tallest building in Japan\" in Chrome (com.android.chrome), but the results hadn't finished loading after 5 s.")
  })

  test('search_in_app uses each app\'s own search link, else a search intent', async () => {
    const { phone, call } = setup()
    phone.handlers['apps.list'] = () => ({
      apps: [
        { pkg: 'com.google.android.youtube', label: 'YouTube' },
        { pkg: 'com.android.vending', label: 'Play Store' },
        { pkg: 'com.google.android.apps.maps', label: 'Maps' },
        { pkg: 'com.spotify.music', label: 'Spotify' },
      ],
    })
    phone.handlers['agent.act'] = to('com.google.android.youtube', 'YouTube')
    phone.pkg = 'com.google.android.youtube'
    phone.app = 'YouTube'
    phone.nodes = results('James Webb Space Telescope')
    const yt = await call('search_in_app', { app: 'YouTube', query: 'James Webb Space Telescope' })
    expect(phone.last('agent.act')?.params).toEqual({
      agent: 'Claude Code',
      action: 'intent',
      kind: 'view',
      url: 'https://www.youtube.com/results?search_query=James%20Webb%20Space%20Telescope',
      pkg: 'com.google.android.youtube',
      settle: true,
    })
    expect(textOf(yt).split('\n')[0]).toBe('Searched for "James Webb Space Telescope" in YouTube (com.google.android.youtube); checked: the query shows.')
    await call('search_in_app', { app: 'Google Play Store', query: 'calm' })
    expect(phone.last('agent.act')?.params).toMatchObject({ url: 'https://play.google.com/store/search?q=calm', pkg: 'com.android.vending' })
    await call('search_in_app', { app: 'google maps', query: 'coffee' })
    expect(phone.last('agent.act')?.params).toMatchObject({ url: 'https://www.google.com/maps/search/?api=1&query=coffee', pkg: 'com.google.android.apps.maps' })
    await call('search_in_app', { app: 'Spotify', query: 'jazz' })
    expect(phone.last('agent.act')?.params).toEqual({ agent: 'Claude Code', action: 'intent', kind: 'search', query: 'jazz', pkg: 'com.spotify.music', settle: true })
  })

  test('search_in_app searches in the app itself when its link landed elsewhere, and never claims a search it did not see', async () => {
    const { phone, call } = setup()
    const YT = 'com.google.android.youtube'
    phone.handlers['apps.list'] = () => ({ apps: [{ pkg: YT, label: 'YouTube' }] })
    phone.pkg = YT
    phone.app = 'YouTube'
    const home = [
      { i: 0, cls: 'FrameLayout', b: [0, 0, 1080, 2400], depth: 0 },
      { i: 1, cls: 'ImageView', desc: 'YouTube', b: [0, 100, 300, 220], depth: 2, parent: 0 },
      { i: 2, cls: 'ImageButton', desc: 'Search', b: [900, 100, 1040, 220], click: true, depth: 2, parent: 0 },
      { i: 3, cls: 'TextView', text: 'Home', b: [0, 2200, 200, 2300], depth: 2, parent: 0 },
    ]
    phone.nodes = home
    phone.handlers['agent.act'] = (params, p) => {
      if (params.action === 'intent') return to(YT, 'YouTube')(params, p)
      if (params.action === 'tap') p.nodes = [home[0]!, { i: 1, cls: 'EditText', hint: 'Search YouTube', b: [0, 100, 1040, 220], edit: true, focus: true, depth: 2, parent: 0 }]
      if (params.action === 'type') p.nodes = results(String(params.text))
      return { done: true, how: 'node', screen: p.screen() }
    }
    const line = textOf(await call('search_in_app', { app: 'YouTube', query: 'cats' })).split('\n')[0]
    expect(line).toBe(`Searched for "cats" in YouTube (${YT}), using its own search after it opened on another page; checked: the query shows.`)
    expect(phone.calls.filter((c) => c.t === 'agent.act').map((c) => c.params.action)).toEqual(['intent', 'tap', 'type'])
    expect(phone.last('agent.act')?.params).toMatchObject({ text: 'cats', submit: true })
    // Nothing to search with: the line says the search isn't confirmed.
    phone.nodes = home.filter((n) => n.i !== 2)
    phone.handlers['agent.act'] = to(YT, 'YouTube')
    const blind = textOf(await call('search_in_app', { app: 'YouTube', query: 'dogs' })).split('\n')[0]
    expect(blind).toBe(`Asked YouTube (${YT}) to search for "dogs", but the query doesn't show on screen (YouTube shows another page), so the search isn't confirmed. Read the screen before saying it searched.`)
    // A field that isn't for searching (a chat's composer) is never typed into: Enter there could send the query.
    phone.nodes = [home[0]!, { i: 1, cls: 'EditText', hint: 'Message', b: [0, 2150, 900, 2300], edit: true, click: true, depth: 2, parent: 0 }]
    phone.calls = []
    const chat = textOf(await call('search_in_app', { app: 'YouTube', query: 'birthday plans' })).split('\n')[0]
    expect(chat).toContain("so the search isn't confirmed")
    expect(phone.calls.filter((c) => c.t === 'agent.act').map((c) => c.params.action)).toEqual(['intent'])
  })

  test('directions open Maps on the route, or the browser when Maps is not there', async () => {
    const { phone, call } = setup()
    phone.handlers['apps.list'] = () => ({ apps: [{ pkg: 'com.google.android.apps.maps', label: 'Maps' }] })
    phone.handlers['agent.act'] = to('com.google.android.apps.maps', 'Maps')
    const result = await call('directions', { from: 'Bengaluru', to: 'Mumbai' })
    expect(phone.last('agent.act')?.params).toEqual({
      agent: 'Claude Code',
      action: 'intent',
      kind: 'view',
      url: 'https://www.google.com/maps/dir/?api=1&origin=Bengaluru&destination=Mumbai&travelmode=driving',
      pkg: 'com.google.android.apps.maps',
      settle: true,
    })
    expect(textOf(result).split('\n')[0]).toStartWith('Opened driving directions from "Bengaluru" to "Mumbai" in Maps (com.google.android.apps.maps).')
    phone.handlers['apps.list'] = () => ({ apps: [{ pkg: 'com.android.chrome', label: 'Chrome' }] })
    const { phone: other, call: callOther } = setup(phone)
    other.calls = []
    await callOther('directions', { to: 'Pune station', mode: 'transit' })
    const params = other.last('agent.act')!.params
    expect(params.url).toBe('https://www.google.com/maps/dir/?api=1&destination=Pune%20station&travelmode=transit')
    expect(params.pkg).toBeUndefined()
  })

  test('open_link opens in an app, in a new tab, and geo links too', async () => {
    const { phone, call } = setup()
    phone.handlers['apps.list'] = () => ({ apps: [{ pkg: 'com.android.chrome', label: 'Chrome' }] })
    phone.handlers['agent.act'] = to('com.android.chrome', 'Chrome')
    const tab = await call('open_link', { url: 'https://example.com/a', app: 'Chrome', new_tab: true })
    expect(phone.last('agent.act')?.params).toEqual({ agent: 'Claude Code', action: 'intent', kind: 'view', url: 'https://example.com/a', pkg: 'com.android.chrome', new_tab: true, settle: true })
    expect(textOf(tab).split('\n')[0]).toBe('Opened https://example.com/a in a new tab in Chrome (com.android.chrome).')
    expect(textOf(tab)).toContain('App: WhatsApp')
    await call('open_link', { url: 'geo:12.97,77.59' })
    expect(phone.last('agent.act')?.params).toMatchObject({ kind: 'view', url: 'geo:12.97,77.59', new_tab: false })
    expect(textOf(await call('open_link', { url: 'javascript:alert(1)' }))).toBe('Only http, https and geo links can be opened.')
    expect(phone.sent).toEqual([])
  })

  test('create_note picks the phone\'s notes app and says which', async () => {
    const { phone, call } = setup()
    // Notion's package is notion.id.
    phone.handlers['apps.list'] = () => ({ apps: [{ pkg: 'notion.id', label: 'Notion' }, { pkg: 'com.whatsapp', label: 'WhatsApp' }] })
    // The share brings Notion to the front; by the next read it has closed its note screen.
    phone.handlers['agent.act'] = (_, p) => ({ done: true, how: 'intent', to: { pkg: 'notion.id', app: 'Notion' }, screen: { ...p.screen(), pkg: 'notion.id', app: 'Notion' } })
    const result = await call('create_note', { text: '847 × 293 = 248171', title: 'Findings' })
    expect(phone.last('agent.act')?.params).toEqual({ agent: 'Claude Code', action: 'intent', kind: 'share', pkg: 'notion.id', text: '847 × 293 = 248171', subject: 'Findings', settle: true })
    expect(textOf(result).split('\n')[0]).toBe('Wrote the note in Notion (notion.id) and Notion closed its note screen by itself, which most apps do once the note is kept.')
    await call('create_note', { text: 'x', app: 'com.whatsapp' })
    expect(phone.last('agent.act')?.params).toMatchObject({ pkg: 'com.whatsapp' })
    phone.handlers['apps.list'] = () => ({ apps: [{ pkg: 'com.whatsapp', label: 'WhatsApp' }] })
    const none = await setup(phone).call('create_note', { text: 'x' })
    expect(textOf(none)).toStartWith('No notes app is on the phone.')
  })

  test('create_note waits for the notes app, taps Done and sees it close', async () => {
    const { phone, call } = setup()
    phone.handlers['apps.list'] = () => ({ apps: [{ pkg: 'notion.id', label: 'Notion' }, { pkg: 'com.google.android.apps.docs', label: 'Drive' }] })
    const loading = [
      { i: 0, cls: 'View', b: [0, 0, 1080, 2400], click: true, depth: 0 },
      { i: 1, cls: 'View', desc: 'Loading', b: [0, 0, 1080, 2400], depth: 1, parent: 0 },
    ]
    const editor = [
      { i: 0, cls: 'View', b: [0, 0, 1080, 2400], click: true, depth: 0 },
      { i: 1, cls: 'EditText', text: 'Findings', b: [0, 200, 1080, 300], edit: true, click: true, depth: 1, parent: 0 },
      { i: 2, cls: 'Button', text: 'Done', b: [900, 50, 1080, 150], click: true, depth: 1, parent: 0 },
    ]
    const creating = [
      { i: 0, cls: 'View', b: [0, 0, 1080, 2400], click: true, dis: true, depth: 0 },
      { i: 1, cls: 'View', desc: 'Loading', b: [0, 0, 1080, 2400], depth: 1, parent: 0 },
      { i: 2, cls: 'TextView', text: 'Creating…', b: [0, 300, 1080, 400], depth: 1, parent: 0 },
    ]
    const screens: [string, Record<string, unknown>[]][] = [
      ['notion.id', loading],
      ['notion.id', loading],
      ['notion.id', editor],
      ['notion.id', creating],
      ['com.oneplus.calculator', NODES],
    ]
    const next = (p: FakePhone) => {
      const [pkg, nodes] = screens.length > 1 ? screens.shift()! : screens[0]!
      p.snap++
      return { pkg, app: pkg === 'notion.id' ? 'Notion' : 'Calculator', w: 1080, h: 2400, keyboard: false, nodes, snap: p.snap }
    }
    phone.handlers['agent.act'] = (params, p) => (params.action === 'intent' ? { done: true, how: 'intent', to: { pkg: 'notion.id', app: 'Notion' }, screen: next(p) } : { done: true, how: 'node' })
    phone.handlers['agent.screen'] = (_, p) => next(p)
    const out = textOf(await call('create_note', { text: 'findings', title: 'Findings' }))
    expect(out.split('\n')[0]).toBe('Wrote the note in Notion (notion.id) and saved it: [2] Button "Done" was tapped and Notion closed its note screen.')
    const taps = phone.calls.filter((c) => c.t === 'agent.act' && c.params.action === 'tap')
    expect(taps.map((c) => c.params.i)).toEqual([2])
    expect(out).toContain('App: Calculator')
  })

  test('create_note finds Done by a row\'s words, waits out the notification shade and gives Notion\'s own saved sign', async () => {
    const { phone, call } = setup()
    phone.handlers['apps.list'] = () => ({ apps: [{ pkg: 'notion.id', label: 'Notion' }] })
    // Notion's share sheet: the clickable row holds no words itself; "Done" sits on a child.
    const editor = [
      { i: 0, cls: 'View', b: [0, 0, 1080, 2400], depth: 0 },
      { i: 1, cls: 'EditText', text: 'Findings', b: [0, 200, 1080, 300], edit: true, click: true, depth: 1, parent: 0 },
      { i: 2, cls: 'View', b: [880, 40, 1080, 160], click: true, depth: 1, parent: 0 },
      { i: 3, cls: 'TextView', text: 'Done', b: [900, 60, 1060, 140], depth: 2, parent: 2 },
    ]
    const shade = [{ i: 0, cls: 'FrameLayout', b: [0, 0, 1080, 2400], depth: 0 }, { i: 1, cls: 'TextView', text: 'Notion', b: [0, 100, 1080, 200], depth: 1, parent: 0 }]
    const screens: [string, Record<string, unknown>[]][] = [
      ['notion.id', editor],
      ['notion.id', editor],
      ['com.android.systemui', shade],
      ['com.android.systemui', shade],
      ['com.oneplus.calculator', NODES],
    ]
    const next = (p: FakePhone) => {
      const [pkg, nodes] = screens.length > 1 ? screens.shift()! : screens[0]!
      p.snap++
      return { pkg, app: pkg === 'notion.id' ? 'Notion' : pkg === 'com.android.systemui' ? 'System UI' : 'Calculator', w: 1080, h: 2400, keyboard: false, nodes, snap: p.snap }
    }
    phone.handlers['agent.act'] = (params, p) => (params.action === 'intent' ? { done: true, how: 'intent', to: { pkg: 'notion.id', app: 'Notion' }, screen: next(p) } : { done: true, how: 'node' })
    phone.handlers['agent.screen'] = (_, p) => next(p)
    phone.handlers['notif.list'] = () => ({ items: [{ key: 'n1', pkg: 'notion.id', appName: 'Notion', title: 'Added to Private', text: 'Findings', time: Date.now(), actions: [] }] })
    const out = textOf(await call('create_note', { text: 'findings', title: 'Findings' }))
    expect(out.split('\n')[0]).toBe('Wrote the note in Notion (notion.id) and saved it: [2] View "Done" was tapped and Notion closed its note screen, and Notion\'s notification says "Added to Private: Findings".')
    expect(phone.calls.filter((c) => c.t === 'agent.act' && c.params.action === 'tap').map((c) => c.params.i)).toEqual([2])
  })

  test('create_note never takes the notification shade for the note closing', async () => {
    const { phone, call } = setup()
    phone.handlers['apps.list'] = () => ({ apps: [{ pkg: 'notion.id', label: 'Notion' }] })
    const editor = [
      { i: 0, cls: 'View', b: [0, 0, 1080, 2400], depth: 0 },
      { i: 1, cls: 'EditText', text: 'Findings', b: [0, 200, 1080, 300], edit: true, click: true, depth: 1, parent: 0 },
    ]
    let first = true
    const next = (p: FakePhone) => {
      p.snap++
      const pkg = first ? 'notion.id' : 'com.android.systemui'
      first = false
      return { pkg, app: pkg === 'notion.id' ? 'Notion' : 'System UI', w: 1080, h: 2400, keyboard: false, nodes: editor, snap: p.snap }
    }
    phone.handlers['agent.act'] = (params, p) => ({ done: true, how: 'intent', to: { pkg: 'notion.id', app: 'Notion' }, screen: next(p) })
    phone.handlers['agent.screen'] = (_, p) => next(p)
    const out = textOf(await call('create_note', { text: 'findings', title: 'Findings' }))
    expect(out.split('\n')[0]).toBe(`Wrote the note in Notion (notion.id) but System UI stayed over Notion's note screen for ${NOTE_WAIT_MS / 1000} s, so the save isn't confirmed. Read the screen once it's gone, or open Notion to check.`)
  })

  test('create_note says so when the note never closes', async () => {
    const { phone, call } = setup()
    phone.handlers['apps.list'] = () => ({ apps: [{ pkg: 'com.google.android.keep', label: 'Keep Notes' }] })
    phone.pkg = 'com.google.android.keep'
    phone.app = 'Keep Notes'
    phone.handlers['agent.act'] = to('com.google.android.keep', 'Keep Notes')
    const out = textOf(await call('create_note', { text: 'x' }))
    expect(out.split('\n')[0]).toBe(
      `Wrote the note in Keep Notes (com.google.android.keep) but found no Done or Save to tap within ${NOTE_WAIT_MS / 1000} s. If the app keeps notes as they are typed, it is saved; otherwise tap its save control.`,
    )
  })

  test('create_note in do_steps saves before the next steps, and never taps a field that reads Done', async () => {
    const { phone, call } = setup()
    phone.handlers['apps.list'] = () => ({ apps: [{ pkg: 'notion.id', label: 'Notion' }] })
    const editor = [
      { i: 0, cls: 'View', b: [0, 0, 1080, 2400], click: true, depth: 0 },
      { i: 1, cls: 'EditText', text: 'Done', b: [0, 200, 1080, 300], edit: true, click: true, depth: 1, parent: 0 },
      { i: 2, cls: 'Button', text: 'Done', b: [900, 50, 1080, 150], click: true, depth: 1, parent: 0 },
    ]
    phone.pkg = 'notion.id'
    phone.app = 'Notion'
    phone.nodes = editor
    const batches: Record<string, unknown>[][] = []
    phone.handlers['agent.batch'] = (params, p) => {
      const steps = params.steps as Record<string, unknown>[]
      batches.push(steps)
      return { steps: steps.map(() => ({ done: true, how: 'node' })), screen: p.screen() }
    }
    phone.handlers['agent.act'] = (params, p) => {
      if (params.action === 'tap' && params.i === 2) Object.assign(p, { pkg: 'com.oneplus.calculator', app: 'Calculator', nodes: NODES })
      return { done: true, how: 'node' }
    }
    const out = textOf(await call('do_steps', { steps: [{ tool: 'create_note', title: 'Done', text: 'x' }, { tool: 'navigate', action: 'home' }] }))
    const lines = out.split('\n')
    expect(lines[0]).toBe('1. Wrote the note in Notion (notion.id) and saved it: [2] Button "Done" was tapped and Notion closed its note screen.')
    expect(lines[1]).toBe('2. Pressed home.')
    expect(batches.map((b) => b.map((step) => step.action))).toEqual([['intent'], ['nav']])
    expect(phone.calls.filter((c) => c.t === 'agent.act' && c.params.action === 'tap').map((c) => c.params.i)).toEqual([2])
  })

  test("create_note doesn't call a note saved while its screen stays open", async () => {
    const { phone, call } = setup()
    phone.handlers['apps.list'] = () => ({ apps: [{ pkg: 'notion.id', label: 'Notion' }] })
    phone.pkg = 'notion.id'
    phone.app = 'Notion'
    phone.nodes = [
      { i: 0, cls: 'View', b: [0, 0, 1080, 2400], click: true, depth: 0 },
      { i: 1, cls: 'EditText', text: 'x', b: [0, 200, 1080, 300], edit: true, click: true, depth: 1, parent: 0 },
      { i: 2, cls: 'Button', text: 'Done', b: [900, 50, 1080, 150], click: true, depth: 1, parent: 0 },
    ]
    phone.handlers['agent.act'] = (params, p) => {
      // Done hides itself, with no busy label, and the editor stays.
      if (params.action === 'tap') p.nodes = p.nodes.slice(0, 2)
      return params.action === 'intent' ? { done: true, how: 'intent', to: { pkg: 'notion.id', app: 'Notion' }, screen: p.screen() } : { done: true, how: 'node' }
    }
    const out = textOf(await call('create_note', { text: 'x' }))
    expect(out.split('\n')[0]).toBe(
      `Wrote the note in Notion (notion.id) and tapped [2] Button "Done", but Notion still shows its note screen after ${NOTE_WAIT_MS / 1000} s, so the save isn't confirmed. Read the screen to see whether it saved.`,
    )
  })

  test('a fresh calculator in do_steps is cleared before the keys are pressed', async () => {
    const { phone, call } = setup()
    phone.acts = ['fresh']
    phone.handlers['apps.list'] = () => ({ apps: [{ pkg: 'com.oneplus.calculator', label: 'Calculator' }] })
    const sum = [
      { i: 0, cls: 'FrameLayout', b: [0, 0, 1080, 2400], depth: 0 },
      { i: 1, cls: 'EditText', text: '847×293', b: [0, 300, 1080, 500], edit: true, click: true, depth: 1, parent: 0 },
      { i: 2, cls: 'Button', text: 'AC', desc: 'clear', b: [0, 1000, 270, 1200], click: true, depth: 1, parent: 0 },
      { i: 3, cls: 'Button', text: '8', b: [270, 1000, 540, 1200], click: true, depth: 1, parent: 0 },
      ...keypad(4, ['0', '1', '2', '3', '4', '5', '6', '7', '9']),
    ]
    const batches: Record<string, unknown>[][] = []
    phone.handlers['agent.batch'] = (params, p) => {
      const steps = params.steps as Record<string, unknown>[]
      batches.push(steps)
      if (steps[0]?.action === 'open') Object.assign(p, { pkg: 'com.oneplus.calculator', app: 'Calculator', nodes: sum })
      return { steps: steps.map(() => ({ done: true, how: 'node' })), screen: p.screen() }
    }
    phone.handlers['agent.act'] = (params, p) => {
      if (params.action === 'tap' && params.i === 2) p.nodes = [sum[0]!, { ...sum[1]!, text: '' }, ...sum.slice(2)]
      return { done: true, how: 'node' }
    }
    const out = textOf(await call('do_steps', { steps: [{ tool: 'open_app', app: 'Calculator', fresh: true }, { tool: 'tap', text: '8' }] }))
    expect(out.split('\n')[0]).toBe('1. Opened Calculator (com.oneplus.calculator) from its first screen. Its old sum survived the restart, so I pressed [2] Button "AC". It is clear now.')
    expect(batches.map((b) => b.map((step) => step.action))).toEqual([['open'], ['tap']])
  })

  test('a fresh calculator that kept its sum is cleared', async () => {
    const { phone, call } = setup()
    phone.acts = ['fresh']
    phone.handlers['apps.list'] = () => ({ apps: [{ pkg: 'com.oneplus.calculator', label: 'Calculator' }, { pkg: 'com.whatsapp', label: 'WhatsApp' }] })
    phone.pkg = 'com.oneplus.calculator'
    phone.app = 'Calculator'
    const sum = [
      { i: 0, cls: 'FrameLayout', b: [0, 0, 1080, 2400], depth: 0 },
      { i: 1, cls: 'EditText', text: '847×293', b: [0, 300, 1080, 500], edit: true, click: true, sel: true, depth: 1, parent: 0 },
      { i: 2, cls: 'TextView', text: '248,171', b: [0, 500, 1080, 600], depth: 1, parent: 0 },
      { i: 3, cls: 'Button', desc: 'Clear', b: [0, 1000, 270, 1200], click: true, depth: 1, parent: 0 },
      { i: 4, cls: 'Button', desc: 'Equals', b: [810, 2000, 1080, 2200], click: true, depth: 1, parent: 0 },
      ...keypad(5, ['0', '1', '2', '3', '4', '5', '6', '7', '8', '9']),
    ]
    phone.nodes = sum
    phone.handlers['agent.act'] = (params, p) => {
      if (params.action === 'tap' && params.i === 3) p.nodes = [sum[0]!, { ...sum[1]!, text: '' }, ...sum.slice(3)]
      return { done: true, how: 'node', screen: p.screen() }
    }
    const out = textOf(await call('open_app', { app: 'Calculator', fresh: true }))
    expect(out.split('\n')[0]).toBe('Opened Calculator (com.oneplus.calculator) from its first screen. Its old sum survived the restart, so I pressed [3] Button "Clear". It is clear now.')
    expect(phone.last('agent.act')?.params).toMatchObject({ action: 'tap', i: 3 })
    // Not fresh: the sum is kept, as the agent may want the old result.
    phone.nodes = sum
    const kept = textOf(await call('open_app', { app: 'Calculator' }))
    expect(kept.split('\n')[0]).toContain('It opened on old input: [1] holds "847×293"')
    expect(phone.calls.filter((c) => c.t === 'agent.act')).toHaveLength(1)
    // Another app that kept input through a fresh start is not touched, and fresh is not offered again.
    phone.pkg = 'com.whatsapp'
    const other = textOf(await call('open_app', { app: 'WhatsApp', fresh: true }))
    expect(other.split('\n')[0]).toBe('Opened WhatsApp (com.whatsapp) from its first screen. The app kept old input through the restart: [1] holds "847×293". type_text with element 1 replaces it.')
    expect(phone.calls.filter((c) => c.t === 'agent.act')).toHaveLength(1)
  })

  test("create_note doesn't call a note saved when its note screen never came up", async () => {
    const { phone, call } = setup()
    phone.handlers['apps.list'] = () => ({ apps: [{ pkg: 'notion.id', label: 'Notion' }] })
    // The share says Notion took it, but every read shows WhatsApp.
    phone.handlers['agent.act'] = to('notion.id', 'Notion')
    const out = textOf(await call('create_note', { text: 'x' }))
    expect(out.split('\n')[0]).toBe(
      `Wrote the note in Notion (notion.id) but Notion's note screen never came to the front within ${NOTE_WAIT_MS / 1000} s (the phone shows WhatsApp), so the note may not have been made. Read the screen, or open Notion to check.`,
    )
    expect(phone.calls.filter((c) => c.t === 'agent.act' && c.params.action === 'tap')).toHaveLength(0)
  })

  test("do_steps' create_note goes by the share's own screen, not an earlier read", async () => {
    const { phone, call } = setup()
    phone.handlers['apps.list'] = () => ({ apps: [{ pkg: 'notion.id', label: 'Notion' }] })
    // The batch's settled screen shows Notion; it has closed its note screen by the next read.
    phone.handlers['agent.batch'] = (params, p) => ({ steps: (params.steps as unknown[]).map(() => ({ done: true, how: 'intent' })), screen: { ...p.screen(), pkg: 'notion.id', app: 'Notion' } })
    const closed = textOf(await call('do_steps', { steps: [{ tool: 'create_note', text: 'x' }] }))
    expect(closed.split('\n')[0]).toBe('1. Wrote the note in Notion (notion.id) and Notion closed its note screen by itself, which most apps do once the note is kept.')
    // An earlier read showed Notion, but this share's batch came back on WhatsApp and Notion never shows.
    phone.pkg = 'notion.id'
    phone.app = 'Notion'
    await call('read_screen', {})
    phone.pkg = 'com.whatsapp'
    phone.app = 'WhatsApp'
    phone.handlers['agent.batch'] = (params, p) => ({ steps: (params.steps as unknown[]).map(() => ({ done: true, how: 'intent' })), screen: p.screen() })
    const never = textOf(await call('do_steps', { steps: [{ tool: 'create_note', text: 'x' }] }))
    expect(never.split('\n')[0]).toBe(
      `1. Wrote the note in Notion (notion.id) but Notion's note screen never came to the front within ${NOTE_WAIT_MS / 1000} s (the phone shows WhatsApp), so the note may not have been made. Read the screen, or open Notion to check.`,
    )
  })

  test('create_note counts the share landing on the notes app even when that screen was still empty', async () => {
    const { phone, call } = setup()
    phone.handlers['apps.list'] = () => ({ apps: [{ pkg: 'notion.id', label: 'Notion' }] })
    // Notion was still drawing when the share settled, and has closed its note screen by the read that fills it in.
    phone.handlers['agent.act'] = (_, p) => ({ done: true, how: 'intent', to: { pkg: 'notion.id', app: 'Notion' }, screen: { ...p.screen(), pkg: 'notion.id', app: 'Notion', nodes: [] } })
    const out = textOf(await call('create_note', { text: 'x' }))
    expect(out.split('\n')[0]).toBe('Wrote the note in Notion (notion.id) and Notion closed its note screen by itself, which most apps do once the note is kept.')
  })

  test('do_steps tells the phone which reads later steps still need, batches of fresh opens included', async () => {
    const { phone, call } = setup()
    phone.acts = ['fresh']
    phone.handlers['apps.list'] = () => ({ apps: [{ pkg: 'com.oneplus.calculator', label: 'Calculator' }, { pkg: 'com.whatsapp', label: 'WhatsApp' }] })
    await call('read_screen', {})
    const planned = phone.snap
    const keeps: unknown[] = []
    phone.handlers['agent.batch'] = (params, p) => {
      keeps.push(params.keep)
      return { steps: (params.steps as unknown[]).map(() => ({ done: true, how: 'node' })), screen: p.screen() }
    }
    const open = { tool: 'open_app', app: 'Calculator', fresh: true }
    await call('do_steps', { steps: [open, open, open, open, open, { tool: 'tap', element: 1 }] })
    expect(keeps).toEqual(Array.from({ length: 6 }, () => [planned]))
  })

  test('create_note taps Done when the note itself says Loading or Saving', async () => {
    const { phone, call } = setup()
    phone.handlers['apps.list'] = () => ({ apps: [{ pkg: 'notion.id', label: 'Notion' }] })
    phone.pkg = 'notion.id'
    phone.app = 'Notion'
    phone.nodes = [
      { i: 0, cls: 'View', b: [0, 0, 1080, 2400], click: true, depth: 0 },
      { i: 1, cls: 'EditText', text: 'Loading', b: [0, 200, 1080, 300], edit: true, click: true, depth: 1, parent: 0 },
      { i: 2, cls: 'TextView', text: 'Saving', b: [0, 300, 1080, 400], depth: 1, parent: 0 },
      { i: 3, cls: 'Button', text: 'Done', b: [900, 50, 1080, 150], click: true, depth: 1, parent: 0 },
    ]
    phone.handlers['agent.act'] = (params, p) => {
      if (params.action === 'tap' && params.i === 3) Object.assign(p, { pkg: 'com.whatsapp', app: 'WhatsApp', nodes: NODES })
      return params.action === 'intent' ? { done: true, how: 'intent', to: { pkg: 'notion.id', app: 'Notion' }, screen: p.screen() } : { done: true, how: 'node' }
    }
    const out = textOf(await call('create_note', { title: 'Loading', text: 'Saving' }))
    expect(out.split('\n')[0]).toBe('Wrote the note in Notion (notion.id) and saved it: [3] Button "Done" was tapped and Notion closed its note screen.')
  })

  test('Clear is pressed only in a calculator: by its package and a keypad on screen', async () => {
    expect(isKind('com.example.calcjournal', 'calculator')).toBe(false)
    expect(isKind('com.example.calculator2', 'calculator')).toBe(true)
    expect(isKind('org.example.mycalc', 'calculator')).toBe(true)
    expect(isKind('com.oneplus.calculator', 'calculator')).toBe(true)
    const { phone, call } = setup()
    phone.acts = ['fresh']
    phone.handlers['apps.list'] = () => ({ apps: [{ pkg: 'org.example.mycalc', label: 'My Calc' }] })
    phone.pkg = 'org.example.mycalc'
    phone.app = 'My Calc'
    // A calculator-like name, old input and a Clear button, but no keypad: nothing is tapped.
    phone.nodes = [
      { i: 0, cls: 'FrameLayout', b: [0, 0, 1080, 2400], depth: 0 },
      { i: 1, cls: 'EditText', text: 'draft', b: [0, 300, 1080, 500], edit: true, click: true, depth: 1, parent: 0 },
      { i: 2, cls: 'Button', text: 'Clear', b: [0, 1000, 270, 1200], click: true, depth: 1, parent: 0 },
    ]
    const out = textOf(await call('open_app', { app: 'My Calc', fresh: true }))
    expect(out.split('\n')[0]).toContain('The app kept old input through the restart')
    expect(phone.calls.filter((c) => c.t === 'agent.act')).toHaveLength(0)
  })

  test('open_settings about says the Android version from the phone', async () => {
    const { phone, call } = setup()
    phone.handlers['agent.start'] = (_, p) => ((p.sessionUp = true), { w: 1272, h: 2772, sdk: 36, release: '16', patch: '2026-11-01', maker: 'OnePlus', model: 'CPH2793', build: 'CPH2793_16.0.5.1300(EX01C20P01)' })
    phone.handlers['agent.act'] = to('com.android.settings', 'Settings')
    const out = textOf(await call('open_settings', { page: 'about' }))
    expect(out.split('\n')[0]).toBe('Opened the About phone page of Settings. The phone says: Android 16 (API 36), security patch 2026-11-01, OnePlus CPH2793, build CPH2793_16.0.5.1300(EX01C20P01).')
    expect(textOf(await call('open_settings', { page: 'wifi' })).split('\n')[0]).toBe('Opened the Wi-Fi page of Settings.')
  })

  test('open_settings and set_value', async () => {
    const { phone, call } = setup()
    phone.handlers['agent.act'] = (params, p) => ({ done: true, how: 'set', value: params.action === 'set' ? '5' : undefined, to: { pkg: 'com.android.settings', app: 'Settings' }, screen: p.screen() })
    const about = await call('open_settings', { page: 'about' })
    expect(phone.last('agent.act')?.params).toEqual({ agent: 'Claude Code', action: 'intent', kind: 'settings', page: 'about', settle: true })
    expect(textOf(about).split('\n')[0]).toBe('Opened the About phone page of Settings. The phone says: Android API 34.')
    expect((await call('open_settings', { page: 'security' })).isError).toBe(true)
    expect(textOf(await call('set_value', { value: '5' }))).toBe('Say which control to set: element (its number on the latest screen) or text (its words).')
    await call('read_screen')
    const set = await call('set_value', { element: 3, value: 5 })
    expect(phone.last('agent.act')?.params).toEqual({ agent: 'Claude Code', action: 'set', i: 3, snap: 2, value: '5', settle: true })
    expect(textOf(set).split('\n')[0]).toBe('Set [3] TextView "See you at 3" to "5".')
    await call('set_value', { text: 'Minutes', value: '30' })
    expect(phone.last('agent.act')?.params).toMatchObject({ action: 'set', text: 'Minutes', value: '30' })
  })

  test('do_steps takes swipes, set_value and the direct tools, up to 20', async () => {
    const { phone, call } = setup()
    phone.handlers['apps.list'] = () => ({ apps: [{ pkg: 'com.android.chrome', label: 'Chrome' }] })
    phone.handlers['agent.batch'] = (params, p) => ({
      steps: (params.steps as unknown[]).map((_, k) => (k === 1 ? { done: true, how: 'intent', to: { pkg: 'com.android.chrome', app: 'Chrome' } } : { done: true, how: 'node' })),
      screen: p.screen(),
    })
    await call('read_screen')
    const result = await call('do_steps', {
      steps: [
        { tool: 'swipe', x1: 540, y1: 1800, x2: 540, y2: 600 },
        { tool: 'open_link', url: 'https://example.com', new_tab: true },
        { tool: 'set_value', element: 3, value: '7' },
        { tool: 'set_timer', minutes: 5, show: false },
      ],
    })
    expect(result.isError).toBeUndefined()
    expect(phone.last('agent.batch')?.params.steps).toEqual([
      { action: 'swipe', x1: 540, y1: 1800, x2: 540, y2: 600, ms: 300 },
      { action: 'intent', kind: 'view', url: 'https://example.com/', new_tab: true },
      { action: 'set', i: 3, snap: 1, value: '7' },
      { action: 'intent', kind: 'timer', seconds: 300, show: false },
    ])
    expect(textOf(result).split('\n').slice(0, 4)).toEqual([
      '1. Swiped from 540,1800 to 540,600.',
      '2. Opened https://example.com/ in a new tab in Chrome (com.android.chrome).',
      '3. Set [3] TextView "See you at 3" to "7".',
      "4. Asked the phone to start a 5 min timer, but it isn't confirmed running: CalmOS on the phone is too old to report timers, and the screen shows no Pause. Read the screen before saying it started.",
    ])
    const twenty = await call('do_steps', { steps: Array.from({ length: MAX_STEPS }, () => ({ tool: 'press_key', key: 'tab' })) })
    expect(twenty.isError).toBeUndefined()
    expect(MAX_STEPS).toBe(20)
  })

  test('read_screen text_only gives just the words, and do_steps reads that way unless told not to', async () => {
    const { phone, call } = setup()
    const words = textOf(await call('read_screen', { text_only: true }))
    expect(words.split('\n')).toEqual(['App: WhatsApp (com.whatsapp) · keyboard open · words only', 'Mom', 'See you at 3', 'Send'])
    expect(words).not.toContain('[')
    // The agent saw no element numbers, so the next action sends the whole screen.
    expect(textOf(await call('tap', { element: 5 }))).toContain('[4] EditText')
    phone.handlers['apps.list'] = () => ({ apps: [{ pkg: 'com.google.android.apps.maps', label: 'Maps' }] })
    phone.handlers['agent.batch'] = (params, p) => ({ steps: (params.steps as unknown[]).map(() => ({ done: true, how: 'node' })), screen: p.screen() })
    const out = textOf(await call('do_steps', { steps: [{ tool: 'press_key', key: 'tab' }, { tool: 'read_screen' }] }))
    expect(out.split('\n')).toEqual(['1. Pressed tab.', '2. The screen says:', 'App: WhatsApp (com.whatsapp) · keyboard open · words only', 'Mom', 'See you at 3', 'Send'])
    const full = textOf(await call('do_steps', { steps: [{ tool: 'press_key', key: 'tab' }, { tool: 'read_screen', text_only: false }] }))
    expect(full).toContain('2. The screen now:')
    expect(full).toContain('[5] ImageButton desc="Send"')
  })

  test('do_steps gives each step its answer: a route, the results, the clipboard and the phone', async () => {
    const { phone, call } = setup()
    phone.handlers['apps.list'] = () => ({ apps: [{ pkg: 'com.google.android.apps.maps', label: 'Maps' }, { pkg: 'com.android.chrome', label: 'Chrome' }] })
    const route = [
      { i: 0, cls: 'FrameLayout', b: [0, 0, 1080, 2400], depth: 0 },
      { i: 1, cls: 'TextView', text: '22 min', b: [0, 1800, 300, 1900], depth: 2, parent: 0 },
      { i: 2, cls: 'TextView', text: '14 km', b: [300, 1800, 600, 1900], depth: 2, parent: 0 },
    ]
    let batch = 0
    phone.handlers['agent.batch'] = (params, p) => {
      batch++
      const steps = params.steps as Record<string, unknown>[]
      const url = String(steps[steps.length - 1]?.url ?? '')
      if (url.includes('/maps/dir/')) ((p.pkg = 'com.google.android.apps.maps'), (p.app = 'Maps'), (p.nodes = route))
      if (url.includes('google.com/search')) ((p.pkg = 'com.android.chrome'), (p.app = 'Chrome'), (p.nodes = results('tallest building in Japan')))
      return { steps: steps.map(() => ({ done: true, how: 'intent' })), screen: p.screen() }
    }
    const out = textOf(
      await call('do_steps', {
        steps: [
          { tool: 'directions', to: 'Airport' },
          { tool: 'web_search', query: 'tallest building in Japan', app: 'Chrome' },
          { tool: 'set_clipboard', text: 'Tokyo Skytree' },
          { tool: 'phone_status' },
        ],
      }),
    )
    const lines = out.split('\n')
    expect(lines[0]).toBe('1. Opened driving directions to "Airport" in Maps (com.google.android.apps.maps). Maps shows: 22 min · 14 km.')
    expect(lines[1]).toStartWith('2. Searched Google for "tallest building in Japan" in Chrome (com.android.chrome); the results have loaded. They say: Tokyo Skytree, 634 m · Result 1 · Result 2')
    expect(lines[2]).toBe('3. Put "Tokyo Skytree" on the phone’s clipboard.')
    expect(out).toContain('4. Phone status:\nPhone: Pixel 9, connected.')
    expect(phone.sent).toContainEqual({ t: 'clip.set', fields: { text: 'Tokyo Skytree' } })
    // Each step with a check ends its batch, so its answer is its own screen's.
    expect(batch).toBe(2)
    expect(out).toContain('App: Chrome')
  })

  test('phone_status gives the Android version and model', async () => {
    const { phone, call } = setup()
    phone.handlers['agent.start'] = (_, p) => ((p.sessionUp = true), { w: 1080, h: 2412, sdk: 36, typing: true, screenshot: true, release: '16', maker: 'OnePlus', model: 'CPH2661', build: 'CPH2661_16.0.0.400' })
    const text = textOf(await call('phone_status'))
    expect(text.split('\n').slice(0, 2)).toEqual(['Phone: Pixel 9, connected.', 'Android 16 (API 36), OnePlus CPH2661, build CPH2661_16.0.0.400.'])
    expect(text).toContain('Direct tools (set_timer, web_search, directions, create_note, set_value…): yes.')
    phone.session = {}
    phone.handlers['agent.start'] = (_, p) => ((p.sessionUp = true), { w: 1080, h: 2400, sdk: 34, release: '14', maker: 'samsung', model: 'SM-S918B', build: '' })
    expect(textOf(await call('phone_status')).split('\n')[1]).toBe('Android 14 (API 34), Samsung SM-S918B.')
    phone.session = {}
    phone.handlers['agent.start'] = (_, p) => ((p.sessionUp = true), { w: 1080, h: 2400, sdk: 34, release: '14', maker: 'Nothing', model: 'Nothing Phone (2)' })
    expect(textOf(await call('phone_status')).split('\n')[1]).toBe('Android 14 (API 34), Nothing Phone (2).')
  })

  test('descriptions steer agents to the fast path, and tools/list stays small', () => {
    const byName = new Map(toolList().map((t) => [t.name, t]))
    expect(byName.get('set_timer')!.description).toContain("instead of the Clock app's number wheels")
    expect(byName.get('web_search')!.description).toStartWith('Fastest way to look something up')
    expect(byName.get('phone_status')!.description).toContain('instead of opening Settings')
    expect(byName.get('set_clipboard')!.description).toContain('no need to long-press Copy')
    expect(byName.get('screenshot')!.description).toContain('never to read text, numbers or pickers')
    expect(byName.get('swipe')!.description).toContain('wheels, pickers and sliders: set_value')
    expect(byName.get('swipe')!.inputSchema.required).toBeUndefined()
    expect(byName.get('open_app')!.description).toContain('fresh: true')
    expect(byName.get('directions')!.description).toContain("not Maps' own screens")
    expect(byName.get('do_steps')!.description).toContain('Put a whole flow in one call')
    // The list and the instructions together stay as small as before these were added (31,749 + 6,061 characters),
    // plus about 1,500 for app_actions and run_app_action, 3,000 for draw_on_screen and clear_drawing,
    // and 250 for its spotlight, underline, strike, badge, tick and cross marks,
    // 250 for call's sim, set_volume's notches and draw_on_screen's clear_after, 900 for swipe's zoom and test_pointer,
    // and 800 for background runs (the background tool and open_app's background).
    expect(JSON.stringify({ tools: toolList() }).length).toBeLessThan(39_100)
    // Background runs add about 1,200 to the two together (the paragraph on them, the background tool, open_app's background).
    expect(JSON.stringify({ tools: toolList() }).length + INSTRUCTIONS.length).toBeLessThanOrEqual(45_100)
    for (const name of ['set_timer', 'set_alarm', 'web_search', 'search_in_app', 'directions', 'open_link', 'create_note', 'open_settings', 'set_value', 'set_clipboard', 'phone_status', 'do_steps', 'screenshot'])
      expect(INSTRUCTIONS).toContain(name)
    expect(INSTRUCTIONS).toContain("don't read_screen after one; go on from its answer")
    expect(INSTRUCTIONS).toContain('the Clock screen is fine')
  })
})

describe('apps by kind and known names', () => {
  const apps = parseApps([
    { pkg: 'com.google.android.apps.maps', label: 'Maps' },
    { pkg: 'com.notion.id', label: 'Notion' },
    { pkg: 'com.oneplus.calculator', label: 'Calculator' },
    { pkg: 'com.coloros.alarmclock', label: 'Clock' },
    { pkg: 'com.android.chrome', label: 'Chrome' },
    { pkg: 'com.android.vending', label: 'Google Play Store' },
    { pkg: 'com.example.mycalc', label: 'Sums' },
  ])

  test('"Google " and " app" are left out, and known names find their app', () => {
    expect(resolveApp(apps, 'Google Maps')).toEqual({ ok: true, app: { pkg: 'com.google.android.apps.maps', label: 'Maps' } })
    expect(resolveApp(apps, 'Maps app')).toEqual({ ok: true, app: { pkg: 'com.google.android.apps.maps', label: 'Maps' } })
    expect(resolveApp(apps, 'Google Chrome')).toEqual({ ok: true, app: { pkg: 'com.android.chrome', label: 'Chrome' } })
    expect(resolveApp(apps, 'Play Store')).toEqual({ ok: true, app: { pkg: 'com.android.vending', label: 'Google Play Store' } })
    expect(resolveApp(apps, 'calculator')).toEqual({ ok: true, app: { pkg: 'com.oneplus.calculator', label: 'Calculator' } })
    expect(resolveApp(apps, 'clock')).toEqual({ ok: true, app: { pkg: 'com.coloros.alarmclock', label: 'Clock' } })
  })

  test('a known name as given comes before the name without "Google ", and object keys are no names', () => {
    const two = parseApps([
      { pkg: 'com.other.maps', label: 'Maps' },
      { pkg: 'com.google.android.apps.maps', label: 'Navigation' },
    ])
    expect(resolveApp(two, 'Google Maps')).toEqual({ ok: true, app: { pkg: 'com.google.android.apps.maps', label: 'Navigation' } })
    expect(resolveApp(two, 'Maps')).toEqual({ ok: true, app: { pkg: 'com.other.maps', label: 'Maps' } })
    expect(resolveApp(two, 'constructor').ok).toBe(false)
    expect(knownPackage('constructor')).toBeUndefined()
  })

  test('a kind of app finds the installed one and says so', () => {
    expect(resolveApp(apps, 'Notes')).toEqual({ ok: true, app: { pkg: 'com.notion.id', label: 'Notion' }, note: `No app is called "Notes"; opened Notion (com.notion.id), the phone's notes app` })
    expect(resolveApp(apps, 'browser')).toMatchObject({ ok: true, app: { pkg: 'com.android.chrome' } })
    const calc = parseApps([{ pkg: 'com.example.mycalc', label: 'Sums' }])
    expect(resolveApp(calc, 'calculator')).toMatchObject({ ok: true, app: { pkg: 'com.example.mycalc' } })
  })

  test('open_app says when it opened another-named app', async () => {
    const { phone, call } = setup()
    phone.handlers['apps.list'] = () => ({ apps: [{ pkg: 'com.notion.id', label: 'Notion' }] })
    const result = await call('open_app', { app: 'Notes' })
    expect(phone.last('agent.open')?.params).toMatchObject({ pkg: 'com.notion.id' })
    expect(textOf(result).split('\n')[0]).toBe(`No app is called "Notes"; opened Notion (com.notion.id), the phone's notes app.`)
  })

  test('nothing found lists the closest names', () => {
    const typo = resolveApp(apps, 'Calculater')
    if (!typo.ok) expect(typo.error).toContain('Closest: Calculator (com.oneplus.calculator)')
    expect(typo.ok).toBe(false)
    const none = resolveApp(apps, 'Notoin')
    expect(none.ok).toBe(false)
    if (!none.ok) expect(none.error).toBe('No app on the phone matches "Notoin". Closest: Notion (com.notion.id). Call list_apps to see what is installed.')
  })
})

describe('ranges and pickers on screen', () => {
  test('rng shows as value= (min..max), pick as a picker flag, and neither merges into a row', () => {
    const screen = parseScreen({
      pkg: 'com.google.android.deskclock',
      app: 'Clock',
      w: 1080,
      h: 2400,
      nodes: [
        { i: 0, cls: 'LinearLayout', b: [0, 0, 1080, 600], click: true, depth: 0 },
        { i: 1, cls: 'NumberPicker', text: '14', rng: [0, 59, 14], pick: true, scroll: true, b: [0, 0, 300, 600], depth: 1, parent: 0 },
        { i: 2, cls: 'SeekBar', desc: 'Volume', rng: [0, 1, 0.5], b: [0, 700, 1080, 760], depth: 0 },
        { i: 3, cls: 'View', rng: ['a', 1, 2], b: [0, 800, 10, 810], depth: 0 },
        { i: 4, cls: 'TextView', text: 'Timer', b: [0, 900, 300, 960], depth: 0 },
      ],
      snap: 1,
    })!
    expect(screen.nodes[1].rng).toEqual([0, 59, 14])
    expect(screen.nodes[1].pick).toBe(true)
    expect(screen.nodes[3].rng).toBeUndefined()
    expect(renderScreen(screen).split('\n').slice(1)).toEqual([
      '[0] LinearLayout click',
      ' [1] NumberPicker "14" value=14 (0..59) box=0,0,300,600 scroll picker',
      '[2] SeekBar desc="Volume" value=0.5 (0..1) box=0,700,1080,760',
      '[4] "Timer"',
    ])
  })

  test('a small range keeps its values apart', () => {
    const screen = parseScreen({
      pkg: 'com.example',
      app: 'Example',
      w: 1080,
      h: 2400,
      nodes: [
        { i: 0, cls: 'SeekBar', rng: [0, 0.004, 0.001], b: [0, 700, 1080, 760], depth: 0 },
        { i: 1, cls: 'SeekBar', rng: [-1.5, 1000, 12.3456], b: [0, 800, 1080, 860], depth: 0 },
      ],
      snap: 1,
    })!
    expect(renderScreen(screen).split('\n').slice(1, 3)).toEqual([
      '[0] SeekBar value=0.001 (0..0.004) box=0,700,1080,760',
      '[1] SeekBar value=12.3456 (-1.5..1000) box=0,800,1080,860',
    ])
  })

  test('a slider moved by a hair still shows as changed', () => {
    const bar = (cur: number) =>
      parseScreen({ pkg: 'p', app: 'A', w: 1080, h: 2400, nodes: [{ i: 0, cls: 'SeekBar', rng: [0, 0.01, cur], b: [0, 700, 1080, 760], depth: 0 }], snap: 1 })!
    // What the phone sends: 32-bit floats widened to doubles.
    const before = { pkg: 'p', lines: screenLines(bar(Math.fround(0.001231))) }
    const changes = renderChanges(before, bar(Math.fround(0.001234)))!
    expect(changes).toContain('~ [0] SeekBar value=0.001234 (0..0.01)')
    expect(renderChanges(before, bar(Math.fround(0.001231)))).toContain('Nothing on screen changed.')
  })
})

describe('the link keeps every feature the tools need', () => {
  // The link drops any hello feature missing from FEATURES (link.ts), so a tool whose feature is missing there
  // always says the phone needs an update, even on a phone that has it. The fake phone above skips that filter.
  const kept = new Set<string>(FEATURES)

  test('every tool need, and every feature the MCP checks by name', () => {
    const checked = ['agent', 'agentWait', 'device', 'apps', 'links']
    const missing = [...toolNeeds(), ...checked].filter((f) => !kept.has(f))
    expect(missing).toEqual([])
    expect(toolNeeds()).toContain('agentDo')
  })

  test("every agent feature the phone lists", () => {
    const dir = join(import.meta.dir, '../../../app/src/main/java/com/vkpdeveloper/ftw/link')
    const names = ['LinkAgent.kt', 'AgentDo.kt', 'AgentInstall.kt', 'AgentWait.kt'].flatMap((file) =>
      [...readFileSync(join(dir, file), 'utf8').matchAll(/const val [A-Z_]*FEATURE = "([A-Za-z]+)"/g)].map((m) => m[1]),
    )
    expect(names).toEqual(expect.arrayContaining(['agent', 'agentDo', 'agentInstall', 'agentWait', 'agentHandoff']))
    expect(names.filter((f) => !kept.has(f))).toEqual([])
  })
})

describe('fewer calls for a multi-app run', () => {
  const textOf = (result: ToolResult) => result.content.map((c) => (c.type === 'text' ? c.text : '')).join('')

  test('names agents reach for are taken for the tool’s own', async () => {
    const { phone, call } = setup()
    await call('open_settings', { section: 'About phone' })
    expect(phone.last('agent.act')?.params).toMatchObject({ action: 'intent', kind: 'settings', page: 'about' })
    await call('navigate', { key: 'back' })
    expect(phone.last('agent.act')?.params).toMatchObject({ action: 'nav', nav: 'back' })
    await call('open_app', { name: 'WhatsApp' })
    expect(phone.last('agent.open')?.params).toMatchObject({ pkg: 'com.whatsapp' })
    await call('scroll', { dir: 'Down' })
    expect(phone.last('agent.act')?.params).toMatchObject({ action: 'scroll', direction: 'down' })
    await call('swipe', { direction: 'left', durationMs: 200 })
    expect(phone.last('agent.act')?.params).toMatchObject({ action: 'swipe', ms: 200 })
    // A name the tool takes wins over an alias, and a name nobody uses is still refused.
    await call('open_app', { app: 'Settings', name: 'WhatsApp' })
    expect(phone.last('agent.open')?.params).toMatchObject({ pkg: 'com.android.settings' })
    expect(textOf(await call('tap', { element: 1, colour: 'red' }))).toStartWith('Unknown argument "colour".')
    expect(textOf(await call('open_settings', {}))).toStartWith('Say which page: about, wifi')
  })

  test('swipe takes a direction across the screen or an element', async () => {
    const { phone, call } = setup()
    await call('read_screen')
    expect(textOf(await call('swipe', { direction: 'up' }))).toStartWith('Swiped up.')
    expect(phone.last('agent.act')?.params).toMatchObject({ action: 'swipe', x1: 540, y1: 1680, x2: 540, y2: 720, ms: 300 })
    await call('swipe', { direction: 'right', element: 2 })
    expect(phone.last('agent.act')?.params).toMatchObject({ x1: 324, y1: 1150, x2: 756, y2: 1150 })
    expect(textOf(await call('swipe', {}))).toBe('Give direction (up, down, left or right), or x1, y1, x2 and y2.')
    expect(textOf(await call('swipe', { element: 2 }))).toBe('Give direction with element: up, down, left or right.')
  })

  test('type_text finds its field by its words or hint, and old elements by theirs', async () => {
    const { phone, call } = setup()
    await call('read_screen')
    expect(textOf(await call('type_text', { into: 'Message', text: 'hi' }))).toStartWith('Typed "hi" into [4] EditText')
    expect(phone.last('agent.act')?.params).toMatchObject({ action: 'type', i: 4, text: 'hi' })
    await call('scroll', { direction: 'down', text: 'See you' })
    expect(phone.last('agent.act')?.params).toMatchObject({ action: 'scroll', text: 'See you' })
    // The screen moves on: [5] is gone, so the number from the screen before is found again by its words, now [6].
    phone.nodes = [...NODES.filter((node) => node.i !== 5), { ...NODES[5]!, i: 6 }]
    await call('read_screen')
    expect(textOf(await call('tap', { element: 5 }))).toStartWith('Tapped [6] ImageButton "Send"')
    expect(phone.last('agent.act')?.params).toMatchObject({ action: 'tap', i: 6 })
    expect(textOf(await call('tap', { element: 9 }))).toStartWith('There is no element [9]')
  })

  test('a phone that takes into and was gets them, in do_steps too', async () => {
    const phone = new FakePhone()
    phone.acts = ['into', 'was', 'fresh']
    const { call } = setup(phone)
    await call('read_screen')
    await call('tap', { element: 1 })
    expect(phone.last('agent.act')?.params).toMatchObject({ i: 1, was: 'Mom' })
    await call('do_steps', { steps: [{ tool: 'open_app', app: 'Settings', fresh: true }, { tool: 'type_text', into: 'Search settings', text: 'version' }] })
    expect(phone.last('agent.batch')?.params.steps).toEqual([
      { action: 'open', pkg: 'com.android.settings', fresh: true },
      { action: 'type', into: 'Search settings', text: 'version', replace: true, submit: false },
    ])
  })

  test('on an older phone, typing into a field by its words taps it first, and do_steps reports it as one step', async () => {
    const { phone, call } = setup()
    await call('read_screen')
    const out = textOf(await call('do_steps', { steps: [{ tool: 'tap', text: 'Mom' }, { tool: 'type_text', into: 'Search', text: 'x', submit: true }, { tool: 'long_press', text: 'Mom' }, { tool: 'back' }] }))
    expect(phone.last('agent.batch')?.params.steps).toEqual([
      { action: 'tap', text: 'Mom' },
      { action: 'tap', text: 'Search' },
      { action: 'type', text: 'x', replace: true, submit: true },
      { action: 'long_press', text: 'Mom' },
      { action: 'nav', nav: 'back' },
    ])
    expect(out).toContain('2. Typed "x" into the field matching "Search" and pressed Enter.')
    expect(out).toContain('4. Pressed back.')
  })

  test('open_app can start an app afresh, and says when it opened on old input', async () => {
    const { phone, call } = setup()
    phone.nodes = [...NODES.slice(0, 4), { ...NODES[4], text: '847×293' }]
    const old = textOf(await call('open_app', { app: 'WhatsApp', fresh: true }))
    expect(phone.last('agent.open')?.params).toMatchObject({ pkg: 'com.whatsapp', fresh: true })
    expect(old.split('\n')[0]).toBe(
      `Opened WhatsApp (com.whatsapp). CalmOS on this phone can't restart apps yet, so it may show what was left there. It opened on old input: [4] holds "847×293". type_text with element 4 replaces it.`,
    )
    expect(textOf(await call('open_app', { app: 'WhatsApp' })).split('\n')[0]).toBe(
      'Opened WhatsApp (com.whatsapp). It opened on old input: [4] holds "847×293". type_text with element 4 replaces it, or open_app again with fresh: true.',
    )
    phone.acts = ['fresh']
    phone.nodes = NODES
    const { call: again } = setup(phone)
    expect(textOf(await again('open_app', { app: 'WhatsApp', fresh: true })).split('\n')[0]).toBe('Opened WhatsApp (com.whatsapp) from its first screen.')
  })

  test('an empty screen after an action is read again', async () => {
    const { phone, call } = setup()
    phone.handlers['agent.act'] = () => ({ done: true, how: 'node', screen: { pkg: 'com.android.settings', app: 'Settings', w: 1080, h: 2400, nodes: [], snap: 99 } })
    const out = textOf(await call('tap', { x: 10, y: 10 }))
    expect(phone.types()).toEqual(['agent.act', 'agent.screen'])
    expect(out).toContain('6 elements')
  })

  test('open_link without an intent, and routes, return the page once it shows', async () => {
    const { phone, call } = setup()
    phone.features = phone.features.filter((f) => f !== 'agentDo')
    await call('read_screen')
    phone.pkg = 'com.android.chrome'
    phone.app = 'Chrome'
    const out = textOf(await call('open_link', { url: 'https://example.com/a' }))
    expect(out).toStartWith('Opened https://example.com/a.\n\nApp: Chrome (com.android.chrome)')
    // A route: Maps is read again until the distance shows.
    phone.features.push('agentDo')
    let reads = 0
    phone.handlers['agent.screen'] = (_, p) => {
      reads++
      return { ...p.screen(), pkg: 'com.google.android.apps.maps', nodes: reads < 2 ? NODES.slice(0, 2) : [...NODES.slice(0, 2), { i: 2, cls: 'TextView', text: '992 km', b: [0, 300, 500, 400], depth: 1, parent: 0 }] }
    }
    const route = textOf(await call('directions', { to: 'Mumbai', from: 'Bengaluru' }))
    expect(route).toStartWith('Opened driving directions from "Bengaluru" to "Mumbai" in the phone.')
    expect(route).toContain('"992 km"')
  })

  test("Enter that a browser's address bar doesn't take opens what was typed directly", async () => {
    const { phone, call } = setup()
    phone.pkg = 'com.android.chrome'
    phone.app = 'Chrome'
    phone.nodes = [NODES[0], { i: 1, cls: 'EditText', text: 'google.com', id: 'com.android.chrome:id/url_bar', b: [0, 100, 1080, 200], edit: true, click: true, depth: 1, parent: 0 }]
    await call('read_screen')
    phone.handlers['agent.act'] = (params, p) => {
      if (params.action === 'type') throw new PhoneErr('failed', "The field didn't take Enter")
      return { done: true, how: 'intent', screen: p.screen() }
    }
    const out = textOf(await call('type_text', { element: 1, text: 'tallest building in Japan', submit: true }))
    expect(out).toStartWith("The address bar didn't take Enter, so opened https://www.google.com/search?q=tallest%20building%20in%20Japan directly.")
    expect(phone.last('agent.act')?.params).toMatchObject({ action: 'intent', kind: 'view', pkg: 'com.android.chrome' })
    // It took Enter but still holds the words, focused: the same.
    phone.handlers['agent.act'] = (params, p) => {
      if (params.action === 'type') p.nodes = [NODES[0], { ...(p.nodes[1] as object), text: 'example.com', focus: true } as Record<string, unknown>]
      return { done: true, how: 'node', screen: p.screen() }
    }
    expect(textOf(await call('type_text', { element: 1, text: 'example.com', submit: true }))).toStartWith("The address bar didn't take Enter, so opened https://example.com directly.")
  })

  test('set_value on a phone that cannot step a wheel drags it a few rows at a time', async () => {
    const phone = new FakePhone()
    phone.features = phone.features.filter((f) => f !== 'agentDo')
    let value = 15
    const wheel = () => [
      NODES[0],
      { i: 1, cls: 'NumberPicker', desc: 'minutes', b: [400, 1000, 700, 1600], pick: true, depth: 1, parent: 0 },
      ...[-2, -1, 0, 1, 2].map((d, k) => ({ i: 2 + k, cls: 'TextView', text: String(value + d).padStart(2, '0'), b: [400, 1000 + k * 120, 700, 1120 + k * 120], depth: 2, parent: 1 })),
    ]
    phone.nodes = wheel()
    phone.handlers['agent.batch'] = (params, p) => {
      const step = (params.steps as Record<string, number>[])[0]!
      // A finger moving up a row's height turns the wheel one value up.
      value += Math.round((step.y1! - step.y2!) / 120)
      p.nodes = wheel()
      return { steps: [{ done: true, how: 'gesture' }] }
    }
    const { call } = setup(phone)
    await call('read_screen')
    const out = textOf(await call('set_value', { element: 1, value: '5' }))
    expect(out).toStartWith('Set [1] NumberPicker "minutes" to "5" by dragging it.')
    expect(value).toBe(5)
    expect(phone.types().filter((t) => t === 'agent.batch').length).toBeLessThanOrEqual(5)
  })

  /** Chrome with its address bar focused, holding [text], and a link under it. */
  function chrome(phone: FakePhone, text: string) {
    phone.pkg = 'com.android.chrome'
    phone.app = 'Chrome'
    phone.nodes = [
      NODES[0]!,
      { i: 1, cls: 'EditText', text, id: 'com.android.chrome:id/url_bar', b: [0, 100, 1080, 200], edit: true, click: true, focus: true, depth: 1, parent: 0 },
      { i: 2, cls: 'TextView', text: 'Results', b: [0, 300, 1080, 400], click: true, depth: 1, parent: 0 },
    ]
  }

  /** A batch that types as the phone does (after what the bar held, with replace false) and stops at an Enter the bar refuses. */
  function refuseEnter(phone: FakePhone): Record<string, unknown>[][] {
    const batches: Record<string, unknown>[][] = []
    phone.handlers['agent.batch'] = (params, p) => {
      const steps = params.steps as Record<string, unknown>[]
      batches.push(steps)
      const results: Record<string, unknown>[] = []
      for (const step of steps) {
        if (step.action === 'type') {
          const bar = p.nodes[1] as Record<string, unknown>
          p.nodes = [p.nodes[0]!, { ...bar, text: step.replace === false ? `${bar.text}${step.text}` : step.text }, p.nodes[2]!]
          if (step.submit) {
            results.push({ error: "The field didn't take Enter", code: 'failed' })
            break
          }
        }
        results.push({ done: true, how: 'node' })
      }
      return { steps: results, screen: p.screen() }
    }
    phone.handlers['agent.act'] = (_, p) => ({ done: true, how: 'intent', screen: p.screen() })
    return batches
  }

  test("do_steps: Enter an address bar refuses opens what was typed, and the steps after it still run", async () => {
    const { phone, call } = setup()
    chrome(phone, 'google.com')
    await call('read_screen')
    const batches = refuseEnter(phone)
    const result = await call('do_steps', { steps: [{ tool: 'tap', element: 1 }, { tool: 'type_text', element: 1, text: 'tallest building in Japan', submit: true }, { tool: 'tap', text: 'Results' }] })
    const out = textOf(result)
    expect(result.isError).toBeUndefined()
    expect(out.split('\n').slice(0, 3)).toEqual([
      '1. Tapped [1] EditText "google.com".',
      "2. The address bar didn't take Enter, so opened https://www.google.com/search?q=tallest%20building%20in%20Japan directly.",
      '3. Tapped the element matching "Results".',
    ])
    expect(batches.map((steps) => steps.map((step) => step.action))).toEqual([['tap', 'type', 'tap'], ['tap']])
    expect(phone.last('agent.act')?.params).toMatchObject({ action: 'intent', kind: 'view', pkg: 'com.android.chrome' })
    // As the last step, its answer ends with the page it opened, and nothing is left unrun.
    chrome(phone, 'google.com')
    await call('read_screen')
    const last = await call('do_steps', { steps: [{ tool: 'type_text', element: 1, text: 'example.com', submit: true }] })
    expect(last.isError).toBeUndefined()
    expect(textOf(last)).toStartWith("1. The address bar didn't take Enter, so opened https://example.com directly.\n\n")
    // Any other failure still stops the run.
    phone.handlers['agent.batch'] = (params, p) => ({ steps: [{ error: 'No element matches "Nope"', code: 'failed' }], screen: p.screen() })
    const stopped = await call('do_steps', { steps: [{ tool: 'tap', text: 'Nope' }, { tool: 'back' }] })
    expect(stopped.isError).toBe(true)
    expect(textOf(stopped)).toContain('Step 2 was not run.')
  })

  test('with replace false, Enter an address bar refuses opens the whole address, not only the part added', async () => {
    const { phone, call } = setup()
    chrome(phone, 'example.com')
    await call('read_screen')
    phone.handlers['agent.act'] = (params, p) => {
      if (params.action === 'type') {
        p.nodes = [p.nodes[0]!, { ...(p.nodes[1] as object), text: `example.com${params.text}` }, p.nodes[2]!]
        throw new PhoneErr('failed', "The field didn't take Enter")
      }
      return { done: true, how: 'intent', screen: p.screen() }
    }
    expect(textOf(await call('type_text', { element: 1, text: '/docs', replace: false, submit: true }))).toStartWith("The address bar didn't take Enter, so opened https://example.com/docs directly.")
    expect(phone.last('agent.act')?.params).toMatchObject({ action: 'intent', url: 'https://example.com/docs' })
    // The same in do_steps.
    chrome(phone, 'example.com')
    await call('read_screen')
    refuseEnter(phone)
    expect(textOf(await call('do_steps', { steps: [{ tool: 'type_text', element: 1, text: '/news', replace: false, submit: true }] }))).toStartWith(
      "1. The address bar didn't take Enter, so opened https://example.com/news directly.",
    )
  })

  test('Enter an address bar refuses opens links with a query, a fragment or a port as links, and words as a search', async () => {
    const { phone, call } = setup()
    for (const [typed, url] of [
      ['https://example.com?token=abc', 'https://example.com?token=abc'],
      ['https://example.com#section', 'https://example.com#section'],
      ['http://localhost:3000', 'http://localhost:3000'],
      ['localhost:3000/app', 'http://localhost:3000/app'],
      ['example.com?q=1', 'https://example.com?q=1'],
      ['news.example.co.uk/a/b', 'https://news.example.co.uk/a/b'],
      ['what is 2+2', 'https://www.google.com/search?q=what%20is%202%2B2'],
    ]) {
      chrome(phone, 'google.com')
      await call('read_screen')
      phone.handlers['agent.act'] = (params, p) => {
        if (params.action === 'type') throw new PhoneErr('failed', "The field didn't take Enter")
        return { done: true, how: 'intent', screen: p.screen() }
      }
      await call('type_text', { element: 1, text: typed, submit: true })
      expect(phone.last('agent.act')?.params.url).toBe(url)
    }
  })

  test('an old element number is found again only by exactly its words, on one element alone', async () => {
    const { phone, call } = setup()
    const moved = async (nodes: Record<string, unknown>[]) => {
      phone.nodes = NODES
      await call('read_screen')
      phone.nodes = nodes
      await call('read_screen')
      const before = phone.calls.length
      const out = textOf(await call('tap', { element: 1 }))
      return { out, sent: phone.calls.slice(before).find((c) => c.t === 'agent.act')?.params }
    }
    const mom = (i: number, text = 'Mom') => ({ i, cls: 'TextView', text, b: [100, 100 * i, 500, 100 * i + 80], click: true, depth: 1, parent: 0 })
    // "Mom" is gone and only "Mom work" shows: not pressed.
    const loose = await moved([NODES[0]!, mom(6, 'Mom work')])
    expect(loose.out).toStartWith('There is no element [1]')
    expect(loose.sent).toBeUndefined()
    // Two of "Mom": neither is guessed.
    const twice = await moved([NODES[0]!, mom(6), mom(7)])
    expect(twice.out).toStartWith('There is no element [1]')
    expect(twice.sent).toBeUndefined()
    // One "Mom", beside a "Mom work": that one, by its number.
    const once = await moved([NODES[0]!, mom(6, 'Mom work'), mom(7, 'mom ')])
    expect(once.sent).toMatchObject({ action: 'tap', i: 7 })
    // In a later step of do_steps the screen then isn't known here: a phone that checks the words itself gets them, else it is refused.
    phone.nodes = NODES
    await call('read_screen')
    phone.nodes = [NODES[0]!, mom(6, 'Mom work')]
    await call('read_screen')
    const old = textOf(await call('do_steps', { steps: [{ tool: 'back' }, { tool: 'tap', element: 1 }] }))
    expect(old).toStartWith('Step 2 (tap): There is no element [1]')
    phone.acts = ['was']
    const { call: again, state } = setup(phone)
    phone.nodes = NODES
    await again('read_screen')
    phone.nodes = [NODES[0]!, mom(6, 'Mom work')]
    await again('read_screen')
    const [first, latest] = [state.prevSnap, state.snap]
    expect(first).not.toBe(latest)
    await again('do_steps', { steps: [{ tool: 'back' }, { tool: 'tap', element: 1 }] })
    expect((phone.last('agent.batch')?.params.steps as unknown[])[1]).toEqual({ action: 'tap', i: 1, snap: first, was: 'Mom' })
  })

  test('do_steps splits into batches the phone takes when taps on fields go first, and still stops at the first failure', async () => {
    const { phone, call } = setup()
    await call('read_screen')
    // 20 steps, 12 typing into a field by its words: a phone without into gets a tap first for 11 of them, 31 steps in all.
    const steps = Array.from({ length: MAX_STEPS }, (_, k) => (k % 5 < 3 ? { tool: 'type_text', into: 'Message', text: `t${k}` } : { tool: 'tap', text: 'Mom' }))
    const result = await call('do_steps', { steps })
    expect(result.isError).toBeUndefined()
    const sizes = phone.calls.filter((c) => c.t === 'agent.batch').map((c) => (c.params.steps as unknown[]).length)
    expect(sizes.every((n) => n <= MAX_STEPS)).toBe(true)
    expect(sizes.reduce((a, b) => a + b, 0)).toBe(31)
    expect(sizes.length).toBe(2)
    const lines = textOf(result).split('\n')
    expect(lines[19]).toBe('20. Tapped the element matching "Mom".')
    expect(lines[2]).toBe('3. Typed "t2" into the field matching "Message".')
    // A step that fails in the first batch: the second is never sent.
    const before = phone.calls.length
    phone.handlers['agent.batch'] = (params, p) => ({ steps: [{ done: true, how: 'node' }, { error: 'No element matches "Message"', code: 'failed' }], screen: p.screen() })
    const stopped = await call('do_steps', { steps })
    expect(stopped.isError).toBe(true)
    expect(phone.calls.slice(before).filter((c) => c.t === 'agent.batch').length).toBe(1)
    expect(textOf(stopped)).toContain('Steps 3 to 20 were not run.')
  })

  test('set_value by drags turns back from the end of a wheel that does not wrap, and learns nothing from a wrap', async () => {
    /** A wheel from 0 to 59 showing [value] and two rows each side, going round when [wraps]; a finger moving up a row's height adds one. */
    const run = async (start: number, want: number, wraps: boolean) => {
      const phone = new FakePhone()
      phone.features = phone.features.filter((f) => f !== 'agentDo')
      let value = start
      const wheel = () => [
        NODES[0]!,
        { i: 1, cls: 'NumberPicker', desc: 'minutes', b: [400, 1000, 700, 1600], pick: true, depth: 1, parent: 0 },
        ...[-2, -1, 0, 1, 2].flatMap((d, k) => {
          const v = wraps ? (value + d + 60) % 60 : value + d
          return v < 0 || v > 59 ? [] : [{ i: 2 + k, cls: 'TextView', text: String(v).padStart(2, '0'), b: [400, 1000 + k * 120, 700, 1120 + k * 120], depth: 2, parent: 1 }]
        }),
      ]
      phone.nodes = wheel()
      phone.handlers['agent.batch'] = (params, p) => {
        const step = (params.steps as Record<string, number>[])[0]!
        const next = value + Math.round((step.y1! - step.y2!) / 120)
        value = wraps ? (next + 60) % 60 : Math.max(0, Math.min(59, next))
        p.nodes = wheel()
        return { steps: [{ done: true, how: 'gesture' }] }
      }
      const { call } = setup(phone)
      await call('read_screen')
      const out = textOf(await call('set_value', { element: 1, value: String(want) }))
      return { out, value, drags: phone.types().filter((t) => t === 'agent.batch').length }
    }
    // At 59, the first drag up can't move it: the next goes down.
    const end = await run(59, 50, false)
    expect(end.out).toStartWith('Set [1] NumberPicker "minutes" to "50" by dragging it.')
    expect(end.value).toBe(50)
    expect(end.drags).toBeLessThanOrEqual(6)
    // At 59 on a wheel that wraps, the first drag up jumps to 00: no row size from that, so it goes on up to 03.
    const round = await run(59, 3, true)
    expect(round.out).toStartWith('Set [1] NumberPicker "minutes" to "3" by dragging it.')
    expect(round.value).toBe(3)
    expect(round.drags).toBeLessThanOrEqual(5)
  })

  test('set_value by drags counts the last permitted drag when it reaches the value', async () => {
    // 0 to 45 with five rows shown and one value a row: a one-row drag to learn the wheel, then eleven of four rows, the last of the twelve landing on 45.
    const phone = new FakePhone()
    phone.features = phone.features.filter((f) => f !== 'agentDo')
    let value = 0
    const wheel = () => [
      NODES[0]!,
      { i: 1, cls: 'NumberPicker', desc: 'minutes', b: [400, 1000, 700, 1600], pick: true, depth: 1, parent: 0 },
      ...[-2, -1, 0, 1, 2].map((d, k) => ({ i: 2 + k, cls: 'TextView', text: String(value + d), b: [400, 1000 + k * 120, 700, 1120 + k * 120], depth: 2, parent: 1 })),
    ]
    phone.nodes = wheel()
    phone.handlers['agent.batch'] = (params, p) => {
      const step = (params.steps as Record<string, number>[])[0]!
      value += Math.round((step.y1! - step.y2!) / 120)
      p.nodes = wheel()
      return { steps: [{ done: true, how: 'gesture' }] }
    }
    const { call } = setup(phone)
    await call('read_screen')
    const result = await call('set_value', { element: 1, value: '45' })
    expect(value).toBe(45)
    expect(phone.types().filter((t) => t === 'agent.batch').length).toBe(12)
    expect(result.isError).toBeUndefined()
    expect(textOf(result)).toStartWith('Set [1] NumberPicker "minutes" to "45" by dragging it.')
  })
})

describe('app actions', () => {
  const MAPS = 'com.google.android.apps.maps'
  const apps = () => ({ apps: [{ pkg: MAPS, label: 'Maps' }, { pkg: 'com.whatsapp', label: 'WhatsApp' }, { pkg: 'com.phonepe.app', label: 'PhonePe' }] })

  test('app_actions lists each app\'s actions with their params, in one request', async () => {
    const { phone, call } = setup()
    phone.acts = ['appActions']
    phone.handlers['apps.list'] = apps
    phone.handlers['agent.actions'] = () => ({
      apps: [
        {
          pkg: MAPS,
          app: 'Maps',
          shortcuts: 'home',
          actions: [
            { id: 'r.navigate', label: 'Start navigation', kind: 'recipe', params: [{ name: 'to', about: 'Place or address', required: true }, { name: 'mode', about: 'drive, walk, bike or two_wheeler' }] },
            { id: 'c.actions.intent.GET_THING', label: 'Search in the app', kind: 'capability', params: [{ name: 'thing.name', required: true }], unverified: true },
          ],
        },
        { pkg: 'com.phonepe.app', app: 'PhonePe', allowed: false, why: 'payment apps stay with the person' },
      ],
    })
    const result = await call('app_actions', { apps: ['maps', 'phonepe'], query: 'nav' })
    expect(result.isError).toBeUndefined()
    expect(phone.last('agent.actions')?.params).toEqual({ agent: 'Claude Code', pkgs: [MAPS, 'com.phonepe.app'], query: 'nav' })
    expect(textOf(result)).toBe(
      [
        `Maps (${MAPS}):`,
        '- r.navigate(to [Place or address], mode? [drive, walk, bike or two_wheeler]): Start navigation',
        '- c.actions.intent.GET_THING(thing.name): Search in the app (unverified)',
        'PhonePe (com.phonepe.app): payment apps stay with the person.',
        'Run one with run_app_action {app, id, params}.',
        "App shortcuts need CalmOS as the phone's home app; ask the person if you need them.",
      ].join('\n'),
    )
    expect(textOf(await call('app_actions', { apps: ' , ' }))).toBe('Say which apps, such as "maps, whatsapp".')
    expect(textOf(await call('app_actions', { apps: 'a, b, c, d, e, f' }))).toBe('Ask about at most 5 apps at once.')
  })

  test('run_app_action starts the action, and do_steps takes it as a step', async () => {
    const { phone, call } = setup()
    phone.acts = ['appActions']
    phone.handlers['apps.list'] = apps
    phone.handlers['agent.act'] = (_, p) => ({ done: true, how: 'intent', to: { pkg: MAPS, app: 'Maps' }, screen: p.screen() })
    const result = await call('run_app_action', { app: 'maps', id: 'r.navigate', params: '{"to": "Home", "mode": "walk"}' })
    expect(result.isError).toBeUndefined()
    expect(phone.last('agent.act')?.params).toMatchObject({ action: 'app_action', pkg: MAPS, action_id: 'r.navigate', params: { to: 'Home', mode: 'walk' } })
    expect(textOf(result).split('\n')[0]).toStartWith(`Started r.navigate in Maps (${MAPS})`)
    const steps = await call('do_steps', { steps: [{ tool: 'run_app_action', app: 'whatsapp', id: 'r.chat', params: { phone: '+91 98765 43210', text: 'Hi' } }] })
    expect(steps.isError).toBeUndefined()
    expect(phone.last('agent.batch')?.params.steps).toEqual([{ action: 'app_action', pkg: 'com.whatsapp', action_id: 'r.chat', id: 'r.chat', params: { phone: '+91 98765 43210', text: 'Hi' } }])
  })

  test('a phone without app actions says to update, and open_app points to them when the app has some', async () => {
    const { phone, call } = setup()
    phone.handlers['apps.list'] = apps
    expect(textOf(await call('app_actions', { apps: 'maps' }))).toStartWith('app_actions needs a newer CalmOS on the phone: ask the person to update it. Until then, open_app the app and use its screens.')
    expect(textOf(await call('run_app_action', { app: 'maps', id: 'r.navigate' }))).toStartWith('run_app_action needs a newer CalmOS on the phone')
    expect(phone.types()).not.toContain('agent.actions')
    phone.handlers['agent.open'] = (_, p) => ({ done: true, actions: 3, screen: p.screen() })
    expect(textOf(await call('open_app', { app: 'maps' })).split('\n')[0]).toBe(`Opened Maps (${MAPS}). Maps has 3 app actions: app_actions lists them.`)
  })
})

describe('drawing on the screen', () => {
  function drawer() {
    const setUp = setup()
    setUp.phone.acts = ['was', 'draw', 'draw2']
    setUp.phone.handlers['agent.draw'] = (params) => ({ done: true, drawn: Array.isArray(params.marks) ? params.marks.length : 0 })
    return setUp
  }

  test('marks go as an element is tapped, or in screen pixels, with only the fields given', async () => {
    const { phone, call } = drawer()
    await call('read_screen')
    const result = await call('draw_on_screen', {
      marks: [
        { kind: 'circle', element: 5, color: 'Red', id: 'send' },
        { kind: 'text', text: '5 + 5 = 10', x: 100, y: 400, size: 64, id: 'sum' },
        { kind: 'path', points: [[10, 20], [30, 40]], width: 4, color: '#00AAFF' },
      ],
      clear: true,
    })
    expect(result.isError).toBeUndefined()
    expect(textOf(result)).toBe('Drew 3 marks. They stay until clear_drawing or your next action on the phone.')
    expect(phone.last('agent.draw')).toEqual({
      t: 'agent.draw',
      params: {
        agent: 'Claude Code',
        clear: true,
        marks: [
          { kind: 'circle', i: 5, snap: 1, was: 'Send', id: 'send', color: 'red' },
          { kind: 'text', x: 100, y: 400, text: '5 + 5 = 10', size: 64, id: 'sum' },
          { kind: 'path', points: [[10, 20], [30, 40]], width: 4, color: '#00aaff' },
        ],
      },
      timeoutMs: 45_000,
    })
  })

  test('screenshot coordinates scale positions and lengths alike', async () => {
    const { phone, call } = drawer()
    await call('screenshot')
    const result = await call('draw_on_screen', {
      marks: [
        { kind: 'box', x: 100, y: 200, w: 40, h: 20 },
        { kind: 'arrow', x1: 0, y1: 0, x2: 288, y2: 640 },
        { kind: 'circle', x: 288, y: 640, r: 10 },
      ],
      coords: 'screenshot',
    })
    expect(textOf(result)).toStartWith('Drew 3 marks.')
    expect(phone.last('agent.draw')?.params.marks).toEqual([
      { kind: 'box', x: 188, y: 375, w: 75, h: 38 },
      { kind: 'arrow', x1: 0, y1: 0, x2: 540, y2: 1200 },
      { kind: 'circle', x: 540, y: 1200, r: 19 },
    ])
    expect(textOf(await call('draw_on_screen', { marks: [{ kind: 'line', x1: 0, y1: 0, x2: 600, y2: 10 }], coords: 'screenshot' }))).toContain('off the screen')
  })

  test('a mark missing what its kind needs fails before anything is drawn', async () => {
    const { phone, call } = drawer()
    await call('read_screen')
    expect(textOf(await call('draw_on_screen', { marks: [{ kind: 'circle', x: 10, y: 10, r: 5 }, { kind: 'arrow', x1: 1, y1: 2 }] }))).toBe('Mark 2 (arrow) needs x1, y1, x2, y2 or an element.')
    expect(textOf(await call('draw_on_screen', { marks: [{ kind: 'line', element: 5 }] }))).toBe('Mark 1 (line) needs x1, y1, x2, y2, not an element.')
    expect(textOf(await call('draw_on_screen', { marks: [{ kind: 'box', element: 5, x: 1, y: 1, w: 9, h: 9 }] }))).toBe('Mark 1 (box): give x, y, w, h or an element, not both.')
    expect(textOf(await call('draw_on_screen', { marks: [{ kind: 'text', text: 'Hi', x: 5 }] }))).toBe('Mark 1 (text) needs x, y or an element.')
    expect(textOf(await call('draw_on_screen', { marks: [{ kind: 'path', points: [[1, 2, 3], [4, 5]] }] }))).toBe('"marks" item 1: "points" item 1 should hold at most 2.')
    expect(textOf(await call('draw_on_screen', { marks: [{ kind: 'box', element: 5, color: 'teal' }] }))).toBe(
      'Mark 1 (box): color should be red, orange, yellow, green, blue, purple, pink, white, black or #RRGGBB.',
    )
    expect(phone.types()).not.toContain('agent.draw')
  })

  test('spotlights, underlines, badges and stamps go by element or point; a tick or cross may have neither', async () => {
    const { phone, call } = drawer()
    await call('read_screen')
    const result = await call('draw_on_screen', {
      marks: [
        { kind: 'spotlight', element: 5 },
        { kind: 'underline', x: 10, y: 20, w: 300, h: 40 },
        { kind: 'strike', element: 5, color: 'red' },
        { kind: 'badge', element: 5, text: '1' },
        { kind: 'badge', x: 100, y: 200, text: '2', size: 40 },
        { kind: 'tick' },
        { kind: 'cross', x: 500, y: 600 },
      ],
    })
    expect(textOf(result)).toStartWith('Drew 7 marks.')
    expect(phone.last('agent.draw')?.params.marks).toEqual([
      { kind: 'spotlight', i: 5, snap: 1, was: 'Send' },
      { kind: 'underline', x: 10, y: 20, w: 300, h: 40 },
      { kind: 'strike', i: 5, snap: 1, was: 'Send', color: 'red' },
      { kind: 'badge', i: 5, snap: 1, was: 'Send', text: '1' },
      { kind: 'badge', x: 100, y: 200, text: '2', size: 40 },
      { kind: 'tick' },
      { kind: 'cross', x: 500, y: 600 },
    ])
    expect(textOf(await call('draw_on_screen', { marks: [{ kind: 'badge', x: 1, y: 1 }] }))).toBe('Mark 1 (badge) needs text of up to 3 characters, such as its step\'s number.')
    expect(textOf(await call('draw_on_screen', { marks: [{ kind: 'badge', x: 1, y: 1, text: 'Step 1' }] }))).toBe('Mark 1 (badge) needs text of up to 3 characters, such as its step\'s number.')
    expect(textOf(await call('draw_on_screen', { marks: [{ kind: 'badge', text: '1' }] }))).toBe('Mark 1 (badge) needs x, y or an element.')
    expect(textOf(await call('draw_on_screen', { marks: [{ kind: 'tick', x: 5 }] }))).toBe('Mark 1 (tick) needs x, y or an element.')
    expect(textOf(await call('draw_on_screen', { marks: [{ kind: 'spotlight', x: 5, y: 5 }] }))).toBe('Mark 1 (spotlight) needs x, y, w, h or an element.')
  })

  test('a phone without drawing says to update CalmOS', async () => {
    const { phone, call } = setup()
    phone.acts = ['was']
    expect(textOf(await call('draw_on_screen', { marks: [{ kind: 'text', text: 'Hi' }] }))).toBe(
      'draw_on_screen needs a newer CalmOS on the phone: ask the person to update it. Until then, tell the person in your answer.',
    )
    expect(textOf(await call('clear_drawing'))).toBe('clear_drawing needs a newer CalmOS on the phone: ask the person to update it.')
    expect(phone.types()).not.toContain('agent.draw')
  })

  test('a phone that draws only the first marks refuses the newer ones before anything is sent', async () => {
    const { phone, call } = setup()
    phone.acts = ['draw']
    phone.handlers['agent.draw'] = () => ({ done: true, drawn: 1 })
    expect(textOf(await call('draw_on_screen', { marks: [{ kind: 'circle', x: 10, y: 10, r: 5 }, { kind: 'tick' }] }))).toBe(
      'Mark 2 (tick) needs a newer CalmOS on the phone: ask the person to update it. Until then, use circle, box, highlight, arrow, line, path, text.',
    )
    expect(phone.types()).not.toContain('agent.draw')
    expect(textOf(await call('draw_on_screen', { marks: [{ kind: 'circle', x: 10, y: 10, r: 5 }] }))).toStartWith('Drew 1 mark.')
  })

  test('test_pointer plays the named motions and says how each went', async () => {
    const { phone, call } = setup()
    phone.acts = ['pointer_test']
    phone.handlers['agent.pointer_test'] = () => ({
      on: true,
      calm: false,
      results: [
        { motion: 'zigzag', played: true },
        { motion: 'pinch', played: true },
        { motion: 'carry', played: false, why: 'the pointer stepped aside for the person' },
      ],
      unknown: ['moonwalk'],
    })
    const result = await call('test_pointer', { motions: ['zigzag', 'pinch', 'copy', 'moonwalk'] })
    expect(result.isError).toBeFalsy()
    expect(phone.last('agent.pointer_test')?.params).toEqual({ agent: 'Claude Code', motions: ['zigzag', 'pinch', 'copy', 'moonwalk'] })
    expect(textOf(result)).toBe(
      [
        'Played on the phone: zigzag, pinch.',
        "Didn't play carry: the pointer stepped aside for the person.",
        'Nothing on the phone was touched. Ask the person whether each looked right.',
        `Not pointer motions: moonwalk. They are: ${POINTER_MOTIONS.join(', ')}.`,
      ].join('\n'),
    )
    // Only the test: nothing acts on the phone.
    expect(phone.types().filter((t) => t !== 'agent.start')).toEqual(['agent.pointer_test'])
  })

  test("test_pointer's motions are the phone's", () => {
    const rules = readFileSync(new URL('../../../app/src/main/java/com/vkpdeveloper/ftw/link/AgentPointerTestRules.kt', import.meta.url), 'utf8')
    const block = rules.slice(rules.indexOf('val MOTIONS = listOf('), rules.indexOf(')', rules.indexOf('val MOTIONS = listOf(')))
    expect([...block.matchAll(/"([a-z_]+)"/g)].map((m) => m[1])).toEqual(POINTER_MOTIONS)
  })

  test('test_pointer says when Show pointer is off, or animations are, and needs a phone that takes it', async () => {
    const { phone, call } = setup()
    phone.acts = ['pointer_test']
    phone.handlers['agent.pointer_test'] = () => ({ on: false, calm: false, results: [{ motion: 'tap', played: false, why: 'Show pointer is off' }], unknown: [] })
    expect(textOf(await call('test_pointer', { motions: ['all'] }))).toBe(
      "Show pointer is off on the phone, so nothing played. It's in CalmOS Settings > Labs: ask the person to turn it on, then test again.",
    )
    phone.handlers['agent.pointer_test'] = () => ({ on: true, calm: true, results: [{ motion: 'tap', played: true }], unknown: [] })
    expect(textOf(await call('test_pointer', { motions: ['tap'] }))).toContain('Remove animations is on (Settings > Accessibility), so the pointer jumps')
    expect(textOf(await call('test_pointer', { motions: [' '] }))).toStartWith('Name some motions, or "all":')
    const old = setup()
    old.phone.acts = ['was']
    expect(textOf(await old.call('test_pointer', { motions: ['all'] }))).toBe('test_pointer needs a newer CalmOS on the phone: ask the person to update it.')
    expect(old.phone.types()).not.toContain('agent.pointer_test')
  })

  test('a drawing clears by itself after 15 s, after clear_after seconds, or stays only when asked', async () => {
    const { phone, call } = drawer()
    phone.acts = [...phone.acts, 'drawClears']
    phone.session = {}
    const mark = [{ kind: 'circle', x: 10, y: 10, r: 5 }]
    expect(textOf(await call('draw_on_screen', { marks: mark }))).toBe('Drew 1 mark. It clears by itself in 15 s, or sooner on clear_drawing or your next action on the phone.')
    expect(phone.last('agent.draw')?.params.clear_ms).toBe(15_000)
    expect(textOf(await call('draw_on_screen', { marks: [...mark, ...mark], clear_after: 90 }))).toBe('Drew 2 marks. They clear by themselves in 1 min 30 s, or sooner on clear_drawing or your next action on the phone.')
    expect(phone.last('agent.draw')?.params.clear_ms).toBe(90_000)
    expect(textOf(await call('draw_on_screen', { marks: mark, clear_after: 0 }))).toBe('Drew 1 mark. It stays until clear_drawing or your next action on the phone.')
    expect(phone.last('agent.draw')?.params.clear_ms).toBe(0)
  })

  test('clear_drawing wipes the marks, and the phone\'s refusal passes through', async () => {
    const { phone, call } = drawer()
    expect(textOf(await call('clear_drawing'))).toBe('Cleared.')
    expect(phone.last('agent.draw')?.params).toEqual({ agent: 'Claude Code', clear: true })
    phone.handlers['agent.draw'] = () => {
      throw new PhoneErr('failed', 'Show pointer is off on the phone')
    }
    const refused = await call('draw_on_screen', { marks: [{ kind: 'text', text: 'Hi' }] })
    expect(refused.isError).toBe(true)
    expect(textOf(refused)).toBe('Show pointer is off on the phone.')
  })
})
