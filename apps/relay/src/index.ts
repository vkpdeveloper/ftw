// The CalmOS relay (docs/companion-protocol-relay.md). The Worker runs in the
// Cloudflare data center nearest each device; it checks the token and sends
// the WebSocket on to a Durable Object: the account's, which lists its devices
// and passes their calls, or a room's, which joins a phone and a computer.

import { bearer, callback, json, refresh, start, token } from './auth'
import type { Env } from './env'
import { deviceFromQuery, isRole } from './devices'
import { type Keys, keysFor, verifyToken } from './keys'
import { isRegion, regionOf } from './region'
import { REGION_HEADER, ROLE_HEADER } from './room'

export { Account } from './account'
export { Room } from './room'

const ROOM_RE = /^[0-9a-f]{32}$/

export default {
  async fetch(request, env): Promise<Response> {
    const url = new URL(request.url)
    if (!env.RELAY_SECRET) return json({ error: 'not_set_up' }, 503)
    const keys = await keysFor(env.RELAY_SECRET)
    const route = `${request.method} ${url.pathname}`
    switch (route) {
      case 'GET /v1/account':
        return account(request, url, env, keys)
      case 'GET /v1/connect':
        return connect(request, url, env, keys)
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

/** GET /v1/account?key=&role=&platform=&name= with a WebSocket upgrade and a bearer token. */
async function account(request: Request, url: URL, env: Env, keys: Keys): Promise<Response> {
  if (request.headers.get('Upgrade')?.toLowerCase() !== 'websocket') return json({ error: 'websocket_only' }, 426)
  const device = deviceFromQuery(url.searchParams)
  if (!device) return json({ error: 'bad_request' }, 400)
  const account = await verifyToken(keys, bearer(request), Date.now())
  if (!account) return json({ error: 'signed_out' }, 401)
  const stub = env.ACCOUNT.get(env.ACCOUNT.idFromName(account))
  const response = await stub.fetch(`https://account/?${new URLSearchParams({ ...device })}`, { headers: { Upgrade: 'websocket' } })
  return response.status === 429 ? json({ error: 'too_many_devices' }, 429) : response
}

/**
 * GET /v1/connect?room=&role=[&region=] with a WebSocket upgrade and a bearer
 * token. The room goes in [region], or where this device is: the computer
 * opens it, then calls the phone with the region `wait` names.
 */
async function connect(request: Request<unknown, IncomingRequestCfProperties>, url: URL, env: Env, keys: Keys): Promise<Response> {
  if (request.headers.get('Upgrade')?.toLowerCase() !== 'websocket') return json({ error: 'websocket_only' }, 426)
  const room = url.searchParams.get('room') ?? ''
  const role = url.searchParams.get('role')
  const asked = url.searchParams.get('region')
  if (!ROOM_RE.test(room) || !isRole(role) || (asked !== null && !isRegion(asked))) return json({ error: 'bad_request' }, 400)
  const account = await verifyToken(keys, bearer(request), Date.now())
  if (!account) return json({ error: 'signed_out' }, 401)

  const region = asked ?? regionOf(request.cf)
  const stub = env.ROOM.get(env.ROOM.idFromName(`${account}:${room}:${region}`), { locationHint: region })
  return stub.fetch('https://room/', { headers: { Upgrade: 'websocket', [ROLE_HEADER]: role, [REGION_HEADER]: region } })
}
