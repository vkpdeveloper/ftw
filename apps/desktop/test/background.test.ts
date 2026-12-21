import { describe, expect, test } from 'bun:test'
import { callTool, type AgentState, type ToolDeps, type ToolResult } from '../src/main/mcp/tools'
import { FakePhone, PhoneErr } from './mcpfake'

const textOf = (result: ToolResult) => result.content.map((c) => (c.type === 'text' ? c.text : `<image ${c.mimeType}>`)).join('\n')

const GONE =
  "This agent's background run has ended (Stop on the phone, Background runs turned off, or no call for 15 minutes), so nothing was done. Open the app again with open_app and background true, or work on the phone's screen."

function setup() {
  const phone = new FakePhone()
  phone.acts = ['fresh', 'hidden']
  const state: AgentState = {}
  const deps: ToolDeps = { phone: () => phone, computerName: () => 'Studio Mac' }
  const agent = { id: 'agent-1', name: 'Claude Code', state }
  const call = (name: string, args: unknown = {}) => callTool(name, args, agent, deps)
  phone.handlers['agent.hidden'] = (p) => {
    switch (p.op) {
      case 'open':
        return { id: 7, w: 1080, h: 2400, dpi: 420, pkg: null }
      case 'show':
        return { moved: true, pkg: 'com.whatsapp', label: 'WhatsApp' }
      case 'status':
        return { open: true, id: 7, pkg: 'com.whatsapp', moved: false }
      default:
        return {}
    }
  }
  return { phone, state, deps, call }
}

describe('background runs', () => {
  test('stay off unless the agent asks: open_app works on the phone screen as before', async () => {
    const { phone, call } = setup()
    const out = textOf(await call('open_app', { app: 'WhatsApp' }))
    expect(out).not.toContain('hidden display')
    expect(phone.last('agent.hidden')).toBeUndefined()
    expect(phone.last('agent.open')?.params.test_display).toBeUndefined()
  })

  test('background true makes a hidden display, and every later call names it', async () => {
    const { phone, state, call } = setup()
    const out = textOf(await call('open_app', { app: 'WhatsApp', background: true }))
    expect(out).toStartWith('In the background, on a hidden display: Opened WhatsApp')
    expect(phone.last('agent.hidden')?.params).toMatchObject({ op: 'open', agent_key: 'agent-1', agent: 'Claude Code' })
    expect(phone.last('agent.open')?.params).toMatchObject({ pkg: 'com.whatsapp', test_display: 7, hidden: true, agent_key: 'agent-1' })
    expect(state.hidden).toEqual({ display: 7 })
    await call('screenshot')
    expect(phone.last('agent.screenshot')?.params).toMatchObject({ test_display: 7, hidden: true })
    // Opening another app keeps to the same run.
    await call('open_app', { app: 'Gmail' })
    expect(phone.calls.filter((c) => c.t === 'agent.hidden' && c.params.op === 'open').length).toBe(1)
    expect(phone.last('agent.open')?.params).toMatchObject({ pkg: 'com.google.android.gm', test_display: 7 })
  })

  test("another agent on the computer keeps to the phone's screen", async () => {
    const { phone, deps, call } = setup()
    await call('open_app', { app: 'WhatsApp', background: true })
    const other = { id: 'agent-2', name: 'Codex', state: {} as AgentState }
    await callTool('screenshot', {}, other, deps)
    expect(phone.last('agent.screenshot')?.params.test_display).toBeUndefined()
  })

  test('background false ends the run and opens on the person\'s screen', async () => {
    const { phone, state, call } = setup()
    await call('open_app', { app: 'WhatsApp', background: true })
    const out = textOf(await call('open_app', { app: 'Gmail', background: false }))
    expect(phone.calls.some((c) => c.t === 'agent.hidden' && c.params.op === 'close')).toBe(true)
    expect(phone.last('agent.open')?.params.test_display).toBeUndefined()
    expect(out).not.toContain('hidden display')
    expect(state.hidden).toBeUndefined()
  })

  test('Labs off on the phone is said plainly, and nothing is left behind', async () => {
    const { phone, state, call } = setup()
    phone.handlers['agent.hidden'] = () => {
      throw new PhoneErr('denied', 'Background runs are off on the phone. The person can turn them on in CalmOS Settings > Labs > Background runs.')
    }
    const result = await call('open_app', { app: 'WhatsApp', background: true })
    expect(result.isError).toBe(true)
    expect(textOf(result)).toContain('Settings > Labs > Background runs')
    expect(phone.last('agent.open')).toBeUndefined()
    expect(state.hidden).toBeUndefined()
  })

  test('a phone too old for background runs is told apart', async () => {
    const { phone, call } = setup()
    phone.acts = ['fresh']
    const result = await call('open_app', { app: 'WhatsApp', background: true })
    expect(textOf(result)).toContain('too old for background runs')
    expect(phone.last('agent.hidden')).toBeUndefined()
  })

  test('an app that can\'t open on the new hidden display closes it again', async () => {
    const { phone, state, call } = setup()
    phone.handlers['agent.open'] = () => {
      throw new PhoneErr('busy', 'WhatsApp is open on the person\'s screen now, so it isn\'t taken onto a hidden display while they use it.')
    }
    const result = await call('open_app', { app: 'WhatsApp', background: true })
    expect(textOf(result)).toContain("open on the person's screen now")
    expect(phone.last('agent.hidden')?.params.op).toBe('close')
    expect(state.hidden).toBeUndefined()
  })

  test("show moves the app onto the person's screen and later calls follow it there", async () => {
    const { phone, state, call } = setup()
    await call('open_app', { app: 'WhatsApp', background: true })
    const out = textOf(await call('background', { action: 'show' }))
    expect(out).toStartWith("WhatsApp is on the person's screen now")
    expect(phone.last('agent.hidden')?.params).toMatchObject({ op: 'show', test_display: 7 })
    expect(state.hidden).toBeUndefined()
    await call('screenshot')
    expect(phone.last('agent.screenshot')?.params.test_display).toBeUndefined()
  })

  test('status and end', async () => {
    const { phone, state, call } = setup()
    expect(textOf(await call('background', { action: 'status' }))).toContain('No background run of yours is open')
    await call('open_app', { app: 'WhatsApp', background: true })
    expect(textOf(await call('background', { action: 'status' }))).toContain('open on hidden display 7, with com.whatsapp on it')
    expect(textOf(await call('background', { action: 'end' }))).toStartWith('Ended your background run')
    expect(phone.last('agent.hidden')?.params.op).toBe('close')
    expect(state.hidden).toBeUndefined()
    expect(textOf(await call('background', { action: 'end' }))).toBe('No background run to end.')
  })

  test('a run the phone ended is forgotten, so the next call uses the phone\'s screen', async () => {
    const { phone, state, call } = setup()
    await call('open_app', { app: 'WhatsApp', background: true })
    phone.handlers['agent.screen'] = (p) => {
      if (p.test_display !== undefined) throw new PhoneErr('failed', GONE)
      return phone.screen()
    }
    const result = await call('read_screen')
    expect(textOf(result)).toContain("background run has ended")
    expect(state.hidden).toBeUndefined()
    await call('read_screen')
    expect(phone.last('agent.screen')?.params.test_display).toBeUndefined()
  })

  test('do_steps runs where the run is, and a step can\'t start one', async () => {
    const { phone, call } = setup()
    const refused = await call('do_steps', { steps: [{ tool: 'open_app', app: 'WhatsApp', background: true }] })
    expect(textOf(refused)).toContain('start or end a background run with open_app on its own')
    await call('open_app', { app: 'WhatsApp', background: true })
    await call('do_steps', { steps: [{ tool: 'tap', text: 'Mom' }] })
    expect(phone.last('agent.batch')?.params).toMatchObject({ test_display: 7, hidden: true })
  })

  test('a black picture from a hidden display says to read the screen', async () => {
    const { phone, call } = setup()
    phone.handlers['agent.screenshot'] = () => ({ mime: 'image/jpeg', data: 'SlBFRw==', w: 576, h: 1280, blank: true })
    expect(textOf(await call('screenshot'))).toContain('blocks screenshots')
  })

  test('a run the person took onto their screen is checked before reuse, and a new one is made', async () => {
    const { phone, state, call } = setup()
    await call('open_app', { app: 'WhatsApp', background: true })
    let next = 8
    phone.handlers['agent.hidden'] = (p) => (p.op === 'status' ? { open: false, moved: true } : p.op === 'open' ? { id: next++ } : {})
    await call('open_app', { app: 'Gmail', background: true })
    expect(phone.calls.filter((c) => c.t === 'agent.hidden').map((c) => c.params.op)).toEqual(['open', 'status', 'open'])
    expect(state.hidden).toEqual({ display: 8 })
    expect(phone.last('agent.open')?.params).toMatchObject({ test_display: 8, hidden: true })
  })

  test('a close the phone refused keeps the run, to try again', async () => {
    const { phone, state, call } = setup()
    await call('open_app', { app: 'WhatsApp', background: true })
    phone.handlers['agent.hidden'] = () => {
      throw new PhoneErr('failed', 'Something went wrong on the phone')
    }
    const result = await call('background', { action: 'end' })
    expect(result.isError).toBe(true)
    expect(state.hidden).toEqual({ display: 7 })
  })

  test("a step's background is caught however it's spelled", async () => {
    const { call } = setup()
    const refused = await call('do_steps', { steps: [{ tool: 'open_app', app: 'WhatsApp', Background: true }] })
    expect(textOf(refused)).toContain('start or end a background run with open_app on its own')
  })
})
