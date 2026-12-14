// Sign in with Google, through the relay, with PKCE (docs/companion-protocol-relay.md).
// Stateless: the in-between steps are sealed into the URLs, so nothing is stored.

import type { Env } from './env'
import { accountId, fromBase64url, type Keys, pkceChallenge, seal, signToken, unseal, verifyToken } from './keys'

const GOOGLE_AUTH = 'https://accounts.google.com/o/oauth2/v2/auth'
const GOOGLE_TOKEN = 'https://oauth2.googleapis.com/token'
const GOOGLE_ISSUERS = new Set(['accounts.google.com', 'https://accounts.google.com'])

const STATE_TTL_MS = 10 * 60_000
const CODE_TTL_MS = 2 * 60_000

export const PHONE_REDIRECT = 'calmos://relay-auth'
const LOOPBACK_REDIRECT = /^http:\/\/127\.0\.0\.1:(\d{4,5})\/relay-auth$/
const CHALLENGE_RE = /^[A-Za-z0-9_-]{43}$/
const CLIENT_STATE_RE = /^[A-Za-z0-9_-]{8,128}$/
const VERIFIER_RE = /^[A-Za-z0-9._~-]{43,128}$/

/** Where a sign-in may send its code: the phone's scheme, or the computer's own loopback port. */
export function allowedRedirect(uri: string | null): uri is string {
  if (uri === PHONE_REDIRECT) return true
  const port = uri ? LOOPBACK_REDIRECT.exec(uri)?.[1] : undefined
  return port !== undefined && Number(port) >= 1024 && Number(port) <= 65535
}

export function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'content-type': 'application/json', 'cache-control': 'no-store' } })
}

/** GET /v1/auth/start: on to Google, with what the app sent sealed into `state`. */
export async function start(url: URL, env: Env, keys: Keys): Promise<Response> {
  if (!env.GOOGLE_CLIENT_ID || !env.GOOGLE_CLIENT_SECRET) return page(503, 'Sign-in is not set up on this relay yet.')
  const redirect = url.searchParams.get('redirect_uri')
  const challenge = url.searchParams.get('code_challenge') ?? ''
  const state = url.searchParams.get('state') ?? ''
  if (!allowedRedirect(redirect) || !CHALLENGE_RE.test(challenge) || !CLIENT_STATE_RE.test(state)) {
    return page(400, 'This sign-in link is not valid. Try again from CalmOS.')
  }
  const sealed = await seal(keys, 'state', { r: redirect, c: challenge, s: state }, Date.now(), STATE_TTL_MS)
  const google = new URL(GOOGLE_AUTH)
  google.search = new URLSearchParams({
    client_id: env.GOOGLE_CLIENT_ID,
    redirect_uri: callbackUrl(url, env),
    response_type: 'code',
    scope: 'openid email',
    state: sealed,
    prompt: 'select_account',
  }).toString()
  return Response.redirect(google.toString(), 302)
}

/** GET /v1/auth/callback: Google's answer, traded for a short code the app redeems with its verifier. */
export async function callback(url: URL, env: Env, keys: Keys): Promise<Response> {
  const now = Date.now()
  const state = await unseal(keys, 'state', url.searchParams.get('state'), now)
  if (!state || !allowedRedirect(state.r as string) || typeof state.c !== 'string' || typeof state.s !== 'string') {
    return page(400, 'This sign-in took too long or was already used. Try again from CalmOS.')
  }
  const back = (params: Record<string, string>) => toApp(state.r as string, { ...params, state: state.s as string })
  const code = url.searchParams.get('code')
  if (!code || !env.GOOGLE_CLIENT_ID || !env.GOOGLE_CLIENT_SECRET) {
    const error = url.searchParams.get('error') ?? ''
    return back({ error: /^[a-z_]{1,40}$/.test(error) ? error : 'access_denied' })
  }

  const reply = await fetch(GOOGLE_TOKEN, {
    method: 'POST',
    headers: { 'content-type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({
      code,
      client_id: env.GOOGLE_CLIENT_ID,
      client_secret: env.GOOGLE_CLIENT_SECRET,
      redirect_uri: callbackUrl(url, env),
      grant_type: 'authorization_code',
    }),
  })
  const identity = reply.ok ? googleIdentity(await reply.json(), env.GOOGLE_CLIENT_ID, now) : null
  if (!identity) return back({ error: 'google' })
  const account = await accountId(keys, identity.sub)
  const sealed = await seal(keys, 'code', { a: account, e: identity.email, c: state.c }, now, CODE_TTL_MS)
  return back({ code: sealed })
}

function callbackUrl(url: URL, env: Env): string {
  return `${env.SIGN_IN_ORIGIN ?? url.origin}/v1/auth/callback`
}

/**
 * The account in an ID token straight from Google's token endpoint over TLS,
 * which OpenID Connect Core 3.1.3.7 lets stand in for checking its signature.
 */
export function googleIdentity(body: unknown, clientId: string, nowMs: number): { sub: string; email: string } | null {
  const idToken = body && typeof body === 'object' ? (body as Record<string, unknown>).id_token : undefined
  if (typeof idToken !== 'string') return null
  const payload = fromBase64url(idToken.split('.')[1] ?? '')
  if (!payload) return null
  try {
    const claims = JSON.parse(new TextDecoder().decode(payload)) as Record<string, unknown>
    const audience = Array.isArray(claims.aud) ? claims.aud : [claims.aud]
    if (!GOOGLE_ISSUERS.has(String(claims.iss)) || !audience.includes(clientId)) return null
    if (typeof claims.exp !== 'number' || claims.exp * 1000 <= nowMs) return null
    if (typeof claims.sub !== 'string' || !claims.sub) return null
    return { sub: claims.sub, email: typeof claims.email === 'string' ? claims.email : '' }
  } catch {
    return null
  }
}

/** POST /v1/auth/token `{code, verifier}` -> `{token, expiresAt, account: {id, email}}`. */
export async function token(request: Request, keys: Keys): Promise<Response> {
  const body = await request.json<Record<string, unknown>>().catch(() => null)
  const verifier = typeof body?.verifier === 'string' ? body.verifier : ''
  if (!VERIFIER_RE.test(verifier)) return json({ error: 'bad_request' }, 400)
  const code = await unseal(keys, 'code', typeof body?.code === 'string' ? body.code : null, Date.now())
  if (!code || typeof code.a !== 'string' || code.c !== (await pkceChallenge(verifier))) return json({ error: 'expired' }, 400)
  const signed = await signToken(keys, code.a, Date.now())
  return json({ ...signed, account: { id: code.a, email: typeof code.e === 'string' ? code.e : '' } })
}

/** POST /v1/auth/refresh with a valid token -> a fresh one for the same account. */
export async function refresh(request: Request, keys: Keys): Promise<Response> {
  const account = await verifyToken(keys, bearer(request), Date.now())
  if (!account) return json({ error: 'signed_out' }, 401)
  return json(await signToken(keys, account, Date.now()))
}

export function bearer(request: Request): string | null {
  const header = request.headers.get('authorization')
  return header?.startsWith('Bearer ') ? header.slice(7).trim() : null
}

/**
 * Back to the app. The computer listens on its loopback port, so a redirect
 * is enough. The phone's scheme gets a page too: some browsers open an app
 * only from a tap.
 */
function toApp(redirect: string, params: Record<string, string>): Response {
  const target = `${redirect}?${new URLSearchParams(params).toString()}`
  if (redirect !== PHONE_REDIRECT) return Response.redirect(target, 302)
  const done = !params.error
  const body = `<p>${done ? 'Signed in.' : 'Sign-in did not finish.'}</p>
<p><a class="button" href="${escapeHtml(target)}">Open CalmOS</a></p>
<script>location.replace(${JSON.stringify(target).replace(/</g, '\\u003c')})</script>`
  return html(200, body)
}

function page(status: number, message: string): Response {
  return html(status, `<p>${escapeHtml(message)}</p>`)
}

function html(status: number, body: string): Response {
  const doc = `<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>CalmOS</title>
<style>body{font:17px/1.5 system-ui,sans-serif;margin:0;padding:48px 16px;text-align:center;background:#111;color:#eee}.button{display:inline-block;margin-top:8px;padding:12px 24px;border-radius:999px;background:#eee;color:#111;text-decoration:none;font-weight:600}</style>
</head><body>${body}</body></html>`
  return new Response(doc, { status, headers: { 'content-type': 'text/html; charset=utf-8', 'cache-control': 'no-store', 'referrer-policy': 'no-referrer' } })
}

function escapeHtml(text: string): string {
  return text.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;')
}
