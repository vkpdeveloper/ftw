import { safeStorage, shell } from 'electron'
import { randomBytes } from 'node:crypto'
import { existsSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { createServer, type ServerResponse } from 'node:http'
import type { AddressInfo } from 'node:net'
import { needsRefresh, pkce, RELAY_URL, type RelayAccess } from '../core/relay'
import type { RelayStatus } from '../shared/bridge'

/** How long the browser has to come back from Google. */
const SIGN_IN_MS = 10 * 60_000
const DAY_MS = 24 * 60 * 60_000

interface Saved {
  token: string
  /** Unix ms. */
  expiresAt: number
  account: { id: string; email: string }
}

interface SignIn {
  close(): void
}

/**
 * Signing in to the relay with Google (docs/companion-protocol-relay.md):
 * PKCE through the system browser, back to a loopback port that listens for
 * this one sign-in. The token is kept encrypted with safeStorage and never
 * logged. Signed in is the relay switched on.
 */
export class RelayAuth {
  readonly url = process.env.CALMOS_RELAY_URL || RELAY_URL
  private saved: Saved | null
  private signing: SignIn | null = null
  private error: string | undefined

  /** [changed] runs on every change shown in Settings; [accountChanged] when signing in or out. */
  constructor(
    private readonly file: string,
    private readonly changed: (accountChanged: boolean) => void,
  ) {
    this.saved = load(file)
    void this.refresh()
    setInterval(() => void this.refresh(), DAY_MS).unref()
  }

  status(): Omit<RelayStatus, 'otherAccount'> {
    return { email: this.saved?.account.email ?? null, signingIn: !!this.signing, error: this.error }
  }

  access(): (RelayAccess & { account: string }) | null {
    return this.saved ? { url: this.url, token: this.saved.token, account: this.saved.account.id } : null
  }

  async signIn() {
    this.signing?.close()
    const { verifier, challenge } = pkce()
    const state = randomBytes(16).toString('base64url')
    const server = createServer()
    const timer = setTimeout(() => finish('Sign-in did not finish.'), SIGN_IN_MS)
    const attempt: SignIn = { close: () => finish() }
    const finish = (error?: string, saved?: Saved) => {
      if (this.signing !== attempt) return
      clearTimeout(timer)
      server.close()
      this.signing = null
      this.error = error
      if (saved) this.store(saved)
      this.changed(!!saved)
    }
    this.signing = attempt
    this.error = undefined
    this.changed(false)

    server.on('request', async (request, response) => {
      const url = new URL(request.url ?? '/', 'http://127.0.0.1')
      if (request.method !== 'GET' || url.pathname !== '/relay-auth') return void response.writeHead(404, { connection: 'close' }).end()
      // Anything else on this machine could knock: only the browser carries the state.
      if (this.signing !== attempt || url.searchParams.get('state') !== state) return page(response, false)
      const code = url.searchParams.get('code')
      const saved = code ? await this.redeem(code, verifier) : null
      // Cancelled while the code was traded: nothing is kept.
      page(response, !!saved && this.signing === attempt)
      finish(saved ? undefined : 'Sign-in did not finish.', saved ?? undefined)
    })
    try {
      await new Promise<void>((resolve, reject) => {
        server.once('error', reject)
        server.listen(0, '127.0.0.1', resolve)
      })
      const { port } = server.address() as AddressInfo
      const start = new URL('/v1/auth/start', this.url)
      start.search = new URLSearchParams({ redirect_uri: `http://127.0.0.1:${port}/relay-auth`, code_challenge: challenge, state }).toString()
      // Asked here first, so a relay without Google set up says so now rather than in a browser tab while this waits.
      const answer = await fetch(start, { redirect: 'manual' })
      const google = answer.headers.get('location')
      if (answer.status !== 302 || !google?.startsWith('https://')) {
        return finish(answer.status === 503 ? 'Sign-in is not set up on the relay yet.' : 'Sign-in did not start.')
      }
      if (this.signing === attempt) await shell.openExternal(google)
    } catch {
      finish('Could not reach the relay.')
    }
  }

  cancel() {
    this.signing?.close()
  }

  signOut() {
    this.cancel()
    this.forget()
  }

  /** The relay turned the token away (401). */
  refused() {
    if (!this.saved) return
    this.forget('Your sign-in ended. Sign in again.')
  }

  private async redeem(code: string, verifier: string): Promise<Saved | null> {
    try {
      const answer = await fetch(new URL('/v1/auth/token', this.url), {
        method: 'POST',
        headers: { 'content-type': 'application/json' },
        body: JSON.stringify({ code, verifier }),
      })
      if (!answer.ok) return null
      const body: unknown = await answer.json()
      return savedOf(body)
    } catch {
      return null
    }
  }

  /** At start and once a day: a token with fewer than 10 days left is traded for a new one. */
  private async refresh() {
    const saved = this.saved
    if (!saved || !needsRefresh(saved.expiresAt, Date.now())) return
    try {
      const answer = await fetch(new URL('/v1/auth/refresh', this.url), { method: 'POST', headers: { authorization: `Bearer ${saved.token}` } })
      if (this.saved !== saved) return
      if (answer.status === 401) return this.refused()
      if (!answer.ok) return
      const fresh = savedOf({ ...((await answer.json()) as object), account: saved.account })
      if (fresh && this.saved === saved) this.store(fresh)
    } catch {
      // Offline: tried again tomorrow, or met as a 401 when it ran out.
    }
  }

  private store(saved: Saved) {
    this.saved = saved
    writeFileSync(this.file, safeStorage.encryptString(JSON.stringify(saved)), { mode: 0o600 })
  }

  private forget(error?: string) {
    const had = !!this.saved
    this.saved = null
    this.error = error
    rmSync(this.file, { force: true })
    this.changed(had)
  }
}

function load(file: string): Saved | null {
  try {
    return existsSync(file) ? savedOf(JSON.parse(safeStorage.decryptString(readFileSync(file)))) : null
  } catch {
    return null
  }
}

/** What the relay answered (or the file held), checked: it crossed a network or a disk. */
function savedOf(value: unknown): Saved | null {
  if (typeof value !== 'object' || value === null) return null
  const { token, expiresAt, account } = value as Record<string, unknown>
  if (typeof token !== 'string' || typeof expiresAt !== 'number' || typeof account !== 'object' || account === null) return null
  const { id, email } = account as Record<string, unknown>
  if (typeof id !== 'string' || !id) return null
  return { token, expiresAt, account: { id, email: typeof email === 'string' ? email : '' } }
}

function page(response: ServerResponse, done: boolean) {
  const text = done ? 'Signed in. You can close this tab.' : 'Sign-in did not finish.'
  response.writeHead(200, { 'content-type': 'text/html; charset=utf-8', 'cache-control': 'no-store', connection: 'close' })
  response.end(`<!doctype html><html lang="en"><head><meta charset="utf-8"><title>CalmOS</title></head>
<body style="font:17px/1.5 system-ui,sans-serif;margin:0;padding:48px 16px;text-align:center"><p>${text}</p></body></html>`)
}
