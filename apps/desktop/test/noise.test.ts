import { describe, expect, test } from 'bun:test'
import vectors from './vectors/noise-xx-25519-aesgcm-sha256.json'
import { Handshake, keyPairFromPrivate, pairingCode, fingerprint, PROTOCOL_NAME, CipherState } from '../src/core/noise'

const hex = (s: string) => Buffer.from(s, 'hex')

describe('Noise_XX_25519_AESGCM_SHA256 cacophony vectors', () => {
  for (const [index, v] of vectors.vectors.entries()) {
    test(`vector ${index}`, () => {
      expect(v.protocol_name).toBe(PROTOCOL_NAME)
      const initiator = new Handshake(
        true,
        keyPairFromPrivate(hex(v.init_static)),
        hex(v.init_prologue),
        keyPairFromPrivate(hex(v.init_ephemeral)),
      )
      const responder = new Handshake(
        false,
        keyPairFromPrivate(hex(v.resp_static)),
        hex(v.resp_prologue),
        keyPairFromPrivate(hex(v.resp_ephemeral)),
      )
      let initSend: CipherState | null = null
      let initReceive: CipherState | null = null
      let respSend: CipherState | null = null
      let respReceive: CipherState | null = null
      for (const [i, m] of v.messages.entries()) {
        const fromInitiator = i % 2 === 0
        if (i < 3) {
          const [writer, reader] = fromInitiator ? [initiator, responder] : [responder, initiator]
          const sent = writer.writeMessage(hex(m.payload))
          expect(sent.toString('hex')).toBe(m.ciphertext)
          expect(reader.readMessage(sent).toString('hex')).toBe(m.payload)
          if (i === 2) {
            const a = initiator.finish()
            const b = responder.finish()
            expect(a.handshakeHash.toString('hex')).toBe(v.handshake_hash)
            expect(b.handshakeHash.toString('hex')).toBe(v.handshake_hash)
            ;[initSend, initReceive, respSend, respReceive] = [a.send, a.receive, b.send, b.receive]
          }
        } else {
          const writer = fromInitiator ? initSend! : respSend!
          const reader = fromInitiator ? respReceive! : initReceive!
          const sent = writer.encryptWithAd(Buffer.alloc(0), hex(m.payload))
          expect(sent.toString('hex')).toBe(m.ciphertext)
          expect(reader.decryptWithAd(Buffer.alloc(0), sent).toString('hex')).toBe(m.payload)
        }
      }
    })
  }
})

describe('handshake', () => {
  test('rejects a tampered message', () => {
    const a = new Handshake(true, keyPairFromPrivate(Buffer.alloc(32, 1)), Buffer.from('p'))
    const b = new Handshake(false, keyPairFromPrivate(Buffer.alloc(32, 2)), Buffer.from('p'))
    b.readMessage(a.writeMessage(Buffer.alloc(0)))
    const msg2 = b.writeMessage(Buffer.from('{}'))
    msg2[40] ^= 1
    expect(() => a.readMessage(msg2)).toThrow()
  })

  test('different prologues do not agree', () => {
    const a = new Handshake(true, keyPairFromPrivate(Buffer.alloc(32, 1)), Buffer.from('calmos-companion-v1'))
    const b = new Handshake(false, keyPairFromPrivate(Buffer.alloc(32, 2)), Buffer.from('other'))
    b.readMessage(a.writeMessage(Buffer.alloc(0)))
    expect(() => a.readMessage(b.writeMessage(Buffer.alloc(0)))).toThrow()
  })
})

describe('pairing code', () => {
  test('first 4 bytes of SHA-256("calmos-pair" || h), mod 1e6, 6 digits', () => {
    // SHA-256("calmos-pair" || 32 zero bytes) starts with 0x00ff…? Compute independently.
    const h = Buffer.alloc(32)
    const digest = new Bun.CryptoHasher('sha256').update(Buffer.concat([Buffer.from('calmos-pair'), h])).digest()
    const expected = (digest.readUInt32BE(0) % 1_000_000).toString().padStart(6, '0')
    expect(pairingCode(h)).toBe(expected)
    expect(pairingCode(h)).toMatch(/^\d{6}$/)
  })

  test('keeps leading zeros', () => {
    // Search a small space for a hash whose code starts with 0.
    for (let i = 0; i < 2000; i++) {
      const code = pairingCode(Buffer.alloc(32, i % 256).fill(i >> 8, 0, 1))
      if (code.startsWith('0')) {
        expect(code).toHaveLength(6)
        return
      }
    }
    throw new Error('no code with a leading zero found')
  })

  test('both sides of a handshake get the same code', () => {
    const a = new Handshake(true, keyPairFromPrivate(Buffer.alloc(32, 3)), Buffer.from('calmos-companion-v1'))
    const b = new Handshake(false, keyPairFromPrivate(Buffer.alloc(32, 4)), Buffer.from('calmos-companion-v1'))
    b.readMessage(a.writeMessage(Buffer.alloc(0)))
    a.readMessage(b.writeMessage(Buffer.from('{"name":"Pixel"}')))
    b.readMessage(a.writeMessage(Buffer.from('{"mode":"pair"}')))
    expect(pairingCode(a.finish().handshakeHash)).toBe(pairingCode(b.finish().handshakeHash))
  })

  test('fingerprint is 8 bytes of SHA-256 in hex', () => {
    const key = keyPairFromPrivate(Buffer.alloc(32, 5)).publicKey
    expect(fingerprint(key)).toMatch(/^[0-9a-f]{16}$/)
  })
})
