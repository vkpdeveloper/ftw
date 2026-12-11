// QR pairing (docs/companion-protocol.md, "QR pairing"): the link the
// computer shows as a QR code, and the proof the phone that scanned it sends
// back in handshake message 2. Imports only node:crypto, so tests run it.

import { createHmac, timingSafeEqual } from 'node:crypto'

const PROOF_LABEL = Buffer.from('calmos-qr-phone', 'ascii')

export interface PairUri {
  /** The computer's static X25519 public key. */
  key: Buffer
  /** The one-time secret, 16 bytes when this computer makes it. */
  secret: Buffer
  name: string
  platform: string
}

/** `calmos://pair?v=1&k=…&s=…&n=…&p=…`, key and secret base64url without padding. */
export function buildPairUri({ key, secret, name, platform }: PairUri): string {
  return (
    'calmos://pair?v=1' +
    `&k=${key.toString('base64url')}` +
    `&s=${secret.toString('base64url')}` +
    `&n=${encodeURIComponent(name)}` +
    `&p=${encodeURIComponent(platform)}`
  )
}

/** The fields of a pairing link, or null when [text] is not one. */
export function parsePairUri(text: string): PairUri | null {
  const prefix = 'calmos://pair?'
  if (!text.startsWith(prefix)) return null
  const query = new URLSearchParams(text.slice(prefix.length))
  if (query.get('v') !== '1') return null
  const key = Buffer.from(query.get('k') ?? '', 'base64url')
  const secret = Buffer.from(query.get('s') ?? '', 'base64url')
  if (key.length !== 32 || secret.length < 16) return null
  return { key, secret, name: query.get('n') ?? '', platform: query.get('p') ?? '' }
}

/** hex(HMAC-SHA256(secret, "calmos-qr-phone" || phoneKey)), lowercase. */
export function qrProof(secret: Buffer, phoneKey: Buffer): string {
  return createHmac('sha256', secret).update(PROOF_LABEL).update(phoneKey).digest('hex')
}

/** Whether [proof] (the phone's msg 2 `qr` field) shows it scanned the code holding [secret]. */
export function qrProofMatches(secret: Buffer, phoneKey: Buffer, proof: unknown): boolean {
  if (typeof proof !== 'string') return false
  const expected = Buffer.from(qrProof(secret, phoneKey), 'utf8')
  const given = Buffer.from(proof.toLowerCase(), 'utf8')
  return given.length === expected.length && timingSafeEqual(given, expected)
}
