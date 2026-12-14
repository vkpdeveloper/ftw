import { describe, expect, test } from 'bun:test'
import { accountId, keysFor, pkceChallenge, seal, signToken, unseal, verifyToken } from '../src/keys'

const NOW = Date.UTC(2026, 11, 15)
const DAY = 86_400_000

describe('tokens', async () => {
  const keys = await keysFor('test secret one')
  const account = await accountId(keys, '1234567890')

  test('a fresh token names its account until it expires', async () => {
    const { token, expiresAt } = await signToken(keys, account, NOW)
    expect(expiresAt).toBe(NOW + 30 * DAY)
    expect(await verifyToken(keys, token, NOW)).toBe(account)
    expect(await verifyToken(keys, token, NOW + 30 * DAY - 1000)).toBe(account)
    expect(await verifyToken(keys, token, NOW + 30 * DAY)).toBeNull()
  })

  test('a changed payload or a token from another secret is refused', async () => {
    const { token } = await signToken(keys, account, NOW)
    const [payload, mac] = token.split('.')
    const other = await accountId(keys, 'someone else')
    const forged = `${btoa(JSON.stringify({ v: 1, a: other, x: NOW / 1000 + 9 * DAY })).replace(/=+$/, '')}.${mac}`
    expect(await verifyToken(keys, forged, NOW)).toBeNull()
    expect(await verifyToken(keys, `${payload}.${mac!.slice(0, -2)}AA`, NOW)).toBeNull()
    expect(await verifyToken(await keysFor('test secret two'), token, NOW)).toBeNull()
    expect(await verifyToken(keys, null, NOW)).toBeNull()
    expect(await verifyToken(keys, 'no dot', NOW)).toBeNull()
  })

  test('account ids are 22 characters, stable, and differ per Google account', async () => {
    expect(account).toMatch(/^[A-Za-z0-9_-]{22}$/)
    expect(await accountId(keys, '1234567890')).toBe(account)
    expect(await accountId(keys, '1234567891')).not.toBe(account)
  })
})

describe('sealing', async () => {
  const keys = await keysFor('test secret one')

  test('opens only for its own purpose and before it expires', async () => {
    const sealed = await seal(keys, 'state', { r: 'calmos://relay-auth' }, NOW, 60_000)
    expect((await unseal(keys, 'state', sealed, NOW + 59_000))?.r).toBe('calmos://relay-auth')
    expect(await unseal(keys, 'state', sealed, NOW + 60_000)).toBeNull()
    // A sign-in state cannot be redeemed as a code.
    expect(await unseal(keys, 'code', sealed, NOW)).toBeNull()
  })

  test('a changed byte does not open', async () => {
    const sealed = await seal(keys, 'code', { a: 'x' }, NOW, 60_000)
    const flipped = sealed.slice(0, 20) + (sealed[20] === 'A' ? 'B' : 'A') + sealed.slice(21)
    expect(await unseal(keys, 'code', flipped, NOW)).toBeNull()
  })
})

test('PKCE S256 matches RFC 7636', async () => {
  expect(await pkceChallenge('dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk')).toBe('E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM')
})
