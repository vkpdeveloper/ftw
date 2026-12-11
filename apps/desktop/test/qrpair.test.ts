import { describe, expect, test } from 'bun:test'
import { buildPairUri, parsePairUri, qrProof, qrProofMatches } from '../src/core/pairuri'

const range = (from: number, to: number) => Buffer.from(Array.from({ length: to - from }, (_, i) => from + i))
const secret = range(0, 16)
const phoneKey = range(32, 64)

describe('qr proof', () => {
  test('matches the phone test vector', () => {
    expect(qrProof(secret, phoneKey)).toBe('9c0197ccdad9fe304bf6dce37bb00dcea835bd259a7950038fae188915caaf5a')
  })

  test('accepts only the right proof', () => {
    const proof = qrProof(secret, phoneKey)
    expect(qrProofMatches(secret, phoneKey, proof)).toBe(true)
    expect(qrProofMatches(secret, phoneKey, proof.toUpperCase())).toBe(true)
    expect(qrProofMatches(secret, range(33, 65), proof)).toBe(false)
    expect(qrProofMatches(range(1, 17), phoneKey, proof)).toBe(false)
    expect(qrProofMatches(secret, phoneKey, proof.slice(2))).toBe(false)
    expect(qrProofMatches(secret, phoneKey, undefined)).toBe(false)
    expect(qrProofMatches(secret, phoneKey, true)).toBe(false)
  })
})

describe('pair uri', () => {
  test('builds the phone format', () => {
    const uri = buildPairUri({ key: phoneKey, secret, name: "Vee's Mac & co", platform: 'macos' })
    expect(uri).toBe(
      'calmos://pair?v=1&k=ICEiIyQlJicoKSorLC0uLzAxMjM0NTY3ODk6Ozw9Pj8&s=AAECAwQFBgcICQoLDA0ODw' +
        "&n=Vee's%20Mac%20%26%20co&p=macos",
    )
  })

  test('round trips', () => {
    const uri = buildPairUri({ key: phoneKey, secret, name: 'Desk + 1 / ünï', platform: 'linux' })
    const parsed = parsePairUri(uri)
    expect(parsed).not.toBeNull()
    expect(parsed!.key.equals(phoneKey)).toBe(true)
    expect(parsed!.secret.equals(secret)).toBe(true)
    expect(parsed!.name).toBe('Desk + 1 / ünï')
    expect(parsed!.platform).toBe('linux')
  })

  test('rejects other links', () => {
    expect(parsePairUri('https://calmos.app/pair?v=1')).toBeNull()
    expect(parsePairUri('calmos://pair?v=2&k=ICEiIyQlJicoKSorLC0uLzAxMjM0NTY3ODk6Ozw9Pj8&s=AAECAwQFBgcICQoLDA0ODw')).toBeNull()
    expect(parsePairUri('calmos://pair?v=1&k=AAEC&s=AAECAwQFBgcICQoLDA0ODw')).toBeNull()
  })
})
