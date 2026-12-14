// The rules behind phone-approved secrets and the phone's SSH key
// (main/secrets.ts, docs/companion-protocol-unlock.md), kept free of Electron
// so they can be tested.
import { createPublicKey, randomBytes } from 'node:crypto'

export const SECRET_CONTEXT = 'calmos-secret-v1'
/** How long a secret or SSH request waits for the person: the phone gives up at 30 s. */
export const SECRET_ASK_MS = 32_000
/** A secret's name, as the CLI or Git gives it. */
export const MAX_NAME = 200
export const MAX_VALUE = 16 * 1024
/** The longest JSON line the secrets socket takes. */
export const MAX_LINE = MAX_VALUE * 2 + 1024

export type SecretApprover = 'phone' | 'touchid' | 'either'
export const SECRET_APPROVERS: readonly SecretApprover[] = ['phone', 'touchid', 'either']

/** What the phone signs when it hands over a secret's key (LinkSecrets.secretPayload). */
export function secretPayload(nonce: string, computer: string, id: string): Buffer {
  return Buffer.from([SECRET_CONTEXT, nonce, computer, id].join('\n'), 'utf8')
}

/** The id the phone files a secret's key under: random, so the phone never learns the secret's name. */
export function newSecretId(): string {
  return 's_' + randomBytes(12).toString('hex')
}

export function validName(name: unknown): name is string {
  // eslint-disable-next-line no-control-regex
  return typeof name === 'string' && name.length > 0 && name.length <= MAX_NAME && !/[\u0000-\u001f\u007f]/.test(name)
}

/**
 * Who answers a request, given the setting and what is there right now.
 * Either: the phone when it is connected and offers secrets, Touch ID otherwise.
 */
export function chooseApprover(mode: SecretApprover, phoneReady: boolean, touchId: boolean): 'phone' | 'touchid' | null {
  if (mode === 'phone') return phoneReady ? 'phone' : null
  if (mode === 'touchid') return touchId ? 'touchid' : null
  if (phoneReady) return 'phone'
  return touchId ? 'touchid' : null
}

export function whyNoApprover(mode: SecretApprover): string {
  if (mode === 'phone') return 'phone not connected'
  if (mode === 'touchid') return 'Touch ID not available'
  return 'phone not connected and Touch ID not available'
}

// ---- the secrets socket (calmos secret, git-credential-calmos) -----------

export type SecretOp = { op: 'get'; name: string; who: string } | { op: 'set'; name: string; value: string } | { op: 'rm'; name: string } | { op: 'ls' }

/** One JSON line from the CLI; null when it is not a request this socket takes. */
export function parseSecretLine(line: string): SecretOp | null {
  if (line.length > MAX_LINE) return null
  let m: unknown
  try {
    m = JSON.parse(line)
  } catch {
    return null
  }
  if (!m || typeof m !== 'object') return null
  const r = m as Record<string, unknown>
  switch (r.op) {
    case 'ls':
      return { op: 'ls' }
    case 'get':
      if (!validName(r.name)) return null
      return { op: 'get', name: r.name, who: typeof r.who === 'string' ? r.who.slice(0, MAX_NAME) : '' }
    case 'set':
      if (!validName(r.name) || typeof r.value !== 'string' || r.value.length === 0 || r.value.length > MAX_VALUE) return null
      return { op: 'set', name: r.name, value: r.value }
    case 'rm':
      if (!validName(r.name)) return null
      return { op: 'rm', name: r.name }
    default:
      return null
  }
}

/** The name Git credentials are kept under: one per protocol and host, as git-credential-calmos asks. */
export function gitCredentialName(protocol: string, host: string): string | null {
  const name = `git:${protocol}://${host}`
  return /^[a-z][a-z0-9+.-]*$/i.test(protocol) && host.length > 0 && validName(name) ? name : null
}

// ---- the SSH agent (draft-miller-ssh-agent) -------------------------------

export const AGENT = {
  FAILURE: 5,
  REQUEST_IDENTITIES: 11,
  IDENTITIES_ANSWER: 12,
  SIGN_REQUEST: 13,
  SIGN_RESPONSE: 14,
} as const

const KEY_TYPE = 'ecdsa-sha2-nistp256'
const CURVE = 'nistp256'
/** The longest agent message this agent reads: a sign request is a key and a session's userauth data. */
export const MAX_AGENT_MESSAGE = 16 * 1024

function sshString(data: Buffer | string): Buffer {
  const body = typeof data === 'string' ? Buffer.from(data, 'utf8') : data
  const length = Buffer.alloc(4)
  length.writeUInt32BE(body.length)
  return Buffer.concat([length, body])
}

function uint32(n: number): Buffer {
  const b = Buffer.alloc(4)
  b.writeUInt32BE(n)
  return b
}

/** Reads SSH strings from [data] in turn; null past the end. */
class Reader {
  private at = 0
  constructor(private readonly data: Buffer) {}
  string(): Buffer | null {
    if (this.at + 4 > this.data.length) return null
    const n = this.data.readUInt32BE(this.at)
    if (this.at + 4 + n > this.data.length) return null
    const out = this.data.subarray(this.at + 4, this.at + 4 + n)
    this.at += 4 + n
    return out
  }
  byte(): number | null {
    return this.at < this.data.length ? this.data[this.at++] : null
  }
  uint32(): number | null {
    if (this.at + 4 > this.data.length) return null
    const n = this.data.readUInt32BE(this.at)
    this.at += 4
    return n
  }
}

/** The phone's P-256 key (base64 SPKI) as an SSH public key blob; null for any other key. */
export function sshKeyBlob(spki: string): Buffer | null {
  try {
    const jwk = createPublicKey({ key: Buffer.from(spki, 'base64'), format: 'der', type: 'spki' }).export({ format: 'jwk' })
    if (jwk.kty !== 'EC' || jwk.crv !== 'P-256' || !jwk.x || !jwk.y) return null
    const point = Buffer.concat([Buffer.from([4]), Buffer.from(jwk.x, 'base64url'), Buffer.from(jwk.y, 'base64url')])
    if (point.length !== 65) return null
    return Buffer.concat([sshString(KEY_TYPE), sshString(CURVE), sshString(point)])
  } catch {
    return null
  }
}

/** The line for authorized_keys, or GitHub's SSH keys page. */
export function sshPublicLine(spki: string, comment: string): string | null {
  const blob = sshKeyBlob(spki)
  return blob ? `${KEY_TYPE} ${blob.toString('base64')} ${comment}` : null
}

/** Splits [buffer] into whole agent messages; rest is what is left for the next read, null when a message is too long. */
export function splitAgentMessages(buffer: Buffer): { messages: Buffer[]; rest: Buffer } | null {
  const messages: Buffer[] = []
  let at = 0
  while (at + 4 <= buffer.length) {
    const n = buffer.readUInt32BE(at)
    if (n === 0 || n > MAX_AGENT_MESSAGE) return null
    if (at + 4 + n > buffer.length) break
    messages.push(buffer.subarray(at + 4, at + 4 + n))
    at += 4 + n
  }
  return { messages, rest: buffer.subarray(at) }
}

export function agentFrame(body: Buffer): Buffer {
  return Buffer.concat([uint32(body.length), body])
}

export function agentFailure(): Buffer {
  return agentFrame(Buffer.from([AGENT.FAILURE]))
}

/** The answer to "which keys do you have": the phone's key, or none. */
export function agentIdentities(blob: Buffer | null, comment: string): Buffer {
  if (!blob) return agentFrame(Buffer.concat([Buffer.from([AGENT.IDENTITIES_ANSWER]), uint32(0)]))
  return agentFrame(Buffer.concat([Buffer.from([AGENT.IDENTITIES_ANSWER]), uint32(1), sshString(blob), sshString(comment)]))
}

/** A sign request's key blob and data, or null when it is not one. */
export function parseSignRequest(message: Buffer): { blob: Buffer; data: Buffer } | null {
  if (message[0] !== AGENT.SIGN_REQUEST) return null
  const r = new Reader(message.subarray(1))
  const blob = r.string()
  const data = r.string()
  if (!blob || !data || r.uint32() === null) return null
  return { blob, data }
}

/** The user an SSH sign-in is for, from its userauth request (RFC 4252 section 7); empty when it is not one. */
export function userauthUser(data: Buffer): string {
  const r = new Reader(data)
  if (!r.string() || r.byte() !== 50) return ''
  const user = r.string()
  if (!user || user.length > MAX_NAME) return ''
  const text = user.toString('utf8')
  // eslint-disable-next-line no-control-regex
  return /[\u0000-\u001f\u007f]/.test(text) ? '' : text
}

function mpint(n: Buffer): Buffer {
  let i = 0
  while (i < n.length - 1 && n[i] === 0) i++
  let body = n.subarray(i)
  if (body.length === 1 && body[0] === 0) body = Buffer.alloc(0)
  else if (body[0] & 0x80) body = Buffer.concat([Buffer.from([0]), body])
  return sshString(body)
}

/** The phone's DER ECDSA signature as the agent's SIGN_RESPONSE; null when the DER is not one. */
export function agentSignature(der: Buffer): Buffer | null {
  // SEQUENCE { INTEGER r, INTEGER s }, all short-form lengths for P-256.
  if (der.length < 8 || der[0] !== 0x30 || der[1] !== der.length - 2 || der[2] !== 0x02) return null
  const rLen = der[3]
  const sAt = 4 + rLen
  if (sAt + 2 > der.length || der[sAt] !== 0x02) return null
  const sLen = der[sAt + 1]
  if (sAt + 2 + sLen !== der.length || rLen === 0 || sLen === 0 || rLen > 33 || sLen > 33) return null
  const r = der.subarray(4, 4 + rLen)
  const s = der.subarray(sAt + 2)
  const signature = Buffer.concat([sshString(KEY_TYPE), sshString(Buffer.concat([mpint(r), mpint(s)]))])
  return agentFrame(Buffer.concat([Buffer.from([AGENT.SIGN_RESPONSE]), sshString(signature)]))
}
