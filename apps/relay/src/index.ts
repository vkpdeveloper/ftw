// The CalmOS relay (docs/companion-protocol-relay.md). The Worker runs in the
// Cloudflare data center nearest each device; it checks the token and sends
// the WebSocket on to the room's Durable Object, which joins phone and computer.

import { bearer, callback, json, refresh, start, token } from './auth'
import type { Env } from './env'
import { type Keys, keysFor, verifyToken } from './keys'
import { isRegion, type Region, regionOf } from './region'
import { isRole, ROLE_HEADER } from './room'

export { Room } from './room'

const ROOM_RE = /^[0-9a-f]{32}$/

export default {
  async fetch(request, env, ctx): Promise<Response> {
    const url = new URL(request.url)
    if (!env.RELAY_SECRET) return json({ error: 'not_set_up' }, 503)
    const keys = await keysFor(env.RELAY_SECRET)
    const route = `${request.method} ${url.pathname}`
    switch (route) {
      case 'GET /v1/connect':
        return connect(request, url, env, ctx, keys)
      case 'GET /v1/auth/start':
        return start(url, env, keys)
      case 'GET /v1/auth/callback':
        return callback(url, env, keys)
      case 'POST /v1/auth/token':
        return token(request, keys)
      case 'POST /v1/auth/refresh':
        return refresh(request, keys)
      case 'GET /v1/where':
        return json({ colo: request.cf?.colo ?? null, country: request.cf?.country ?? null, region: regionOf(request.cf) })
      case 'GET /':
        return new Response('CalmOS relay\n', { headers: { 'content-type': 'text/plain' } })
      default:
        return json({ error: 'not_found' }, 404)
    }
  },
} satisfies ExportedHandler<Env>

/** GET /v1/connect?room=&role= with a WebSocket upgrade and a bearer token. */
async function connect(request: Request<unknown, IncomingRequestCfProperties>, url: URL, env: Env, ctx: ExecutionContext, keys: Keys): Promise<Response> {
  if (request.headers.get('Upgrade')?.toLowerCase() !== 'websocket') return json({ error: 'websocket_only' }, 426)
  const room = url.searchParams.get('room') ?? ''
  const role = url.searchParams.get('role')
  if (!ROOM_RE.test(room) || !isRole(role)) return json({ error: 'bad_request' }, 400)
  const account = await verifyToken(keys, bearer(request), Date.now())
  if (!account) return json({ error: 'signed_out' }, 401)

  const where = `${account}:${room}`
  let region: Region
  if (role === 'phone') {
    // The room goes where the phone is; the computer follows through the directory.
    region = regionOf(request.cf)
    ctx.waitUntil(remember(env, where, region))
  } else {
    const known = await env.DIRECTORY.get(where, { cacheTtl: 60 })
    region = isRegion(known) ? known : regionOf(request.cf)
  }
  const stub = env.ROOM.get(env.ROOM.idFromName(`${where}:${region}`), { locationHint: region })
  return stub.fetch('https://room/', { headers: { Upgrade: 'websocket', [ROLE_HEADER]: role } })
}

/** Records the phone's region for its room, writing only when it changed. */
async function remember(env: Env, where: string, region: Region) {
  const known = await env.DIRECTORY.get(where, { cacheTtl: 60 })
  if (known !== region) await env.DIRECTORY.put(where, region)
}
