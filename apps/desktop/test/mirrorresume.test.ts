import { expect, jest, test } from 'bun:test'
import type { SecureChannel } from '../src/core/channel'
import { generateKeyPair } from '../src/core/noise'
import { WATCH_SILENCE_LIMIT_MS, Peer, PING_EVERY_MS, type Wire } from '../src/core/peer'
import type { Discovery } from '../src/main/discovery'
import { PhoneLink } from '../src/main/link'
import { canResume, MirrorResume, RESUME_WAIT_MS } from '../src/main/mirrorresume'
import type { PairedPhone } from '../src/main/store'
import { mirrorCover, RECONNECTING } from '../src/shared/screenstate'

const RESUMES = ['screen', 'screenResume']

test('only a phone that lists screenResume has its share held after a drop', () => {
  expect(canResume(RESUMES)).toBe(true)
  expect(canResume(['screen', 'mirror.audio'])).toBe(false)
  const resume = new MirrorResume(() => {})
  expect(resume.dropped('abc', 2, ['screen'])).toBe(false)
  expect(resume.waiting).toBe(false)
  expect(resume.dropped('abc', 2, RESUMES)).toBe(true)
  expect(resume.waiting).toBe(true)
  resume.cancel()
})

test('the same phone saying hello again is asked for the stream it had, once', () => {
  const resume = new MirrorResume(() => {})
  resume.dropped('abc', 4, RESUMES)
  expect(resume.take('other', RESUMES)).toBeNull()
  expect(resume.take('abc', RESUMES)).toBe(4)
  // A second hello (a feature changed) while the ask is out asks nothing more.
  expect(resume.take('abc', RESUMES)).toBeNull()
  // The new session dropped too: the next hello asks again.
  resume.retry()
  expect(resume.take('abc', RESUMES)).toBe(4)
  resume.cancel()
  expect(resume.take('abc', RESUMES)).toBeNull()
})

test('a phone that came back without screenResume (its Phone screen switch went off) ends the share', () => {
  let ended = 0
  const resume = new MirrorResume(() => ended++)
  resume.dropped('abc', 4, RESUMES)
  expect(resume.take('abc', ['files'])).toBeNull()
  expect(ended).toBe(1)
  expect(resume.waiting).toBe(false)
})

test('a share that is not back in time ends, and a cancelled one never does', () => {
  jest.useFakeTimers()
  try {
    let ended = 0
    const resume = new MirrorResume(() => ended++)
    resume.dropped('abc', 4, RESUMES)
    jest.advanceTimersByTime(RESUME_WAIT_MS - 1)
    expect(ended).toBe(0)
    jest.advanceTimersByTime(1)
    expect(ended).toBe(1)
    expect(resume.waiting).toBe(false)
    resume.dropped('abc', 6, RESUMES)
    resume.cancel()
    jest.advanceTimersByTime(RESUME_WAIT_MS * 2)
    expect(ended).toBe(1)
  } finally {
    jest.useRealTimers()
  }
})

test('the window waits a little less than the phone holds the share', () => {
  expect(RESUME_WAIT_MS).toBeLessThan(25_000)
  expect(RESUME_WAIT_MS).toBeGreaterThan(15_000)
})

test('while it reconnects the window shows a note, not the ended screen', () => {
  expect(mirrorCover({ kind: 'reconnecting' }, null, true)).toEqual({ kind: 'note', note: RECONNECTING })
  // What the phone said about its screen before the drop no longer counts.
  expect(mirrorCover({ kind: 'reconnecting' }, { title: 'x', icon: 'off' }, true)).toEqual({ kind: 'note', note: RECONNECTING })
  expect(RECONNECTING.title).toBe('Reconnecting…')
})

/** Two peers joined in memory; [cut] stops everything between them, as a Wi-Fi blip does, without either side closing. */
function pair() {
  let cut = false
  const make = () => {
    const channel = {
      onMessage: (_plaintext: Buffer) => {},
      onClose: (_error?: Error) => {},
      closed: false,
      other: null as null | { onMessage: (plaintext: Buffer) => void; closed: boolean },
      send(plaintext: Buffer) {
        if (!cut && channel.other && !channel.other.closed) channel.other.onMessage(plaintext)
      },
      close(error?: Error) {
        if (channel.closed) return
        channel.closed = true
        channel.onClose(error)
      },
      pendingBytes: 0,
      waitForRoom: async () => {},
    }
    return channel
  }
  const a = make()
  const b = make()
  a.other = b
  b.other = a
  return { desktop: a as unknown as SecureChannel, phone: b as unknown as SecureChannel, cut: () => (cut = true) }
}

function fakeDiscovery() {
  return { lanPhones: () => [], tailnetPhones: () => [], usbPhones: () => [] } as unknown as Discovery
}

test('a share whose link goes quiet is dropped within seconds, redialed at once, and taken back with its old stream', async () => {
  jest.useFakeTimers()
  try {
    const phone: PairedPhone = { id: 'abc', publicKey: '00', name: 'Pixel', platform: 'android', pairedAt: 0, lastSeen: 0, lastPath: null, addresses: [], tailscaleName: 'pixel.tail1234.ts.net' }
    const local = { key: generateKeyPair(), name: 'Mac', platform: 'macos' as const, version: '1', features: () => ['screen', 'screenResume'] as const }
    let ended = 0
    const resume = new MirrorResume(() => ended++)
    const asked: Wire[] = []
    const hooks = {
      onMessage(link: PhoneLink, message: Wire) {
        if (message.t !== 'hello') return
        const stream = resume.take(link.phone.id, link.live.features)
        if (stream === null || !link.peer) return
        void link.peer.request('screen.resume', { stream }).then((reply) => {
          resume.cancel()
          asked.push(reply)
        })
      },
      onConnected() {},
      onDisconnected(link: PhoneLink, peer: Peer) {
        if (peer.live) resume.dropped(link.phone.id, 2, link.live.features)
      },
      onChange() {},
      onUnpaired() {},
      onPhoneUpdated() {},
    }
    const link = new PhoneLink(phone, local, fakeDiscovery(), hooks)
    const redials: number[] = []
    ;(link as unknown as { schedule: (delay: number) => void }).schedule = (delay) => void redials.push(delay)

    // The first session: the share runs on stream 2.
    const first = pair()
    const phoneSide = new Peer(first.phone, 'phone')
    const desktopSide = new Peer(first.desktop, 'desktop')
    link.adopt(desktopSide, '192.168.1.20')
    phoneSide.send({ t: 'hello', v: 1, app: '1', features: ['screen', 'screenResume'] })
    jest.advanceTimersByTime(PING_EVERY_MS)
    desktopSide.live = true

    // Wi-Fi blips: nothing gets through, and neither side has closed.
    first.cut()
    jest.advanceTimersByTime(WATCH_SILENCE_LIMIT_MS + 2_000)
    expect(desktopSide.closed).toBe(true)
    expect(resume.waiting).toBe(true)
    // Dialed again at once, not after the usual pause.
    expect(redials).toEqual([0])
    link.stop()

    // The same phone on a new session: it says hello, and the computer asks for the old stream back.
    const second = pair()
    const phoneAgain = new Peer(second.phone, 'phone')
    const resumes: Wire[] = []
    phoneAgain.onMessage = (message) => {
      if (message.t !== 'screen.resume') return
      resumes.push(message)
      phoneAgain.reply(Number(message.id), { stream: 4, width: 540, height: 1200, codec: 'avc', control: false, keyFrames: true })
    }
    const back = new PhoneLink(phone, local, fakeDiscovery(), hooks)
    back.adopt(new Peer(second.desktop, 'desktop'), '192.168.1.20')
    phoneAgain.send({ t: 'hello', v: 1, app: '1', features: ['screen', 'screenResume'] })
    await Promise.resolve()
    await Promise.resolve()
    expect(resumes).toHaveLength(1)
    expect(resumes[0]).toMatchObject({ t: 'screen.resume', stream: 2 })
    expect(asked).toHaveLength(1)
    expect(asked[0]).toMatchObject({ stream: 4, control: false })
    expect(resume.waiting).toBe(false)
    expect(ended).toBe(0)
    back.stop()
    phoneSide.close()
    phoneAgain.close()
  } finally {
    jest.useRealTimers()
  }
})
