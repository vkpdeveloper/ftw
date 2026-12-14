// Everything the relay signs or seals, from one secret (RELAY_SECRET).
// Pure WebCrypto, so it runs the same in a Worker and under `bun test`.

const encoder = new TextEncoder()
const decoder = new TextDecoder()

const TOKEN_DAYS = 30
const DAY_MS = 86_400_000

export interface Keys {
  /** HMAC-SHA256 over relay tokens. */
  token: CryptoKey
  /** HMAC-SHA256 that turns a Google account id into the relay's own account id. */
  account: CryptoKey
  /** AES-256-GCM for sign-in state and codes, which only the relay reads back. */
  seal: CryptoKey
}

export function base64url(bytes: Uint8Array): string {
  let binary = ''
  for (const byte of bytes) binary += String.fromCharCode(byte)
  return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '')
}

export function fromBase64url(text: string): Uint8Array<ArrayBuffer> | null {
  if (!/^[A-Za-z0-9_-]*$/.test(text)) return null
  try {
    const binary = atob(text.replace(/-/g, '+').replace(/_/g, '/'))
    const out = new Uint8Array(binary.length)
    for (let i = 0; i < binary.length; i++) out[i] = binary.charCodeAt(i)
    return out
  } catch {
    return null
  }
}

let cached: { secret: string; keys: Promise<Keys> } | null = null

/** The keys for [secret], derived once per isolate. */
export function keysFor(secret: string): Promise<Keys> {
  if (cached?.secret !== secret) cached = { secret, keys: deriveKeys(secret) }
  return cached.keys
}

async function deriveKeys(secret: string): Promise<Keys> {
  const base = await crypto.subtle.importKey('raw', encoder.encode(secret), 'HKDF', false, ['deriveKey'])
  const derive = (info: string, algorithm: { name: string; hash?: string; length: number }, usages: string[]) =>
    crypto.subtle.deriveKey({ name: 'HKDF', hash: 'SHA-256', salt: new Uint8Array(0), info: encoder.encode(info) }, base, algorithm, false, usages)
  const hmac = { name: 'HMAC', hash: 'SHA-256', length: 256 }
  const [token, account, seal] = await Promise.all([
    derive('calmos-relay token', hmac, ['sign', 'verify']),
    derive('calmos-relay account', hmac, ['sign']),
    derive('calmos-relay seal', { name: 'AES-GCM', length: 256 }, ['encrypt', 'decrypt']),
  ])
  return { token, account, seal }
}

/** The relay's id for a Google account: never the Google id itself. 16 bytes, base64url. */
export async function accountId(keys: Keys, googleSub: string): Promise<string> {
  const mac = await crypto.subtle.sign('HMAC', keys.account, encoder.encode(`google:${googleSub}`))
  return base64url(new Uint8Array(mac, 0, 16))
}

const ACCOUNT_RE = /^[A-Za-z0-9_-]{22}$/

/** `base64url(payload) "." base64url(HMAC)`, payload `{"v":1,"a":account,"x":expiry seconds}`. */
export async function signToken(keys: Keys, account: string, nowMs: number): Promise<{ token: string; expiresAt: number }> {
  const expiresAt = nowMs + TOKEN_DAYS * DAY_MS
  const payload = base64url(encoder.encode(JSON.stringify({ v: 1, a: account, x: Math.floor(expiresAt / 1000) })))
  const mac = await crypto.subtle.sign('HMAC', keys.token, encoder.encode(payload))
  return { token: `${payload}.${base64url(new Uint8Array(mac))}`, expiresAt: Math.floor(expiresAt / 1000) * 1000 }
}

/** The account a valid, unexpired token belongs to; null for anything else. */
export async function verifyToken(keys: Keys, token: string | null, nowMs: number): Promise<string | null> {
  if (!token || token.length > 512) return null
  const dot = token.indexOf('.')
  if (dot < 0) return null
  const payload = token.slice(0, dot)
  const mac = fromBase64url(token.slice(dot + 1))
  if (!mac || mac.length !== 32) return null
  if (!(await crypto.subtle.verify('HMAC', keys.token, mac, encoder.encode(payload)))) return null
  const bytes = fromBase64url(payload)
  if (!bytes) return null
  try {
    const claims: unknown = JSON.parse(decoder.decode(bytes))
    if (!isClaims(claims) || claims.x * 1000 <= nowMs) return null
    return claims.a
  } catch {
    return null
  }
}

function isClaims(value: unknown): value is { v: 1; a: string; x: number } {
  if (!value || typeof value !== 'object') return false
  const { v, a, x } = value as Record<string, unknown>
  return v === 1 && typeof a === 'string' && ACCOUNT_RE.test(a) && typeof x === 'number'
}

/**
 * [value] encrypted for the relay alone, for [purpose] only: a sign-in state
 * cannot be passed off as a code. Carries its own expiry ([ttlMs]).
 */
export async function seal(keys: Keys, purpose: 'state' | 'code', value: object, nowMs: number, ttlMs: number): Promise<string> {
  const iv = crypto.getRandomValues(new Uint8Array(12))
  const plain = encoder.encode(JSON.stringify({ ...value, exp: nowMs + ttlMs }))
  const sealed = await crypto.subtle.encrypt({ name: 'AES-GCM', iv, additionalData: encoder.encode(purpose) }, keys.seal, plain)
  const out = new Uint8Array(12 + sealed.byteLength)
  out.set(iv)
  out.set(new Uint8Array(sealed), 12)
  return base64url(out)
}

/** What [seal] made, if it is intact, for [purpose], and not expired. */
export async function unseal(keys: Keys, purpose: 'state' | 'code', text: string | null, nowMs: number): Promise<Record<string, unknown> | null> {
  if (!text || text.length > 4096) return null
  const bytes = fromBase64url(text)
  if (!bytes || bytes.length < 12 + 16) return null
  try {
    const plain = await crypto.subtle.decrypt(
      { name: 'AES-GCM', iv: bytes.subarray(0, 12), additionalData: encoder.encode(purpose) },
      keys.seal,
      bytes.subarray(12),
    )
    const value: unknown = JSON.parse(decoder.decode(plain))
    if (!value || typeof value !== 'object') return null
    const record = value as Record<string, unknown>
    return typeof record.exp === 'number' && record.exp > nowMs ? record : null
  } catch {
    return null
  }
}

/** PKCE S256: base64url(SHA-256(ASCII verifier)). */
export async function pkceChallenge(verifier: string): Promise<string> {
  return base64url(new Uint8Array(await crypto.subtle.digest('SHA-256', encoder.encode(verifier))))
}
