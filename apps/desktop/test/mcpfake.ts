// A phone for the MCP tests: answers agent.* and the other requests the tools use, and records what it was asked.
import type { PhonePort } from '../src/main/mcp/phone'

export class PhoneErr extends Error {
  constructor(
    readonly code: string,
    message: string,
  ) {
    super(message)
  }
}

export const NODES = [
  { i: 0, cls: 'FrameLayout', b: [0, 0, 1080, 2400], depth: 0 },
  { i: 1, cls: 'TextView', text: 'Mom', b: [100, 100, 500, 200], depth: 3, parent: 0 },
  { i: 2, cls: 'RecyclerView', b: [0, 200, 1080, 2100], scroll: true, depth: 3, parent: 0 },
  { i: 3, cls: 'TextView', text: 'See you at 3', b: [40, 300, 640, 380], depth: 4, parent: 2 },
  { i: 4, cls: 'EditText', hint: 'Message', id: 'entry', b: [0, 2150, 900, 2300], edit: true, click: true, focus: true, depth: 3, parent: 0 },
  { i: 5, cls: 'ImageButton', desc: 'Send', id: 'send', b: [900, 2150, 1080, 2300], click: true, depth: 3, parent: 0 },
]

export type Handler = (params: Record<string, unknown>, phone: FakePhone) => Record<string, unknown> | Promise<Record<string, unknown>>

export class FakePhone implements PhonePort {
  session: object = {}
  id?: string
  name = 'Pixel 9'
  connected = true
  path: 'lan' | 'tailscale' | 'usb' | null = null
  files: { t: string; fields: Record<string, unknown>; path: string }[] = []
  acceptFiles = true
  features: string[] = ['agent', 'agentDo', 'notifications', 'sms', 'calls', 'calllog', 'apps', 'phonefiles', 'filesSearch', 'photos', 'media', 'device', 'launcher', 'clipboard', 'links']
  calls: { t: string; params: Record<string, unknown>; timeoutMs: number }[] = []
  sent: { t: string; fields: Record<string, unknown> }[] = []
  /** Whether an agent session is up on the phone. */
  sessionUp = false
  snap = 0
  nodes: Record<string, unknown>[] = NODES
  pkg = 'com.whatsapp'
  app = 'WhatsApp'
  allow = true
  /** What agent.start says the phone takes in actions (into, was, fresh); none, as a phone from before them. */
  acts: string[] = []
  handlers: Record<string, Handler> = {}
  /** adb over the cable, for Dev Mode; none unless a test sets it. */
  cable?: () => { bin: string; serial: string } | null

  screen(): Record<string, unknown> {
    this.snap++
    return { pkg: this.pkg, app: this.app, w: 1080, h: 2400, rotation: 0, keyboard: true, nodes: this.nodes, snap: this.snap }
  }

  async sendFile(t: string, fields: Record<string, unknown>, path: string, _watch?: Parameters<NonNullable<PhonePort['sendFile']>>[3]): Promise<boolean> {
    this.files.push({ t, fields, path })
    return this.acceptFiles
  }

  /** The requests made, by type, leaving out agent.start. */
  types(withStart = false): string[] {
    return this.calls.map((c) => c.t).filter((t) => withStart || t !== 'agent.start')
  }

  last(t: string) {
    return [...this.calls].reverse().find((c) => c.t === t)
  }

  async request(t: string, params: Record<string, unknown>, timeoutMs: number): Promise<Record<string, unknown>> {
    this.calls.push({ t, params, timeoutMs })
    const handler = this.handlers[t]
    if (t.startsWith('agent.') && t !== 'agent.start' && !this.sessionUp && !handler) throw new PhoneErr('failed', 'No agent session')
    if (handler) return handler(params, this)
    switch (t) {
      case 'agent.start':
        this.sessionUp = true
        return { w: 1080, h: 2400, sdk: 34, typing: true, screenshot: true, ...(this.acts.length ? { acts: this.acts } : {}) }
      case 'agent.end':
        this.sessionUp = false
        return {}
      case 'agent.screen':
        return this.screen()
      case 'agent.act':
        return params.settle === false ? { done: true, how: 'node' } : { done: true, how: 'node', screen: this.screen() }
      case 'agent.open':
        return { done: true, screen: this.screen() }
      case 'agent.batch': {
        const steps = Array.isArray(params.steps) ? params.steps : []
        const most = this.features.includes('agentDo') ? 20 : 10
        if (steps.length > most) throw new PhoneErr('failed', `At most ${most} steps go in one request`)
        return { steps: steps.map(() => ({ done: true, how: 'node' })), screen: this.screen(), ms: { act: 40, settle: 600, read: 30, nodes: this.nodes.length, steps: steps.length } }
      }
      case 'agent.ask':
        return { allowed: this.allow }
      case 'agent.screenshot':
        return { mime: 'image/jpeg', data: 'SlBFRw==', w: 576, h: 1280 }
      case 'apps.list':
        return {
          apps: [
            { pkg: 'com.whatsapp', label: 'WhatsApp' },
            { pkg: 'com.android.settings', label: 'Settings' },
            { pkg: 'com.google.android.gm', label: 'Gmail' },
            { pkg: 'com.example.mail', label: 'Mail' },
            { pkg: 'com.example.mailbox', label: 'Mailbox' },
          ],
        }
      case 'notif.list':
        return {
          items: [
            { key: 'k1', pkg: 'com.whatsapp', appName: 'WhatsApp', title: 'Mom', text: 'Call me', time: Date.now() - 120_000, canReply: true, actions: [{ id: 'read', title: 'Mark as read' }], silent: false },
            { key: 'k2', pkg: 'com.example', appName: 'Example', title: 'Update', text: 'Ready', time: Date.now() - 3_600_000, canReply: false, actions: [], silent: true },
          ],
        }
      case 'device.status':
        return { battery: 81, charging: true, ringer: 'normal', dnd: false }
      default:
        return {}
    }
  }

  send(t: string, fields: Record<string, unknown>) {
    this.sent.push({ t, fields })
  }
}
