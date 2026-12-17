// The rules behind Unlock with phone and sudo with phone, apart from
// Electron so they can be tested: sealing the password, the bytes the phone
// signs, checking its signatures, the line pam_calmos sends, and when to try.
// See docs/companion-protocol-unlock.md.
import { createCipheriv, createDecipheriv, createECDH, createHash, createHmac, createPublicKey, randomBytes, verify } from 'node:crypto'
import type { Peer } from '../core/peer'
import type { PathKind } from '../shared/bridge'

export const UNLOCK_CONTEXT = 'calmos-unlock-v1'
export const SUDO_CONTEXT = 'calmos-sudo-v1'
export const AUTH_CONTEXT = 'calmos-auth-v1'
/** A round trip slower than this is not a phone beside the computer. */
export const RTT_MAX_MS = 50
/** The phone's beacon must have been heard Close by this lately. */
export const CLOSE_WITHIN_MS = 10_000
/** Between two tries, whatever happened to the first. */
export const TRY_GAP_MS = 30_000
/** After typing, how long the screen has to unlock before it counts as failed. */
export const CONFIRM_MS = 3000
/** Input this recent on the lock screen means someone is there. */
export const PRESENT_IDLE_S = 1
/** pam_calmos waits 20 s by default; the relay gives up a little before. */
export const SUDO_RELAY_MS = 19_000
const MAX_FIELD = 1024

/**
 * The login password, sealed with a fresh random key K. The computer keeps
 * the sealed copy (inside safeStorage too); only the phone keeps K. Neither
 * alone opens it.
 */
export function sealPassword(password: string): { k: Buffer; sealed: string } {
  const k = randomBytes(32)
  const iv = randomBytes(12)
  const cipher = createCipheriv('aes-256-gcm', k, iv)
  const body = Buffer.concat([cipher.update(password, 'utf8'), cipher.final()])
  return {
    k,
    sealed: Buffer.concat([iv, cipher.getAuthTag(), body]).toString('base64'),
  }
}

/** The password, or null when [k] is not the key it was sealed with. */
export function openPassword(k: Buffer, sealed: string): string | null {
  const password = openPasswordBytes(k, sealed)
  if (!password) return null
  try {
    return password.toString('utf8')
  } finally {
    password.fill(0)
  }
}

function openPasswordBytes(k: Buffer, sealed: string): Buffer | null {
  let password: Buffer | undefined
  try {
    const raw = Buffer.from(sealed, 'base64')
    if (k.length !== 32 || raw.length < 28) return null
    const decipher = createDecipheriv('aes-256-gcm', k, raw.subarray(0, 12))
    decipher.setAuthTag(raw.subarray(12, 28))
    password = decipher.update(raw.subarray(28))
    decipher.final()
    return password
  } catch {
    password?.fill(0)
    return null
  }
}

/** What the phone signs to unlock: the nonce, this computer's fingerprint and the time asked. */
export function unlockPayload(nonce: string, computer: string, t: number): Buffer {
  return Buffer.from([UNLOCK_CONTEXT, nonce, computer, String(t)].join('\n'), 'utf8')
}

export function keychainPayload(nonce: string, computer: string): Buffer {
  return Buffer.from(`calmos-keychain-v1\n${nonce}\n${computer}`)
}

/** One fingerprint per login-keychain lock. An old answer cannot unlock a later lock. */
export class KeychainApproval {
  private locked: boolean | undefined
  private asked = false
  private round = 0

  constructor(
    private readonly sealed: string,
    private readonly approveKey: string,
    private readonly computer: string,
    private readonly phone: () => Pick<Peer, 'request'> | string | null,
    private readonly unlock: (password: Buffer) => Promise<void>,
  ) {}

  setLocked(locked: boolean) {
    if (locked === this.locked) return
    this.locked = locked
    this.asked = false
    this.cancel()
  }

  cancel() {
    this.round++
  }

  // An explicit check exercises the same phone request while the keychain is
  // already open. It must never decrypt the password or invoke the helper.
  async ask(mode: 'unlock' | 'check' = 'unlock'): Promise<string | undefined> {
    if (this.locked !== (mode === 'unlock') || this.asked) return
    const peer = this.phone()
    if (!peer || typeof peer === 'string') return peer ?? 'Waiting for phone'
    this.asked = true
    const round = this.round
    const nonce = randomBytes(32).toString('base64')
    try {
      const reply = await peer.request('unlock.keychain', { nonce }, { timeoutMs: 25_000 })
      if (round !== this.round || this.phone() !== peer) return 'Session changed during approval'
      if (!verifySignature(this.approveKey, keychainPayload(nonce, this.computer), reply.sig)) return 'Phone signature did not match'
      if (typeof reply.k !== 'string' || reply.k.length !== 44) return 'Invalid phone key'
      const k = Buffer.from(reply.k, 'base64')
      try {
        if (k.length !== 32) return 'Invalid phone key'
        if (mode === 'check') return 'Fingerprint verified. No password opened'
        const password = openPasswordBytes(k, this.sealed)
        if (!password) return 'Phone key did not match the saved password'
        try {
          await this.unlock(password)
          return 'Password sent to login keychain'
        } finally {
          password.fill(0)
        }
      } finally {
        k.fill(0)
      }
    } catch (error) {
      // Peer errors can include arbitrary text. Only record known categories.
      if (round !== this.round) return 'Session changed during approval'
      if (error instanceof Error) {
        if (/set up unlock/i.test(error.message)) return 'Phone has no unlock key for this Mac'
        if (/fingerprints changed/i.test(error.message)) return 'Phone fingerprints changed'
        if (/notifications/i.test(error.message)) return 'Phone notifications unavailable'
        if (/not approved/i.test(error.message)) return 'Declined or expired on phone'
        if (/fingerprint/i.test(error.message)) return 'Phone fingerprint unavailable'
        if (/same Wi-Fi/i.test(error.message)) return 'Phone rejected the network route'
        if (/did not answer/i.test(error.message)) return 'Phone did not answer'
        if ('code' in error && error.code === 'denied') return 'Phone denied access'
      }
      return 'Approval request failed'
    }
  }
}

/** What the phone signs for sudo, byte for byte as pam_calmos builds it (native/pam_calmos/calmos_core.c). */
export function sudoPayload(nonce: string, user: string, host: string, command: string): Buffer {
  return Buffer.from([SUDO_CONTEXT, nonce, user, host, command].join('\n'), 'utf8')
}

/**
 * What the phone signs for one of macOS's own administrator prompts, byte for
 * byte as the CalmOSAuth plugin builds it (calmos_auth_payload in
 * native/pam_calmos/calmos_core.c): the authorization right asked for and the
 * app asking.
 */
export function authPayload(nonce: string, user: string, host: string, right: string, client: string): Buffer {
  return Buffer.from([AUTH_CONTEXT, nonce, user, host, right, client].join('\n'), 'utf8')
}

/** Whether [spki] is a P-256 public key (base64 SubjectPublicKeyInfo DER), as the phone sends. */
export function isP256Key(spki: unknown): spki is string {
  if (typeof spki !== 'string' || spki.length > 200) return false
  try {
    const key = createPublicKey({
      key: Buffer.from(spki, 'base64'),
      format: 'der',
      type: 'spki',
    })
    return key.asymmetricKeyType === 'ec' && key.asymmetricKeyDetails?.namedCurve === 'prime256v1'
  } catch {
    return false
  }
}

/** Checks an ECDSA P-256 SHA-256 signature (DER, base64) by [spki] over [payload]. */
export function verifySignature(spki: string, payload: Buffer, signature: unknown): boolean {
  if (!isP256Key(spki) || typeof signature !== 'string' || signature.length > 200) return false
  try {
    return verify('sha256', payload, { key: Buffer.from(spki, 'base64'), format: 'der', type: 'spki' }, Buffer.from(signature, 'base64'))
  } catch {
    return false
  }
}

export type PamAsk =
  | {
      kind: 'sudo'
      nonce: string
      user: string
      host: string
      command: string
    }
  | {
      /** One of macOS's own administrator prompts, from the CalmOSAuth plugin. */
      kind: 'auth'
      nonce: string
      user: string
      host: string
      /** The authorization right, e.g. system.preferences.sharing. */
      right: string
      /** The path of the app asking. */
      client: string
    }

const b64 = /^[A-Za-z0-9+/]*={0,2}$/

function field(text: string): string | null {
  if (!b64.test(text)) return null
  const value = Buffer.from(text, 'base64').toString('utf8')
  return value.length <= MAX_FIELD ? value : null
}

/**
 * One line from pam_calmos or the CalmOSAuth plugin:
 * `CALMOS1 <sudo|auth> <nonce> <user> <host> <command>`, the last three base64
 * (calmos_request_line in calmos_core.c). For auth the command is
 * `<right>\n<client>`. Null for anything else.
 */
export function parsePamLine(line: string): PamAsk | null {
  const parts = line.replace(/\r?\n$/, '').split(' ')
  if (parts.length !== 6 || parts[0] !== 'CALMOS1' || (parts[1] !== 'sudo' && parts[1] !== 'auth')) return null
  const [, kind, nonce, user64, host64, command64] = parts
  if (!b64.test(nonce)) return null
  const size = Buffer.from(nonce, 'base64').length
  if (size < 16 || size > 64) return null
  const user = field(user64)
  const host = field(host64)
  const command = field(command64)
  if (!user || host === null || command === null) return null
  if (kind === 'sudo') return { kind: 'sudo', nonce, user, host, command }
  const cut = command.indexOf('\n')
  if (cut <= 0) return null
  const right = command.slice(0, cut)
  const client = command.slice(cut + 1)
  if (!/^[A-Za-z0-9._-]+$/.test(right) || client.includes('\n')) return null
  return { kind: 'auth', nonce, user, host, right, client }
}

/** The answer line pam_calmos reads (calmos_parse_reply): OK and the signature, or NO and why. */
export function pamReply(signature: string | null, why = 'no'): string {
  if (signature && b64.test(signature)) return `OK ${signature}\n`
  return `NO ${why.replace(/[^\x20-\x7e]/g, ' ').slice(0, 120)}\n`
}

/**
 * The answer line the CalmOSAuth plugin reads (calmos_parse_auth_reply): OK,
 * the signature and the login password as base64, or NO and why.
 */
export const SEAL_CONTEXT = 'calmos-seal-v1'
/** SubjectPublicKeyInfo for a P-256 key: this fixed header, then the 65-byte point. */
const P256_SPKI_HEADER = Buffer.from('3059301306072a8648ce3d020106082a8648ce3d030107034200', 'hex')
/** The longest login password the plugin takes (CALMOS_MAX_PASSWORD). */
export const MAX_AUTH_PASSWORD = 1024

/** The point inside a base64 P-256 SubjectPublicKeyInfo, or null for anything else. */
export function p256Point(spkiB64: string): Buffer | null {
  if (!b64.test(spkiB64)) return null
  const der = Buffer.from(spkiB64, 'base64')
  if (der.length !== P256_SPKI_HEADER.length + 65 || !der.subarray(0, P256_SPKI_HEADER.length).equals(P256_SPKI_HEADER) || der[P256_SPKI_HEADER.length] !== 4) {
    return null
  }
  return der.subarray(P256_SPKI_HEADER.length)
}

function sealKey(label: string, z: Buffer, point: Buffer): Buffer {
  return createHash('sha256').update(`${SEAL_CONTEXT} ${label}\0`).update(z).update(point).digest()
}

/**
 * Seals the login password to the CalmOSAuth plugin's root-only key
 * (calmos-seal-v1, native/pam_calmos/calmos_seal.h), bound to one request's
 * nonce. Any process running as the user can ask this app over its socket,
 * so the password never leaves in the clear: only the plugin, as root, can
 * open it. [ephemeral] and [iv] are for tests. Null when the key or password
 * is unusable.
 */
export function sealForPlugin(spkiB64: string, nonce: string, password: string, ephemeral?: Buffer, iv?: Buffer): string | null {
  const point = p256Point(spkiB64)
  const plain = Buffer.from(password, 'utf8')
  if (!point || plain.length === 0 || plain.length > MAX_AUTH_PASSWORD || plain.includes(0)) return null
  const ecdh = createECDH('prime256v1')
  if (ephemeral) ecdh.setPrivateKey(ephemeral)
  else ecdh.generateKeys()
  const e = ecdh.getPublicKey()
  let z: Buffer
  try {
    z = ecdh.computeSecret(point)
  } catch {
    return null
  }
  const kEnc = sealKey('enc', z, e)
  const kMac = sealKey('mac', z, e)
  const v = iv ?? randomBytes(16)
  const cipher = createCipheriv('aes-256-cbc', kEnc, v)
  const c = Buffer.concat([cipher.update(plain), cipher.final()])
  const aad = Buffer.from(nonce, 'utf8')
  const len = Buffer.alloc(4)
  len.writeUInt32BE(aad.length)
  const t = createHmac('sha256', kMac).update(len).update(aad).update(e).update(v).update(c).digest()
  const sealed = Buffer.concat([e, v, c, t]).toString('base64')
  for (const b of [plain, z, kEnc, kMac]) b.fill(0)
  return sealed
}

/** The reply to an "auth" line: the phone's signature and the password sealed to the plugin (sealForPlugin). */
export function authReply(signature: string | null, sealed: string | null, why = 'no'): string {
  if (signature && b64.test(signature) && sealed && b64.test(sealed)) {
    return `OK ${signature} ${sealed}\n`
  }
  return pamReply(null, why)
}

/**
 * Words the phone shows for an administrator prompt: the app's name from its
 * path, and what the right is about.
 */
export function authAsker(client: string): string {
  const app = /([^/]+)\.app(?:\/|$)/.exec(client)
  if (app) return app[1]
  const last = client.split('/').filter(Boolean).pop()
  return last && last !== '?' ? last : 'An app'
}

export interface TryState {
  now: number
  /** The computer's screen is locked. */
  locked: boolean
  /** Seconds since the last keyboard or mouse input. */
  idleS: number
  /** This lock already had its one try. */
  triedThisLock: boolean
  lastTryAt: number
  /** When the phone's beacon was last heard Close by; null when never. */
  closeAt: number | null
  /** How the phone is connected now; null when it is not. */
  path: PathKind | null
  /** The phone's hello lists `unlock`. */
  phoneOffers: boolean
  /** Unlock with phone is set up for this phone here. */
  setUp: boolean
}

/** Whether to watch the lock screen at all: only while locked, and only once Unlock with phone is set up. */
export function pollWanted(locked: boolean, setUp: boolean): boolean {
  return locked && setUp
}

/** Why not to try now, or null to try. One try per lock, someone at the keys, the phone close by and on a near link. */
export function whyNot(s: TryState): string | null {
  if (!s.setUp) return 'not set up'
  if (!s.locked) return 'not locked'
  if (s.triedThisLock) return 'tried this lock'
  if (s.now - s.lastTryAt < TRY_GAP_MS) return 'tried lately'
  if (s.idleS > PRESENT_IDLE_S) return 'nobody at the keys'
  if (s.path === null) return 'phone not connected'
  // Unlock answers only over the cable or the same Wi-Fi: Tailscale and the relay reach a phone anywhere.
  if (s.path === 'tailscale' || s.path === 'relay') return 'phone not near'
  if (!s.phoneOffers) return 'phone does not offer it'
  if (s.closeAt === null || s.now - s.closeAt > CLOSE_WITHIN_MS) return 'phone not close by'
  return null
}

// ---- admin prompts: is the plugin really there ------------------------------

/**
 * What install-mac-auth.sh writes as $STATE/version: 3 also records when the
 * phone approved but the Mac turned the saved password down, 2 wraps every
 * admin right macOS lets a plugin answer, 1 (#259) only 13.
 */
export const AUTH_INSTALL_VERSION = 3
/** Below this an install covers only some admin prompts, and Settings offers Update. */
export const AUTH_COVERS_ALL_VERSION = 2

/**
 * How one admin prompt went: approved on the phone and the Mac took the
 * password; checking, the phone approved and the Mac was still checking the
 * saved password (it stays so when the Mac turned it down); or password.
 */
export type AuthOutcome = 'approved' | 'checking' | 'password'

/** The last admin prompt CalmOSAuth saw, from $STATE/last ("<unix s>\t<right>\t<client>\t<outcome>\t<why>"). */
export interface AuthLast {
  at: number
  right: string
  client: string
  outcome: AuthOutcome
  why: string
}

export function parseAuthLast(text: string): AuthLast | null {
  const parts = text.replace(/\n+$/, '').split('\t')
  if (parts.length !== 5) return null
  const [at, right, client, outcome, why] = parts
  if (!/^\d{1,12}$/.test(at) || (outcome !== 'approved' && outcome !== 'checking' && outcome !== 'password')) return null
  return { at: Number(at) * 1000, right, client, outcome, why }
}

/** The Mac checks the saved password in well under this; a prompt still "checking" after it was turned down. */
export const AUTH_CHECK_MS = 30_000

/**
 * The line Settings shows about the last admin prompt. [recorded] says the
 * prompt's right is in $STATE/recorded, so its phone rule ends in
 * CalmOSAuth:done: only there does a stale "checking" mean the Mac turned the
 * saved password down. Anywhere else it may just have no done to record it.
 */
export function authLastWords(last: AuthLast, asker: string, phoneName: string | undefined, now: number, recorded: boolean): string {
  const phone = phoneName ?? 'your phone'
  if (last.outcome === 'password') return `The last admin prompt, from ${asker}, asked for your password because ${authWhyWords(last.why, phoneName)}`
  if (last.outcome === 'checking' && recorded && now - last.at >= AUTH_CHECK_MS)
    return `The last admin prompt, from ${asker}, was approved on ${phone}, but the Mac didn't take the password CalmOS keeps, so it asked for yours. If you changed your Mac password, set up Unlock this Mac with my phone again.`
  return `The last admin prompt, from ${asker}, was approved on ${phone}`
}

/** What the app can see of the installed plugin, read without root. */
export interface AuthHealth {
  /** /Library/Security/SecurityAgentPlugins/CalmOSAuth.bundle is there. */
  plugin: boolean
  /** /etc/calmos/auth.pub is there, root-owned. */
  key: boolean
  /** $STATE/version: 0 when missing (#259 wrote none). */
  version: number
  /** A right the installer always wraps still asks CalmOSAuth; null when not checked yet. */
  wrapped: boolean | null
  /** $STATE/stopped: macOS stopped taking new rules before every right was wrapped. */
  stopped?: boolean
}

/** The phone side, as the app sees it now. */
export interface AuthPhone {
  name?: string
  connected: boolean
  /** The phone offers 'unlock' for this Mac: Unlock this computer on, and its screen lock is secure. */
  offersUnlock: boolean
}

/**
 * Why admin prompts can't reach the phone right now, in words for Settings, or
 * null when nothing is wrong. [update] means turning it on again (the installer) fixes it.
 */
export function authProblem(h: AuthHealth, phone: AuthPhone): { words: string; update: boolean } | null {
  const name = phone.name ?? 'your phone'
  if (!h.plugin || !h.key || h.wrapped === false)
    return { words: 'macOS took out the part that asks your phone, which can happen with a macOS update. Press Fix to put it back.', update: true }
  if (h.version < AUTH_COVERS_ALL_VERSION)
    return { words: 'This covers only some admin prompts, so others still ask for your password. Press Update to cover all of them.', update: true }
  if (h.stopped)
    return {
      words: 'macOS stopped taking changes before every admin prompt was covered, so some still ask for your password. Press Update to try again.',
      update: true,
    }
  if (!phone.connected) return { words: `${name} isn't connected, so admin prompts ask for your password`, update: false }
  if (!phone.offersUnlock)
    return { words: `Turn on Unlock this computer for this Mac on ${name}, in Settings > Computers. Until then admin prompts ask for your password.`, update: false }
  return null
}

/** Plain words for why one admin prompt went to the password (CalmOSAuth's or the app's reason). */
export function authWhyWords(why: string, phoneName = 'your phone'): string {
  if (/not approved|timed out|cancel/i.test(why)) return `it wasn't approved on ${phoneName} in time`
  if (/phone not connected/.test(why)) return `${phoneName} wasn't connected`
  if (/no CalmOS app/.test(why)) return "CalmOS wasn't running"
  if (/another user/.test(why)) return 'it asked for another user'
  if (/set up unlock again|bad signature/.test(why)) return 'Unlock with phone needs setting up again'
  if (/off and on again|no usable/.test(why)) return 'this needs turning off and on again'
  if (/admin prompts with phone are off/.test(why)) return 'admin prompts with phone were off'
  return 'something went wrong'
}
