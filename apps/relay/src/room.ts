import { DurableObject } from 'cloudflare:workers'
import { type DeviceRole as Role, isRole } from './devices'
import type { Env } from './env'

// One paired phone and computer (docs/companion-protocol-relay.md). Holds at
// most one WebSocket per role and passes messages from one to the other
// untouched: binary ones are the Noise-encrypted companion stream, which the
// relay cannot read; short text ones are the devices' acks, which keep what
// waits here small since a Worker's send() has no back-pressure. Uses the
// hibernation API, so a room where one side waits for the other sleeps and
// costs nothing; Cloudflare answers pings itself.

export const ROLE_HEADER = 'x-calmos-role'
/** The region the room is in, which `wait` tells the computer so it can call the phone there. */
export const REGION_HEADER = 'x-calmos-region'

const OTHER: Record<Role, Role> = { phone: 'computer', computer: 'phone' }
const PEER = '{"t":"peer"}'
/** A message bigger than this ends the session; senders keep theirs near 64 KiB. */
const MAX_MESSAGE = 1 << 20
/** Text from a device (an ack) longer than this is dropped. */
const MAX_TEXT = 256

export const CLOSE_PEER_LEFT = 4000
export const CLOSE_REPLACED = 4001
const CLOSE_TOO_BIG = 1009

/** Kept on each socket across hibernation. [gone]: the relay closed it, so its close changes nothing. */
interface Tag {
  role: Role
  gone?: true
}

export class Room extends DurableObject<Env> {
  /** Where each socket's messages go, filled on first use after a wake. Cleared on any join or leave. */
  private readonly partners = new Map<WebSocket, WebSocket | null>()

  async fetch(request: Request): Promise<Response> {
    const role = request.headers.get(ROLE_HEADER)
    if (!isRole(role) || request.headers.get('Upgrade')?.toLowerCase() !== 'websocket') return new Response(null, { status: 400 })
    const wait = JSON.stringify({ t: 'wait', region: request.headers.get(REGION_HEADER) ?? undefined })
    this.partners.clear()
    const other = this.live(OTHER[role])[0]
    const replaced = this.live(role)
    for (const old of replaced) this.end(old, CLOSE_REPLACED, 'replaced')

    const [client, server] = Object.values(new WebSocketPair())
    this.ctx.acceptWebSocket(server, [role])
    server.serializeAttachment({ role } satisfies Tag)
    if (other && replaced.length) {
      // Both were here, so they were in a session, and its keys went with the old socket.
      this.end(other, CLOSE_PEER_LEFT, 'peer left')
      server.send(wait)
    } else if (other) {
      other.send(PEER)
      server.send(PEER)
    } else {
      server.send(wait)
    }
    return new Response(null, { status: 101, webSocket: client })
  }

  webSocketMessage(ws: WebSocket, message: string | ArrayBuffer) {
    let to = this.partners.get(ws)
    if (to === undefined) {
      to = this.partnerOf(ws)
      this.partners.set(ws, to)
    }
    if (!to) return
    if (typeof message === 'string') {
      if (message.length <= MAX_TEXT) to.send(message)
      return
    }
    if (message.byteLength > MAX_MESSAGE) {
      this.partners.clear()
      this.end(ws, CLOSE_TOO_BIG, 'message too big')
      this.end(to, CLOSE_PEER_LEFT, 'peer left')
      return
    }
    to.send(message)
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

  /** [ws] went away on its own: its partner's session is over. */
  private left(ws: WebSocket) {
    this.partners.clear()
    const tag = tagOf(ws)
    if (!tag || tag.gone) return
    tag.gone = true
    ws.serializeAttachment(tag)
    for (const other of this.live(OTHER[tag.role])) this.end(other, CLOSE_PEER_LEFT, 'peer left')
  }

  private partnerOf(ws: WebSocket): WebSocket | null {
    const tag = tagOf(ws)
    if (!tag || tag.gone) return null
    return this.live(OTHER[tag.role])[0] ?? null
  }

  /** Open sockets in [role] the relay has not closed. */
  private live(role: Role): WebSocket[] {
    return this.ctx.getWebSockets(role).filter((ws) => ws.readyState === WebSocket.OPEN && !tagOf(ws)?.gone)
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
  return tag && typeof tag === 'object' && isRole((tag as Tag).role) ? (tag as Tag) : null
}
