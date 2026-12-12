import { afterEach, describe, expect, test } from 'bun:test'
import { createHash } from 'node:crypto'
import { createServer, connect, type Server } from 'node:net'
import { initiate, respond, MAX_PLAINTEXT } from '../src/core/channel'
import { encodeFrame, FrameReader } from '../src/core/framing'
import { generateKeyPair, pairingCode } from '../src/core/noise'
import { encodeJson, KIND_JSON, KIND_JSON_PART, encodeStreamChunks, LIVE_ACK_EVERY, MAX_STREAM_CHUNK, Peer, PeerError, type Wire } from '../src/core/peer'
import { AccessUnitAssembler, packAccessUnit, FLAG_KEY, FLAG_CONFIG } from '../src/shared/video'

describe('framing', () => {
  test('2-byte big-endian length prefix', () => {
    expect([...encodeFrame(Buffer.from('abc'))]).toEqual([0, 3, 97, 98, 99])
    expect(() => encodeFrame(Buffer.alloc(65536))).toThrow()
  })

  test('reassembles frames split and merged across TCP reads', () => {
    const reader = new FrameReader()
    const bytes = Buffer.concat([encodeFrame(Buffer.from('one')), encodeFrame(Buffer.alloc(300, 7)), encodeFrame(Buffer.alloc(0))])
    const frames: Buffer[] = []
    for (let i = 0; i < bytes.length; i += 5) frames.push(...reader.push(bytes.subarray(i, i + 5)))
    expect(frames.map((f) => f.length)).toEqual([3, 300, 0])
    expect(frames[0].toString()).toBe('one')
  })
})

describe('envelope encoding', () => {
  test('small JSON is one 0x01 message', () => {
    const parts = encodeJson({ t: 'ping' })
    expect(parts).toHaveLength(1)
    expect(parts[0][0]).toBe(KIND_JSON)
    expect(JSON.parse(parts[0].subarray(1).toString())).toEqual({ t: 'ping' })
  })

  test('long JSON splits into 0x03 parts ending with 0x01, each fitting a Noise message', () => {
    const message = { t: 'notif.posted', text: 'x'.repeat(200_000) }
    const parts = encodeJson(message)
    expect(parts.length).toBe(4)
    expect(parts.slice(0, -1).every((p) => p[0] === KIND_JSON_PART)).toBe(true)
    expect(parts.at(-1)![0]).toBe(KIND_JSON)
    expect(parts.every((p) => p.length <= MAX_PLAINTEXT)).toBe(true)
    expect(JSON.parse(Buffer.concat(parts.map((p) => p.subarray(1))).toString())).toEqual(message)
  })

  test('stream chunks carry the id and at most 60 000 bytes', () => {
    const chunks = encodeStreamChunks(7, Buffer.alloc(130_000, 1))
    expect(chunks.map((c) => c.length - 5)).toEqual([60_000, 60_000, 10_000])
    expect(chunks.every((c) => c[0] === 0x02 && c.readUInt32BE(1) === 7)).toBe(true)
    expect(MAX_STREAM_CHUNK).toBe(60_000)
  })
})

describe('video chunker', () => {
  test('splits a large access unit with continuation flags and rebuilds it', () => {
    const au = new Uint8Array(150_000).map((_, i) => i % 251)
    const chunks = packAccessUnit(au, FLAG_KEY, 123_456_789_012)
    expect(chunks.length).toBe(3)
    expect(chunks[0][0]).toBe(FLAG_KEY)
    expect(chunks[1][0]).toBe(FLAG_KEY | 0x80)
    expect(chunks.every((c) => c.length <= 60_000)).toBe(true)
    const assembler = new AccessUnitAssembler()
    const out = chunks.flatMap((c) => assembler.push(c))
    expect(out).toHaveLength(1)
    expect(out[0].key).toBe(true)
    expect(out[0].ptsUs).toBe(123_456_789_012)
    expect(Buffer.from(out[0].data).equals(Buffer.from(au))).toBe(true)
  })

  test('an access unit of exactly one full chunk is released by the next unit', () => {
    const assembler = new AccessUnitAssembler()
    const full = new Uint8Array(60_000 - 8).fill(9)
    expect(assembler.push(packAccessUnit(full, FLAG_CONFIG, 1)[0])).toHaveLength(0)
    const out = assembler.push(packAccessUnit(new Uint8Array([1, 2, 3]), 0, 2)[0])
    expect(out.map((u) => [u.config, u.data.length, u.ptsUs])).toEqual([
      [true, full.length, 1],
      [false, 3, 2],
    ])
  })

  test('drops a continuation whose start was lost', () => {
    const assembler = new AccessUnitAssembler()
    const chunks = packAccessUnit(new Uint8Array(70_000), 0, 5)
    expect(assembler.push(chunks[1])).toHaveLength(0)
  })
})

describe('peer over a real socket', () => {
  let server: Server | null = null
  afterEach(() => server?.close())

  async function waitFor(ready: () => boolean, ms = 3000) {
    const until = Date.now() + ms
    while (!ready() && Date.now() < until) await Bun.sleep(5)
  }

  async function pairOfPeers() {
    const desktopKey = generateKeyPair()
    const phoneKey = generateKeyPair()
    const phoneSide = new Promise<{ peer: Peer; hello: unknown; code: string }>((resolve, reject) => {
      server = createServer(async (socket) => {
        try {
          const { channel, initiatorPayload } = await respond(
            socket,
            phoneKey,
            Buffer.from(JSON.stringify({ name: 'Pixel', platform: 'android', pairing: true })),
          )
          resolve({ peer: new Peer(channel, 'phone'), hello: JSON.parse(initiatorPayload.toString()), code: pairingCode(channel.result.handshakeHash) })
        } catch (error) {
          reject(error)
        }
      }).listen(0)
    })
    await new Promise((r) => server!.once('listening', r))
    const port = (server!.address() as { port: number }).port
    const socket = connect(port, '127.0.0.1')
    await new Promise((r) => socket.once('connect', r))
    const { channel, responderPayload } = await initiate(socket, desktopKey, () =>
      Buffer.from(JSON.stringify({ name: 'Mac', platform: 'macos', mode: 'pair' })),
    )
    const desktop = new Peer(channel, 'desktop')
    const phone = await phoneSide
    return { desktop, phone, responderPayload: JSON.parse(responderPayload.toString()), desktopCode: pairingCode(channel.result.handshakeHash), phoneKey }
  }

  test('handshake payloads, matching codes and the remote key', async () => {
    const { desktop, phone, responderPayload, desktopCode, phoneKey } = await pairOfPeers()
    expect(responderPayload).toEqual({ name: 'Pixel', platform: 'android', pairing: true })
    expect(phone.hello).toEqual({ name: 'Mac', platform: 'macos', mode: 'pair' })
    expect(desktopCode).toBe(phone.code)
    expect(desktop.channel.result.remoteStatic.equals(phoneKey.publicKey)).toBe(true)
    desktop.close()
  })

  test('request gets ok with data, err becomes PeerError, events have no id', async () => {
    const { desktop, phone } = await pairOfPeers()
    const events: Wire[] = []
    phone.peer.onMessage = (m) => {
      if (m.t === 'apps.list') phone.peer.reply(m.id as number, { apps: [{ pkg: 'a', label: 'A' }] })
      else if (m.t === 'sms.threads') phone.peer.replyError(m.id as number, 'unsupported', "This version of CalmOS can't share text messages")
      else events.push(m)
    }
    const ok = await desktop.request('apps.list')
    expect(ok.t).toBe('ok')
    expect(ok.apps).toEqual([{ pkg: 'a', label: 'A' }])
    const err = await desktop.request('sms.threads').catch((e) => e)
    expect(err).toBeInstanceOf(PeerError)
    expect((err as PeerError).code).toBe('unsupported')
    desktop.send({ t: 'notif.dismiss', key: 'k' })
    desktop.send({ t: 'big', text: 'y'.repeat(100_000) })
    await waitFor(() => events.length >= 2)
    expect(events[0]).toEqual({ t: 'notif.dismiss', key: 'k' })
    expect((events[1].text as string).length).toBe(100_000)
    desktop.close()
  })

  test('deltas and steps reach the request that asked', async () => {
    const { desktop, phone } = await pairOfPeers()
    phone.peer.onMessage = (m) => {
      const id = m.id as number
      phone.peer.send({ t: 'chats.step', re: id, stepId: 's1', kind: 'tool', label: 'Checking', state: 'active' })
      phone.peer.send({ t: 'assistant.delta', re: id, text: 'Hel', bubble: true })
      phone.peer.send({ t: 'assistant.delta', re: id + 1, text: 'not mine' })
      phone.peer.send({ t: 'assistant.delta', re: id, text: 'lo' })
      phone.peer.reply(id, {})
    }
    const seen: string[] = []
    await desktop.request('chats.send', { text: 'hi' }, { onProgress: (m) => seen.push(String(m.t === 'chats.step' ? m.stepId : m.text)) })
    expect(seen).toEqual(['s1', 'Hel', 'lo'])
    desktop.close()
  })

  test('stream bytes that arrive with the reply are kept until accepted', async () => {
    const { desktop, phone } = await pairOfPeers()
    const photo = Buffer.from('jpeg bytes here')
    phone.peer.onMessage = (m) => {
      const stream = phone.peer.allocStream()
      expect(stream % 2).toBe(0)
      phone.peer.reply(m.id as number, { stream, name: 'a.jpg', size: photo.length, mime: 'image/jpeg' })
      void phone.peer.sendStream(stream, [photo])
    }
    const reply = await desktop.request('photos.get', { photoId: '1' })
    await Bun.sleep(30)
    const got: Buffer[] = []
    const ok = await new Promise<boolean>((resolve) =>
      desktop.acceptStream(reply.stream as number, { data: (c) => got.push(c), end: resolve }),
    )
    expect(ok).toBe(true)
    expect(Buffer.concat(got).toString()).toBe('jpeg bytes here')
    desktop.close()
  })

  test('streams a file with acks and a matching checksum', async () => {
    const { desktop, phone } = await pairOfPeers()
    const bytes = Buffer.from(Buffer.alloc(9 * 1024 * 1024).map((_, i) => (i * 31) % 256))
    const received: Buffer[] = []
    const done = new Promise<boolean>((resolve) => {
      phone.peer.onMessage = (m) => {
        if (m.t !== 'file.offer') return
        phone.peer.acceptStream(m.stream as number, { data: (c) => received.push(Buffer.from(c)), end: resolve })
      }
    })
    const stream = desktop.allocStream()
    expect(stream % 2).toBe(1)
    desktop.send({ t: 'file.offer', stream, name: 'a.bin', size: bytes.length, mime: 'application/octet-stream' })
    const blocks = function* () {
      for (let i = 0; i < bytes.length; i += 256 * 1024) yield bytes.subarray(i, i + 256 * 1024)
    }
    expect(await desktop.sendStream(stream, blocks())).toBe(true)
    expect(await done).toBe(true)
    const all = Buffer.concat(received)
    expect(createHash('sha256').update(all).digest('hex')).toBe(createHash('sha256').update(bytes).digest('hex'))
    desktop.close()
  })

  test('live video is acked every 32 KB when accepted so, other streams every megabyte', async () => {
    const { desktop, phone } = await pairOfPeers()
    const acks = new Map<number, number[]>()
    const receive = phone.peer.channel.onMessage
    phone.peer.channel.onMessage = (plaintext) => {
      if (plaintext[0] === KIND_JSON) {
        const message = JSON.parse(plaintext.subarray(1).toString())
        if (message.t === 'stream.ack') acks.set(message.stream, [...(acks.get(message.stream) ?? []), message.bytes])
      }
      receive(plaintext)
    }
    const live = phone.peer.allocStream()
    const file = phone.peer.allocStream()
    let got = 0
    desktop.acceptStream(live, { data: (c) => (got += c.length), end: () => {} }, { ackEvery: LIVE_ACK_EVERY })
    desktop.acceptStream(file, { data: (c) => (got += c.length), end: () => {} })
    for (let i = 0; i < 10; i++) {
      phone.peer.sendRawChunk(live, Buffer.alloc(20_000, i))
      phone.peer.sendRawChunk(file, Buffer.alloc(20_000, i))
    }
    await waitFor(() => got >= 400_000 && (acks.get(live)?.length ?? 0) >= 5)
    await Bun.sleep(20)
    expect(acks.get(live)).toEqual([40_000, 80_000, 120_000, 160_000, 200_000])
    expect(acks.has(file)).toBe(false)
    desktop.close()
  })
})

