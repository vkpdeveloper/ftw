import { WebSocketServer, type WebSocket } from 'ws'
import type { Settings } from '../shared/bridge'
import type { DeepState } from '../shared/protocol'
import type { FrontApp } from './activity'
import { parseSendMessage } from './sendtoPure'

export const EXTENSION_PORT = 47812

/**
 * Deep mode on this computer: closes chosen apps when they come to the front
 * and tells the browser extension which sites to block.
 */
export class DesktopDeep {
  private deep: DeepState | null = null
  private readonly clients = new Set<WebSocket>()
  private server: WebSocketServer | null = null
  private readonly recentlyClosed = new Map<string, number>()
  onChange: () => void = () => {}
  /** The extension's "Send to phone" menus: a link to open or text to copy on the phone. */
  onSend?: (kind: 'link' | 'text', value: string) => void

  constructor(
    private readonly settings: () => Settings,
    private readonly onBlocked: (appName: string, until: number | undefined) => void,
  ) {}

  get active(): boolean {
    return !!this.deep?.active && (!this.deep.endsAt || this.deep.endsAt > Date.now())
  }

  get extensionConnected(): boolean {
    return this.clients.size > 0
  }

  update(deep: DeepState | null) {
    this.deep = deep
    this.broadcast()
  }

  /** Called from the activity tracker with whatever app is in front. */
  check(app: FrontApp) {
    if (!this.active || app.pid === process.pid) return
    const blocked = this.settings().blockedApps.some((name) => name.toLowerCase() === app.name.toLowerCase())
    if (!blocked) return
    try {
      process.kill(app.pid, 'SIGTERM')
    } catch {
      return
    }
    const last = this.recentlyClosed.get(app.name) ?? 0
    if (Date.now() - last > 30_000) this.onBlocked(app.name, this.deep?.endsAt)
    this.recentlyClosed.set(app.name, Date.now())
  }

  startExtensionServer() {
    try {
      this.server = new WebSocketServer({
        host: '127.0.0.1',
        port: EXTENSION_PORT,
        // Pings and Send to phone text (at most MAX_SEND_TEXT characters); ws's default allows 100 MiB.
        maxPayload: 1 << 20,
        // Web pages can open localhost sockets too: only browser extensions with the key get in.
        verifyClient: ({ req, origin }, done) => {
          const token = new URL(req.url ?? '/', 'http://localhost').searchParams.get('token')
          const fromExtension = /^(chrome|moz)-extension:\/\//.test(origin ?? '')
          done(fromExtension && token === this.settings().extensionToken, 401)
        },
      })
    } catch {
      return
    }
    this.server.on('error', () => {})
    this.server.on('connection', (socket) => {
      this.clients.add(socket)
      this.onChange()
      socket.send(JSON.stringify(this.message()))
      socket.on('close', () => {
        this.clients.delete(socket)
        this.onChange()
      })
      socket.on('message', (data, isBinary) => {
        // Keep-alive pings, and { type: 'send' } from its right-click menus; answer with the state.
        const send = isBinary ? null : parseSendMessage(data.toString())
        if (send) this.onSend?.(send.kind, send.value)
        socket.send(JSON.stringify(this.message()))
      })
    })
  }

  /** Settings changed (sites or token). Drop clients with an old token. */
  settingsChanged() {
    this.broadcast()
  }

  dropExtensionClients() {
    for (const client of this.clients) client.close()
  }

  private message() {
    return {
      type: 'state',
      active: this.active,
      goal: this.deep?.goal ?? null,
      endsAt: this.deep?.endsAt ?? null,
      sites: this.settings().blockedSites,
    }
  }

  private broadcast() {
    const text = JSON.stringify(this.message())
    for (const client of this.clients) client.send(text)
  }

  stop() {
    this.server?.close()
  }
}
