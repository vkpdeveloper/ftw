import { describe, expect, test } from 'bun:test'
import { createHash } from 'node:crypto'
import { deflateRawSync } from 'node:zlib'
import type { SecureChannel } from '../src/core/channel'
import { MAX_PLAINTEXT } from '../src/core/channel'
import { MIN_DEFLATE, ReplyCache, SAME, ZJSON, deflateBody, replyHash, sameReply, stableJson } from '../src/core/lean'
import { decodeJson, encodeJson, KIND_JSON, KIND_JSON_PART, KIND_JSON_Z, MAX_JSON, Peer, type Wire } from '../src/core/peer'

// The same 2147-byte calllog.list reply, raw-DEFLATE compressed by Node's zlib (deflateRawSync) and by
// java.util.zip.Deflater(DEFAULT_COMPRESSION, nowrap = true) as the phone does, each as one 0x04
// plaintext. app/src/test/java/com/vkpdeveloper/ftw/link/LinkLeanTest.kt holds the same two.
const NODE_FRAME = [
  '049d954b6ac3301040af62665b2ff499d1c7dbae4a6917dd962e94540d26b15d9c6411428e51e8157a8edea42729f9404c8b',
  '3391b493300ff11e636d610515747328a18f50e912a661b15842f5bc8576dd4c620f15dc78597887240aa9841050421b9a08',
  '153cc4d887e26e137b2861b579df9f35f572195ff7fb7aff8db486c8a138ac5d3946d5f64cbd0f93ba2f9e427786d6edb46b',
  'ea76f6072b90c15a3c636fc3dbf757f1f3f9513c867a70e16ebd9a75ffd8d6b8cb6c2965ba08ab1543459721c278c3601de5',
  '8a3047f4385b29952ec228269d229f21821c534d79932b828869a7b54e17419249a7adc81081470fe3581436570422d30e11',
  'd345a060d2a1931922b465aa9174b922b466da1151ba087d2c7781ea55860865986a46f95c114a31ed8c31e922a467d259a1',
  '33444862aa5914b9220eefe345b61d8cddb522c4e9fd1ca53a3918b8ab4588d34f621c4b83894b13214e26762fbb5f',
].join('')
const JAVA_FRAME = [
  '049dd1cf4ac34010c7f157097b358799ddd97fbd7a12d18357f1b0adb1049b4492f4504a1f43f0157c0edfc427712b4245d1',
  '6127b7a6c38ff0f9eed5ac166a7854b51a1bb530b55aa5cd66528bdbbdeab7ddb219f3df6711ab18c842851a00f26d9fba7c',
  'adae9a664cd5c52e5fd56ade3d1ddf75ed3435f7c7dfedf106bdb336107c3e87faaf55e34fab9769d98ed54d1a4ea36dbf1a',
  'bab65fff980562663d9d66cfd3c3db6bf5fef25c5da7f6db070fdb793dfcdaf62efcbf8d88e510de6866958200c245c7cc06',
  '2b85708e69979f7208a79974da4601840d4c351d9d14c25aa69d31a61cc22293ce7810405060aa1178290411d32e1f944310',
  '30e928a000c278a69ac5208530866997f396431860d2d9a80510da31d59c8e5208ad9976ceb972088c4c3a0f46008196a9e6',
  '09a410a89976defb7208084cba8024800062aa058b5208f89238dc1d3e00',
].join('')
const JSON_SHA256 = '359624ea63bb12514bb82cbaf9d26c29265c0ee16035eb79e5ce99342f420e60'

/** Two in-memory channels joined back to back; [sent] keeps what each side wrote. */
class Wired {
  onMessage: (plaintext: Buffer) => void = () => {}
  onClose: (error?: Error) => void = () => {}
  pendingBytes = 0
  sent: Buffer[] = []
  other: Wired | null = null
  closedWith: Error | undefined
  send(plaintext: Buffer) {
    if (plaintext.length > MAX_PLAINTEXT) throw new Error('transport message too long')
    this.sent.push(plaintext)
    const other = this.other
    queueMicrotask(() => other?.onMessage(plaintext))
  }
  waitForRoom() {
    return Promise.resolve()
  }
  close(error?: Error) {
    this.closedWith = error
    this.onClose(error)
  }
}

function pair() {
  const a = new Wired()
  const b = new Wired()
  a.other = b
  b.other = a
  const desktop = new Peer(a as unknown as SecureChannel, 'desktop')
  const phone = new Peer(b as unknown as SecureChannel, 'phone')
  /** toPhone holds what the computer sent, toDesktop what the phone sent; hear hands the computer a plaintext. */
  return { desktop, phone, toPhone: a, toDesktop: b, hear: (plaintext: Buffer) => a.onMessage(plaintext) }
}

const tick = () => new Promise((resolve) => setTimeout(resolve, 0))
/** What [channel] sent, as messages, with each final's kind. */
const sentMessages = (channel: Wired) => {
  const out: { kind: number; message: Wire }[] = []
  let parts: Buffer[] = []
  for (const plain of channel.sent) {
    if (plain[0] === KIND_JSON_PART) parts.push(plain.subarray(1))
    else if (plain[0] === KIND_JSON || plain[0] === KIND_JSON_Z) {
      out.push({ kind: plain[0], message: JSON.parse(decodeJson(parts, plain).toString()) as Wire })
      parts = []
    }
  }
  return out
}
const calls = Array.from({ length: 200 }, (_, i) => ({ callId: String(i), number: `+91 98450 ${10_000 + i}`, name: i % 2 ? 'Meera Iyer' : 'Kabir Rao', time: 1_765_584_000_000 - i * 60_000 }))

describe('zjson framing', () => {
  test('inflates the frames Node and the phone compressed', () => {
    for (const frame of [NODE_FRAME, JAVA_FRAME]) {
      const plain = Buffer.from(frame, 'hex')
      expect(plain[0]).toBe(KIND_JSON_Z)
      const json = decodeJson([], plain)
      expect(createHash('sha256').update(json).digest('hex')).toBe(JSON_SHA256)
      const message = JSON.parse(json.toString('utf8')) as { re: number; calls: { name: string }[] }
      expect(message.re).toBe(3)
      expect(message.calls).toHaveLength(24)
      expect(message.calls[2].name).toBe('Caf\u00e9 \u2615 Nair')
    }
  })

  test('only bodies over 1 KB that get smaller are compressed', () => {
    expect(encodeJson({ t: 'pong' }, true)[0][0]).toBe(KIND_JSON)
    expect(deflateBody(Buffer.alloc(MIN_DEFLATE - 1, 97))).toBeNull()
    const random = Buffer.concat(Array.from({ length: 64 }, (_, i) => createHash('sha256').update(String(i)).digest()))
    expect(random.length).toBeGreaterThan(MIN_DEFLATE)
    expect(deflateBody(random)).toBeNull()
    const rich = { t: 'ok', re: 1, calls }
    const [only] = encodeJson(rich, true)
    expect(only[0]).toBe(KIND_JSON_Z)
    expect(only.length).toBeLessThan(Buffer.byteLength(JSON.stringify(rich)) / 3)
    expect(JSON.parse(decodeJson([], only).toString())).toEqual(rich)
  })

  test('a long compressed message splits into 0x03 parts ending with 0x04', () => {
    // Random hex compresses only to about half, so this needs several parts.
    const text = Array.from({ length: 12_000 }, (_, i) => createHash('sha256').update(String(i)).digest('hex')).join('')
    const message = { t: 'notif.posted', text }
    const parts = encodeJson(message, true)
    expect(parts.length).toBeGreaterThan(1)
    expect(parts.slice(0, -1).every((p) => p[0] === KIND_JSON_PART)).toBe(true)
    expect(parts.at(-1)![0]).toBe(KIND_JSON_Z)
    expect(parts.every((p) => p.length <= MAX_PLAINTEXT)).toBe(true)
    expect(parts.length).toBeLessThan(encodeJson(message).length)
    expect(JSON.parse(decodeJson(parts.slice(0, -1).map((p) => p.subarray(1)), parts.at(-1)!).toString())).toEqual(message)
  })

  test('a peer joins parts and inflates them', async () => {
    const { desktop, hear } = pair()
    const got: Wire[] = []
    desktop.onMessage = (m) => got.push(m)
    const text = Array.from({ length: 12_000 }, (_, i) => createHash('sha256').update(String(i)).digest('hex')).join('')
    for (const part of encodeJson({ t: 'notif.posted', text }, true)) hear(part)
    expect(got).toEqual([{ t: 'notif.posted', text }])
    desktop.close()
  })

  test('a body that would inflate past 16 MB closes the link', () => {
    const { desktop, hear } = pair()
    const bomb = deflateRawSync(Buffer.alloc(MAX_JSON + 1024, 32))
    expect(bomb.length).toBeLessThan(MAX_PLAINTEXT)
    const got: Wire[] = []
    desktop.onMessage = (m) => got.push(m)
    let closed: Error | undefined
    desktop.onClose = (error) => (closed = error)
    hear(Buffer.concat([Buffer.from([KIND_JSON_Z]), bomb]))
    expect(got).toEqual([])
    expect(closed?.message).toBe('message too long')
  })

  test('broken compressed data is dropped, the link stays', async () => {
    const { desktop, hear } = pair()
    // Requests 1 to 3, so the frames' reply to request 3 has a caller waiting for it.
    const asks = [1, 2, 3].map(() => desktop.request('calllog.list').catch(() => null))
    hear(Buffer.from([KIND_JSON_Z, 1, 2, 3, 4, 5]))
    const half = Buffer.from(NODE_FRAME, 'hex')
    hear(half.subarray(0, half.length >> 1))
    hear(Buffer.from(JAVA_FRAME, 'hex'))
    const third = await asks[2]
    expect((third as { calls?: unknown[] } | null)?.calls).toHaveLength(24)
    expect(desktop.closed).toBe(false)
    desktop.close()
    await Promise.all(asks)
  })
})

describe('negotiation', () => {
  test('nothing is compressed and no have is sent before the other hello lists the feature', async () => {
    const { desktop, phone, toPhone, toDesktop } = pair()
    desktop.replies = new ReplyCache()
    phone.onMessage = (m) => {
      if (m.t === 'calllog.list') phone.replyTo(m, { calls })
    }
    // Before any hello: plain JSON both ways, no hash, no have.
    await desktop.request('calllog.list', { limit: 200 })
    await desktop.request('calllog.list', { limit: 200 })
    // A hello that lists neither changes nothing.
    desktop.send({ t: 'hello', features: [] })
    phone.send({ t: 'hello', features: [] })
    await tick()
    await desktop.request('calllog.list', { limit: 200 })
    expect(sentMessages(toPhone).every((s) => s.kind === KIND_JSON && !('have' in s.message))).toBe(true)
    expect(sentMessages(toDesktop).every((s) => s.kind === KIND_JSON && !('hash' in s.message) && !('same' in s.message))).toBe(true)
    expect(desktop.replies.size).toBe(0)

    // The phone lists both: the computer may send compressed and ask with have; the phone still waits for the computer's hello.
    phone.send({ t: 'hello', features: [SAME, ZJSON] })
    await tick()
    expect(desktop.remoteFeatures.has(SAME)).toBe(true)
    toPhone.sent = []
    toDesktop.sent = []
    const big = await desktop.request('calllog.list', { limit: 200 })
    expect(sentMessages(toDesktop).map((s) => [s.kind, 'hash' in s.message])).toEqual([[KIND_JSON, false]])
    expect(big.calls).toEqual(calls)

    // The computer lists both too.
    desktop.send({ t: 'hello', features: [SAME, ZJSON] })
    await tick()
    toDesktop.sent = []
    await desktop.request('calllog.list', { limit: 200 })
    const [reply] = sentMessages(toDesktop)
    expect(reply.kind).toBe(KIND_JSON_Z)
    expect(typeof reply.message.hash).toBe('string')
    desktop.close()
  })
})

describe('same', () => {
  async function connected() {
    const p = pair()
    p.desktop.replies = new ReplyCache()
    let answer: object = { calls }
    let asked = 0
    p.phone.onMessage = (m) => {
      if (m.t === 'hello') return
      asked++
      if (m.t === 'photos.get') return p.phone.replyTo(m, { stream: 4, size: 10, hash: 'ffffffffffffffff' })
      p.phone.replyTo(m, answer)
    }
    p.desktop.send({ t: 'hello', features: [SAME, ZJSON] })
    p.phone.send({ t: 'hello', features: [SAME, ZJSON] })
    await tick()
    return { ...p, set: (next: object) => (answer = next), asked: () => asked }
  }

  test('a list asked again comes back as same and the caller gets it whole', async () => {
    const { desktop, toPhone, toDesktop } = await connected()
    const first = await desktop.request('calllog.list', { limit: 200 })
    expect(first.calls).toEqual(calls)
    expect('hash' in first).toBe(false)
    toDesktop.sent = []
    toPhone.sent = []
    const again = await desktop.request('calllog.list', { limit: 200 })
    expect(sentMessages(toPhone)[0].message.have).toBe(replyHash({ calls }))
    expect(sentMessages(toDesktop).map((s) => s.message)).toEqual([{ t: 'ok', re: again.re as number, same: true }])
    expect(toDesktop.sent.reduce((n, p) => n + p.length, 0)).toBeLessThan(60)
    const { re: _a, ...firstData } = first
    const { re: _b, ...againData } = again
    expect(againData).toEqual(firstData)
    // What a caller does to its copy never reaches the kept one.
    ;(again.calls as unknown[]).length = 0
    expect((await desktop.request('calllog.list', { limit: 200 })).calls).toEqual(calls)
    desktop.close()
  })

  test('a changed list comes back whole with its new hash', async () => {
    const { desktop, set } = await connected()
    await desktop.request('calllog.list', { limit: 200 })
    set({ calls: calls.slice(1) })
    const changed = await desktop.request('calllog.list', { limit: 200 })
    expect(changed.calls).toEqual(calls.slice(1))
    expect((await desktop.request('calllog.list', { limit: 200 })).calls).toEqual(calls.slice(1))
    desktop.close()
  })

  test('params are part of the key, in any order', async () => {
    const { desktop, toPhone } = await connected()
    await desktop.request('sync.list', { kind: 'tasks', known: { a: 1, b: 2 } })
    toPhone.sent = []
    await desktop.request('sync.list', { known: { b: 2, a: 1 }, kind: 'tasks' })
    await desktop.request('sync.list', { kind: 'notes' })
    expect(sentMessages(toPhone).map((s) => 'have' in s.message)).toEqual([true, false])
    expect(stableJson({ b: [1, { d: 1, c: 2 }], a: undefined })).toBe('{"b":[1,{"c":2,"d":1}]}')
    desktop.close()
  })

  test('the kept lists outlive a connection', async () => {
    const first = await connected()
    const cache = first.desktop.replies!
    await first.desktop.request('apps.list')
    first.desktop.close()
    const second = await connected()
    second.desktop.replies = cache
    await second.desktop.request('apps.list')
    expect(sentMessages(second.toDesktop).at(-1)!.message.same).toBe(true)
    second.desktop.close()
  })

  test('replies that announce a stream are never kept, and stream requests never carry have', async () => {
    const { desktop, toPhone } = await connected()
    const offer = await desktop.request('photos.get', { photoId: '9' })
    expect(offer.stream).toBe(4)
    expect(desktop.replies!.size).toBe(0)
    await desktop.request('photos.get', { photoId: '9' })
    expect(sentMessages(toPhone).every((s) => !('have' in s.message))).toBe(true)
    // A request that hands the phone a stream is not kept either, whatever comes back.
    await desktop.request('calllog.list', { stream: 3 })
    expect(desktop.replies!.size).toBe(0)
    expect(sameReply({ t: 'photos.recent' }, { stream: 2 })).toBeNull()
    expect(sameReply({ t: 'photos.get' }, { size: 1 })).toBeNull()
    expect(sameReply({ t: 'contacts.list' }, { rev: 'r1' })).toBeNull()
    desktop.close()
  })

  test('a phone without same: replies pass through untouched', async () => {
    const { desktop, phone } = pair()
    desktop.replies = new ReplyCache()
    phone.onMessage = (m) => {
      if (typeof m.id === 'number') phone.reply(m.id, { calls, hash: 'kept as it came' })
    }
    phone.send({ t: 'hello', features: ['calls'] })
    await tick()
    const reply = await desktop.request('calllog.list')
    expect(reply.hash).toBe('kept as it came')
    expect(desktop.replies.size).toBe(0)
    desktop.close()
  })

  test('same for a list this computer does not hold fails the request', async () => {
    const { desktop, phone } = pair()
    desktop.replies = new ReplyCache()
    phone.onMessage = (m) => {
      if (typeof m.id === 'number') phone.reply(m.id, { same: true })
    }
    phone.send({ t: 'hello', features: [SAME] })
    await tick()
    await expect(desktop.request('apps.list')).rejects.toThrow()
    desktop.close()
  })
})

describe('reply cache', () => {
  test('keeps at most maxEntries, dropping the one used longest ago', () => {
    const cache = new ReplyCache(3)
    for (const k of ['a', 'b', 'c']) cache.set(k, k, { k })
    cache.get('a')
    cache.set('d', 'd', { k: 'd' })
    expect(cache.size).toBe(3)
    expect(cache.get('b')).toBeUndefined()
    expect(cache.get('a')?.hash).toBe('a')
    expect(cache.get('d')?.hash).toBe('d')
  })

  test('keeps at most maxChars, and never one reply bigger than that', () => {
    const cache = new ReplyCache(64, 100)
    cache.set('a', 'a', { x: 'y'.repeat(40) })
    cache.set('b', 'b', { x: 'y'.repeat(40) })
    cache.set('c', 'c', { x: 'y'.repeat(40) })
    expect(cache.size).toBe(2)
    expect(cache.get('a')).toBeUndefined()
    cache.set('big', 'big', { x: 'y'.repeat(200) })
    expect(cache.get('big')).toBeUndefined()
    expect(cache.size).toBe(2)
    cache.set('b', 'b2', { x: 'z' })
    expect(cache.get('b')?.hash).toBe('b2')
  })
})
