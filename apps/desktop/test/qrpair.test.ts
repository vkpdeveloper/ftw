import { afterEach, describe, expect, test } from 'bun:test'
import { createServer, type Server } from 'node:net'
import { respond } from '../src/core/channel'
import { generateKeyPair, pairingCode } from '../src/core/noise'
import { buildPairUri, parsePairUri, qrProof, qrProofMatches } from '../src/core/pairuri'
import { Peer, type Wire } from '../src/core/peer'
import type { Local, PairResult } from '../src/main/link'
import { QR_LIFETIME_MS, QrPairing } from '../src/main/qrpair'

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

describe('qr pairing asks on the computer', () => {
  const phoneKeys = generateKeyPair()
  const local: Local = { key: generateKeyPair(), name: 'Desk', platform: 'linux', version: '0', features: () => [] }
  const cleanups: (() => void)[] = []
  afterEach(() => {
    for (const cleanup of cleanups.splice(0)) cleanup()
  })

  /** A phone that scanned the code QrPairing shows (or proves a wrong one), and the QrPairing dialing it. */
  async function setup(options: { wrongProof?: boolean } = {}) {
    let secret: Buffer | null = null
    const phone = { peer: null as Peer | null, code: '', hello: {} as Record<string, unknown>, messages: [] as Wire[] }
    let heard: () => void = () => {}
    const nextMessage = () => new Promise<void>((resolve) => (heard = () => resolve()))
    let phoneReady: () => void = () => {}
    const reached = new Promise<void>((resolve) => (phoneReady = () => resolve()))
    const server: Server = createServer((socket) => {
      const proof = secret ? qrProof(options.wrongProof ? range(1, 17) : secret, phoneKeys.publicKey) : undefined
      respond(socket, phoneKeys, Buffer.from(JSON.stringify({ name: 'Pixel', platform: 'android', pairing: true, pairingLeftMs: 120_000, qr: proof })))
        .then(({ channel, initiatorPayload }) => {
          const peer = new Peer(channel, 'phone')
          phone.peer = peer
          phone.code = pairingCode(channel.result.handshakeHash)
          phone.hello = JSON.parse(initiatorPayload.toString()) as Record<string, unknown>
          peer.onMessage = (message) => {
            phone.messages.push(message)
            heard()
          }
          phoneReady()
        })
        .catch(() => {
          // The computer turned this phone away.
        })
    }).listen(0, '127.0.0.1')
    await new Promise((resolve) => server.once('listening', resolve))
    const port = (server.address() as { port: number }).port
    const events = { asked: [] as { code: string; name: string }[], paired: [] as PairResult[], failed: [] as string[] }
    let onAsk: () => void = () => {}
    /** The computer asks and the phone has the session too. */
    const asked = Promise.all([new Promise<void>((resolve) => (onAsk = () => resolve())), reached])
    let onSettled: () => void = () => {}
    const settled = new Promise<void>((resolve) => (onSettled = () => resolve()))
    const qr = new QrPairing({
      local: () => local,
      candidates: () => [{ key: 'lan:pixel', name: 'Pixel', host: '127.0.0.1', port, path: 'lan', paired: false }],
      onAsk: (code, name) => {
        events.asked.push({ code, name })
        onAsk()
      },
      onPaired: (result) => {
        events.paired.push(result)
        onSettled()
      },
      onFailed: (message) => {
        events.failed.push(message)
        onSettled()
      },
    })
    cleanups.push(() => {
      qr.cancel()
      for (const result of events.paired) result.peer.close()
      phone.peer?.close()
      server.close()
    })
    const uri = qr.start()
    secret = parsePairUri(uri ?? '')?.secret ?? null
    return { qr, phone, events, asked, settled, nextMessage }
  }

  const tick = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms))

  test('the code lives as long as the phone pairing window', () => {
    expect(QR_LIFETIME_MS).toBe(2 * 60_000)
  })

  test('shows the code and pairs only after Pair is clicked', async () => {
    const { qr, phone, events, asked, settled, nextMessage } = await setup()
    await asked
    expect(events.asked).toEqual([{ code: phone.code, name: 'Pixel' }])
    expect(phone.hello).toMatchObject({ mode: 'pair', qr: true })
    // Nothing is said or stored until the person confirms, and no new code is shown meanwhile.
    await tick(50)
    expect(phone.messages).toEqual([])
    expect(events.paired).toEqual([])
    expect(qr.start()).toBeNull()

    const message = nextMessage()
    expect(qr.confirm()).toBe(true)
    await message
    expect(phone.messages).toEqual([{ t: 'pair.ok' }])
    phone.peer!.send({ t: 'pair.ok', phoneName: 'Pixel 9' })
    await settled
    expect(events.failed).toEqual([])
    expect(events.paired).toHaveLength(1)
    expect(events.paired[0].phone.name).toBe('Pixel 9')
    expect(events.paired[0].phone.publicKey).toBe(phoneKeys.publicKey.toString('hex'))
  })

  test('Cancel tells the phone no and pairs nothing', async () => {
    const { qr, phone, events, asked, nextMessage } = await setup()
    await asked
    const message = nextMessage()
    qr.cancel()
    await message
    expect(phone.messages).toEqual([{ t: 'pair.no' }])
    await tick(150)
    expect(events.paired).toEqual([])
    expect(events.failed).toEqual([])
    expect(qr.confirm()).toBe(false)
  })

  test('a phone that says pair.ok before the person confirms is turned away', async () => {
    const { phone, events, asked, settled, nextMessage } = await setup()
    await asked
    const message = nextMessage()
    phone.peer!.send({ t: 'pair.ok', phoneName: 'Pixel' })
    await settled
    await message
    expect(events.paired).toEqual([])
    expect(events.failed).toHaveLength(1)
    expect(phone.messages).toEqual([{ t: 'pair.no' }])
  })

  test('a phone without the right proof is never asked about', async () => {
    const { qr, events } = await setup({ wrongProof: true })
    await tick(300)
    expect(events.asked).toEqual([])
    qr.stop()
  })
})
