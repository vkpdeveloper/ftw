import { DurableObject } from 'cloudflare:workers'
import { delivered, deviceFromQuery, type Listed, signalOf, targetRole } from './devices'
import type { Env } from './env'

// One signed-in account's devices (docs/companion-protocol-relay.md, "Your
// devices"). Each device keeps one WebSocket here while it is signed in;
// everyone gets the list of who is connected whenever it changes, and a
// computer's `call` or a phone's `pair` goes to the one device it names.
// Nothing is stored: the list is the open sockets. Uses the hibernation API,
// so an account whose devices sit idle sleeps and costs nothing; Cloudflare
// answers pings itself.

/** More devices than this on one account are refused. */
const MAX_DEVICES = 32
export const CLOSE_REPLACED = 4001

/** Kept on each socket across hibernation. [gone]: the relay closed it, so its close changes nothing. */
interface Tag extends Listed {
  gone?: true
}

export class Account extends DurableObject<Env> {
  async fetch(request: Request): Promise<Response> {
    const device = deviceFromQuery(new URL(request.url).searchParams)
    if (!device || request.headers.get('Upgrade')?.toLowerCase() !== 'websocket') return new Response(null, { status: 400 })
    const live = this.live()
    const replaced = live.filter((ws) => tagOf(ws)?.key === device.key)
    if (live.length - replaced.length >= MAX_DEVICES) return new Response(null, { status: 429 })
    for (const old of replaced) this.end(old, CLOSE_REPLACED, 'replaced')

    const [client, server] = Object.values(new WebSocketPair())
    this.ctx.acceptWebSocket(server, [device.key])
    server.serializeAttachment({ ...device, since: Date.now() } satisfies Tag)
    this.broadcast()
    return new Response(null, { status: 101, webSocket: client })
  }

  webSocketMessage(ws: WebSocket, message: string | ArrayBuffer) {
    const from = tagOf(ws)
    if (typeof message !== 'string' || !from || from.gone) return
    const signal = signalOf(message, from.role)
    if (!signal) return
    const text = delivered(signal, from.key)
    for (const to of this.ctx.getWebSockets(signal.to)) {
      const tag = tagOf(to)
      if (to.readyState === WebSocket.OPEN && tag && !tag.gone && tag.role === targetRole(signal)) to.send(text)
    }
  }

  webSocketClose(ws: WebSocket, code: number, reason: string) {
    this.left(ws)
    // Completes the close; a code the client may not send back is answered plainly.
    try {
      if (code >= 1000 && code < 5000 && ![1004, 1005, 1006, 1015].includes(code)) ws.close(code, reason)
      else ws.close()
    } catch {
      // Already closed.
    }
  }

  webSocketError(ws: WebSocket) {
    this.left(ws)
  }

  /** [ws] went away on its own: everyone else hears it is gone. */
  private left(ws: WebSocket) {
    const tag = tagOf(ws)
    if (!tag || tag.gone) return
    ws.serializeAttachment({ ...tag, gone: true } satisfies Tag)
    this.broadcast()
  }

  /** Sends every live device the list of live devices, oldest connection first. */
  private broadcast() {
    const live = this.live()
    const devices = live
      .map((ws) => tagOf(ws))
      .filter((tag) => tag !== null)
      .map(({ key, name, platform, role, since }) => ({ key, name, platform, role, since }))
      .sort((a, b) => a.since - b.since)
    const text = JSON.stringify({ t: 'devices', devices })
    for (const ws of live) {
      try {
        ws.send(text)
      } catch {
        // Closing under us; its close handler broadcasts again.
      }
    }
  }

  /** Open sockets the relay has not closed. */
  private live(): WebSocket[] {
    return this.ctx.getWebSockets().filter((ws) => ws.readyState === WebSocket.OPEN && !tagOf(ws)?.gone)
  }

  private end(ws: WebSocket, code: number, reason: string) {
    const tag = tagOf(ws)
    if (tag) ws.serializeAttachment({ ...tag, gone: true } satisfies Tag)
    try {
      ws.close(code, reason)
    } catch {
      // Already closing.
    }
  }
}

function tagOf(ws: WebSocket): Tag | null {
  const tag: unknown = ws.deserializeAttachment()
  return tag && typeof tag === 'object' && typeof (tag as Tag).key === 'string' ? (tag as Tag) : null
}
