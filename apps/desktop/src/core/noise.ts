// Noise_XX_25519_AESGCM_SHA256, revision 34 of the Noise spec.
// Only the XX pattern without PSK is needed, so the token list is fixed.
import {
  createCipheriv,
  createDecipheriv,
  createHash,
  createHmac,
  createPrivateKey,
  createPublicKey,
  diffieHellman,
  generateKeyPairSync,
} from 'node:crypto'

export const PROTOCOL_NAME = 'Noise_XX_25519_AESGCM_SHA256'
const DHLEN = 32
const HASHLEN = 32
const TAGLEN = 16
export const MAX_MESSAGE = 65535
// The spec reserves 2^64-1; the companion protocol closes well before that.
const MAX_NONCE = 2n ** 63n
const EMPTY = Buffer.alloc(0)

const PKCS8_PREFIX = Buffer.from('302e020100300506032b656e04220420', 'hex')
const SPKI_PREFIX = Buffer.from('302a300506032b656e032100', 'hex')

export interface KeyPair {
  publicKey: Buffer
  privateKey: Buffer
}

export function generateKeyPair(): KeyPair {
  const pair = generateKeyPairSync('x25519')
  return {
    publicKey: pair.publicKey.export({ format: 'der', type: 'spki' }).subarray(SPKI_PREFIX.length),
    privateKey: pair.privateKey.export({ format: 'der', type: 'pkcs8' }).subarray(PKCS8_PREFIX.length),
  }
}

export function keyPairFromPrivate(privateKey: Buffer): KeyPair {
  const pub = createPublicKey(privateKeyObject(privateKey))
  return { privateKey, publicKey: pub.export({ format: 'der', type: 'spki' }).subarray(SPKI_PREFIX.length) }
}

function privateKeyObject(raw: Buffer) {
  return createPrivateKey({ key: Buffer.concat([PKCS8_PREFIX, raw]), format: 'der', type: 'pkcs8' })
}

function dh(pair: KeyPair, publicKey: Buffer): Buffer {
  return diffieHellman({
    privateKey: privateKeyObject(pair.privateKey),
    publicKey: createPublicKey({ key: Buffer.concat([SPKI_PREFIX, publicKey]), format: 'der', type: 'spki' }),
  })
}

const sha256 = (...parts: Buffer[]) => createHash('sha256').update(Buffer.concat(parts)).digest()
const hmac = (key: Buffer, ...parts: Buffer[]) => createHmac('sha256', key).update(Buffer.concat(parts)).digest()

function hkdf(ck: Buffer, ikm: Buffer): [Buffer, Buffer] {
  const temp = hmac(ck, ikm)
  const out1 = hmac(temp, Buffer.from([1]))
  const out2 = hmac(temp, out1, Buffer.from([2]))
  return [out1, out2]
}

function nonce(n: bigint): Buffer {
  const out = Buffer.alloc(12)
  out.writeBigUInt64BE(n, 4)
  return out
}

export class CipherState {
  private k: Buffer | null = null
  private n = 0n

  constructor(key?: Buffer) {
    if (key) this.k = key
  }

  get hasKey(): boolean {
    return this.k !== null
  }

  encryptWithAd(ad: Buffer, plaintext: Buffer): Buffer {
    if (!this.k) return plaintext
    return this.seal(ad, plaintext, null)
  }

  /** A transport frame in one buffer: the 2-byte length, then the message encrypted with an empty AD. */
  encryptFrame(plaintext: Buffer): Buffer {
    if (!this.k) throw new Error('no key')
    if (plaintext.length + TAGLEN > MAX_MESSAGE) throw new Error(`frame too long: ${plaintext.length + TAGLEN}`)
    const header = Buffer.allocUnsafe(2)
    header.writeUInt16BE(plaintext.length + TAGLEN)
    return this.seal(EMPTY, plaintext, header)
  }

  private seal(ad: Buffer, plaintext: Buffer, header: Buffer | null): Buffer {
    if (this.n >= MAX_NONCE) throw new Error('nonce exhausted')
    const cipher = createCipheriv('aes-256-gcm', this.k!, nonce(this.n))
    cipher.setAAD(ad)
    const body = cipher.update(plaintext)
    const final = cipher.final()
    const parts = [body, final, cipher.getAuthTag()]
    const out = Buffer.concat(header ? [header, ...parts] : parts)
    this.n += 1n
    return out
  }

  decryptWithAd(ad: Buffer, ciphertext: Buffer): Buffer {
    if (!this.k) return ciphertext
    if (this.n >= MAX_NONCE) throw new Error('nonce exhausted')
    if (ciphertext.length < TAGLEN) throw new Error('message too short')
    const decipher = createDecipheriv('aes-256-gcm', this.k, nonce(this.n))
    decipher.setAAD(ad)
    decipher.setAuthTag(ciphertext.subarray(ciphertext.length - TAGLEN))
    const body = decipher.update(ciphertext.subarray(0, ciphertext.length - TAGLEN))
    // final() checks the tag; for GCM it has no bytes left over, so the body needs no copy.
    const rest = decipher.final()
    this.n += 1n
    return rest.length ? Buffer.concat([body, rest]) : body
  }
}

class SymmetricState {
  private ck: Buffer
  h: Buffer
  cipher = new CipherState()

  constructor(protocolName: string) {
    const name = Buffer.from(protocolName, 'ascii')
    this.h = name.length <= HASHLEN ? Buffer.concat([name, Buffer.alloc(HASHLEN - name.length)]) : sha256(name)
    this.ck = this.h
  }

  mixKey(ikm: Buffer) {
    const [ck, k] = hkdf(this.ck, ikm)
    this.ck = ck
    this.cipher = new CipherState(k)
  }

  mixHash(data: Buffer) {
    this.h = sha256(this.h, data)
  }

  encryptAndHash(plaintext: Buffer): Buffer {
    const out = this.cipher.encryptWithAd(this.h, plaintext)
    this.mixHash(out)
    return out
  }

  decryptAndHash(ciphertext: Buffer): Buffer {
    const out = this.cipher.decryptWithAd(this.h, ciphertext)
    this.mixHash(ciphertext)
    return out
  }

  split(): [CipherState, CipherState] {
    const [k1, k2] = hkdf(this.ck, Buffer.alloc(0))
    return [new CipherState(k1), new CipherState(k2)]
  }
}

type Token = 'e' | 's' | 'ee' | 'es' | 'se'
const XX: Token[][] = [['e'], ['e', 'ee', 's', 'es'], ['s', 'se']]

export interface HandshakeResult {
  send: CipherState
  receive: CipherState
  /** Final handshake hash, used for the pairing code. */
  handshakeHash: Buffer
  remoteStatic: Buffer
}

export class Handshake {
  private readonly ss: SymmetricState
  private e: KeyPair | null
  private re: Buffer | null = null
  private rs: Buffer | null = null
  private step = 0

  constructor(
    readonly initiator: boolean,
    private readonly s: KeyPair,
    prologue: Buffer,
    /** Fixed ephemeral key, only for test vectors. */
    ephemeral?: KeyPair,
  ) {
    this.ss = new SymmetricState(PROTOCOL_NAME)
    this.ss.mixHash(prologue)
    this.e = ephemeral ?? null
  }

  get done(): boolean {
    return this.step === XX.length
  }

  /** True when the next message is ours to write. */
  get myTurn(): boolean {
    return (this.step % 2 === 0) === this.initiator
  }

  writeMessage(payload: Buffer): Buffer {
    if (!this.myTurn || this.done) throw new Error('not our turn')
    const out: Buffer[] = []
    for (const token of XX[this.step]) {
      switch (token) {
        case 'e':
          this.e ??= generateKeyPair()
          out.push(this.e.publicKey)
          this.ss.mixHash(this.e.publicKey)
          break
        case 's':
          out.push(this.ss.encryptAndHash(this.s.publicKey))
          break
        default:
          this.ss.mixKey(this.dhFor(token))
      }
    }
    out.push(this.ss.encryptAndHash(payload))
    this.step++
    const message = Buffer.concat(out)
    if (message.length > MAX_MESSAGE) throw new Error('handshake message too long')
    return message
  }

  readMessage(message: Buffer): Buffer {
    if (this.myTurn || this.done) throw new Error('not their turn')
    let offset = 0
    const take = (n: number) => {
      if (offset + n > message.length) throw new Error('handshake message too short')
      const part = message.subarray(offset, offset + n)
      offset += n
      return part
    }
    for (const token of XX[this.step]) {
      switch (token) {
        case 'e':
          this.re = Buffer.from(take(DHLEN))
          this.ss.mixHash(this.re)
          break
        case 's':
          this.rs = this.ss.decryptAndHash(take(this.ss.cipher.hasKey ? DHLEN + TAGLEN : DHLEN))
          break
        default:
          this.ss.mixKey(this.dhFor(token))
      }
    }
    const payload = this.ss.decryptAndHash(message.subarray(offset))
    this.step++
    return payload
  }

  /** The remote static key, known once their `s` token has been read. */
  get remoteStatic(): Buffer | null {
    return this.rs
  }

  finish(): HandshakeResult {
    if (!this.done || !this.rs) throw new Error('handshake not finished')
    const [c1, c2] = this.ss.split()
    return {
      send: this.initiator ? c1 : c2,
      receive: this.initiator ? c2 : c1,
      handshakeHash: this.ss.h,
      remoteStatic: this.rs,
    }
  }

  private dhFor(token: 'ee' | 'es' | 'se'): Buffer {
    const { e, re, rs } = this
    if (!e || !re) throw new Error('missing ephemeral key')
    if (token === 'ee') return dh(e, re)
    // es: initiator's e with responder's s. se: initiator's s with responder's e.
    const useEphemeral = (token === 'es') === this.initiator
    if (!useEphemeral) return dh(this.s, re)
    if (!rs) throw new Error('missing remote static key')
    return dh(e, rs)
  }
}

export const fingerprint = (publicKey: Buffer) => sha256(publicKey).subarray(0, 8).toString('hex')

/** The 6-digit code both screens show while pairing. */
export function pairingCode(handshakeHash: Buffer): string {
  const digest = sha256(Buffer.from('calmos-pair', 'ascii'), handshakeHash)
  return (digest.readUInt32BE(0) % 1_000_000).toString().padStart(6, '0')
}
