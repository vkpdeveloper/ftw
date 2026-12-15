import { expect, test } from 'bun:test'
import { allowedRedirect, googleIdentity, start } from '../src/auth'
import type { Env } from '../src/env'
import { keysFor } from '../src/keys'

test('a sign-in may only return to the phone scheme or a loopback port', () => {
  expect(allowedRedirect('calmos://relay-auth')).toBe(true)
  expect(allowedRedirect('http://127.0.0.1:53682/relay-auth')).toBe(true)
  expect(allowedRedirect('http://127.0.0.1:80/relay-auth')).toBe(false)
  expect(allowedRedirect('http://127.0.0.1:99999/relay-auth')).toBe(false)
  expect(allowedRedirect('http://localhost:53682/relay-auth')).toBe(false)
  expect(allowedRedirect('https://evil.example/relay-auth')).toBe(false)
  expect(allowedRedirect('calmos://relay-auth/../x')).toBe(false)
  expect(allowedRedirect(null)).toBe(false)
})

const NOW = Date.UTC(2026, 11, 15)
const CLIENT = 'client.apps.googleusercontent.com'

function idToken(claims: Record<string, unknown>) {
  const part = (value: object) => btoa(JSON.stringify(value)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '')
  return { id_token: `${part({ alg: 'RS256' })}.${part(claims)}.sig` }
}

const good = { iss: 'https://accounts.google.com', aud: CLIENT, exp: NOW / 1000 + 3600, sub: '1087', email: 'a@example.com' }

test('the ID token must be for this relay, from Google, and current', () => {
  expect(googleIdentity(idToken(good), CLIENT, NOW)).toEqual({ sub: '1087', email: 'a@example.com' })
  expect(googleIdentity(idToken({ ...good, iss: 'https://evil.example' }), CLIENT, NOW)).toBeNull()
  expect(googleIdentity(idToken({ ...good, aud: 'other' }), CLIENT, NOW)).toBeNull()
  expect(googleIdentity(idToken({ ...good, exp: NOW / 1000 - 1 }), CLIENT, NOW)).toBeNull()
  expect(googleIdentity(idToken({ ...good, sub: '' }), CLIENT, NOW)).toBeNull()
  expect(googleIdentity({}, CLIENT, NOW)).toBeNull()
})

test('sign-in started on pages.dev sends Google back to the address its OAuth client lists', async () => {
  const env = { GOOGLE_CLIENT_ID: CLIENT, GOOGLE_CLIENT_SECRET: 'x', SIGN_IN_ORIGIN: 'https://relay.workers.dev' } as Env
  const url = new URL(`https://relay.pages.dev/v1/auth/start?redirect_uri=calmos://relay-auth&code_challenge=${'a'.repeat(43)}&state=abcdefgh`)
  const response = await start(url, env, await keysFor('test secret'))
  const google = new URL(response.headers.get('location') ?? '')
  expect(google.searchParams.get('redirect_uri')).toBe('https://relay.workers.dev/v1/auth/callback')
})
