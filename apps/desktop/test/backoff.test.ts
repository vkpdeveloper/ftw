import { afterEach, beforeEach, describe, expect, jest, test } from 'bun:test'
import { generateKeyPair } from '../src/core/noise'
import {
  Discovery,
  nextSweepMs,
  PAIRING_MIN_GAP_MS,
  SWEEP_FIRST_MS,
  SWEEP_MAX_MS,
  TAILNET_API_MS,
  TAILNET_SLOW_MS,
  tailnetEveryMs,
  type LinkView,
} from '../src/main/discovery'
import { MAX_RETRY_MS, NEAR_RETRY_MS, PhoneLink, retryCapMs, retryWaits } from '../src/main/link'
import type { PairedPhone } from '../src/main/store'
import { PAIRING_REFRESH_MS } from '../src/shared/pairing'
import { retryWait } from '../src/shared/home'

describe('the Wi-Fi sweep backs off', () => {
  test('30 s after the first, doubling, to 15 minutes at most', () => {
    const waits: number[] = []
    let wait = SWEEP_FIRST_MS
    for (let i = 0; i < 8; i++) {
      waits.push(wait)
      wait = nextSweepMs(wait)
    }
    expect(waits).toEqual([30_000, 60_000, 120_000, 240_000, 480_000, 900_000, 900_000, 900_000])
    expect(SWEEP_MAX_MS).toBe(15 * 60_000)
    expect(nextSweepMs(0)).toBe(SWEEP_FIRST_MS)
  })

  test('the pairing page looks every 15 s, and a sweep for it never comes sooner than 12 s after the last', () => {
    expect(PAIRING_REFRESH_MS).toBe(15_000)
    expect(PAIRING_MIN_GAP_MS).toBeLessThan(PAIRING_REFRESH_MS)
  })
})

describe('Discovery timers', () => {
  beforeEach(() => jest.useFakeTimers())
  afterEach(() => jest.useRealTimers())

  /** A Discovery whose sweep and tailnet read only count, and whose timers run as if started. */
  function counted() {
    const discovery = new Discovery()
    const count = { sweeps: 0, tailnet: 0, fresh: 0 }
    const inner = discovery as unknown as Record<string, unknown>
    inner.running = true
    inner.sweep = async () => {
      count.sweeps++
      inner.lastSweepAt = Date.now()
    }
    inner.refreshTailnet = async (fresh: boolean) => {
      count.tailnet++
      if (fresh) count.fresh++
    }
    discovery.usb.poll = async () => {}
    return { discovery, count, inner }
  }
  const flush = async () => {
    for (let i = 0; i < 10; i++) await Promise.resolve()
  }

  test('the pairing page sweeps and reads the tailnet at most once per gap, however often it asks', async () => {
    const { discovery, count } = counted()
    await discovery.refresh('pairing')
    expect(count).toMatchObject({ sweeps: 1, tailnet: 1 })
    jest.advanceTimersByTime(5000)
    await discovery.refresh('pairing')
    expect(count).toMatchObject({ sweeps: 1, tailnet: 1 })
    jest.advanceTimersByTime(PAIRING_MIN_GAP_MS)
    await discovery.refresh('pairing')
    expect(count).toMatchObject({ sweeps: 2, tailnet: 2, fresh: 0 })
    discovery.stop()
  })

  test('a change of network during a tailnet read reads it fresh once more after it; ordinary asks share the read', async () => {
    const { discovery, count, inner } = counted()
    let finish = () => {}
    inner.refreshTailnet = (fresh: boolean) => {
      count.tailnet++
      if (fresh) count.fresh++
      return count.tailnet === 1 ? new Promise<void>((resolve) => (finish = resolve)) : Promise.resolve()
    }
    const read = inner.readTailnet as (fresh: boolean) => Promise<void>
    const first = read.call(discovery, false)
    expect(read.call(discovery, false)).toBe(first)
    const a = read.call(discovery, true)
    const b = read.call(discovery, true)
    expect(b).toBe(a)
    expect(count).toMatchObject({ tailnet: 1, fresh: 0 })
    finish()
    await a
    expect(count).toMatchObject({ tailnet: 2, fresh: 1 })
    discovery.stop()
  })

  test('a change of network sweeps and reads at once, looks for the LocalAPI again, and starts the backoff over', async () => {
    const { discovery, count, inner } = counted()
    inner.sweepWaitMs = SWEEP_MAX_MS
    await discovery.refresh('network')
    expect(count).toMatchObject({ sweeps: 1, tailnet: 1, fresh: 1 })
    // The periodic sweep (mDNS sees nothing, so it is due) comes 30 s on, then 60 s after that.
    jest.advanceTimersByTime(SWEEP_FIRST_MS - 1)
    await flush()
    expect(count.sweeps).toBe(1)
    jest.advanceTimersByTime(1)
    await flush()
    expect(count.sweeps).toBe(2)
    jest.advanceTimersByTime(2 * SWEEP_FIRST_MS - 1)
    await flush()
    expect(count.sweeps).toBe(2)
    jest.advanceTimersByTime(1)
    await flush()
    expect(count.sweeps).toBe(3)
    discovery.stop()
  })

  test('the tailnet is read every minute through the LocalAPI while a phone is away, else every five', () => {
    const away: LinkView[] = [{ id: 'a', name: 'A', host: null }]
    const onWifi: LinkView[] = [{ id: 'a', name: 'A', host: '192.168.1.20' }]
    const overTailscale: LinkView[] = [{ id: 'a', name: 'A', host: '100.101.2.3' }]
    expect(tailnetEveryMs({ api: true, links: away })).toBe(TAILNET_API_MS)
    expect(tailnetEveryMs({ api: true, links: overTailscale })).toBe(TAILNET_API_MS)
    expect(tailnetEveryMs({ api: true, links: [] })).toBe(TAILNET_API_MS)
    expect(tailnetEveryMs({ api: true, links: onWifi })).toBe(TAILNET_SLOW_MS)
    // The CLI starts a process each time.
    expect(tailnetEveryMs({ api: false, links: away })).toBe(TAILNET_SLOW_MS)
    expect(TAILNET_SLOW_MS).toBe(5 * 60_000)
  })
})

describe('reconnect backoff', () => {
  test('2 s, doubling, to 15 minutes while nothing says the phone is around', () => {
    let retry = 2000
    const waits: number[] = []
    for (let i = 0; i < 12; i++) {
      const { wait, next } = retryWaits(retry, MAX_RETRY_MS)
      waits.push(wait)
      retry = next
    }
    expect(waits.slice(0, 6)).toEqual([2000, 4000, 8000, 16_000, 32_000, 64_000])
    expect(waits.at(-1)).toBe(15 * 60_000)
    expect(Math.max(...waits)).toBe(MAX_RETRY_MS)
  })

  test('two minutes at most while the phone may be around unannounced', () => {
    expect(retryCapMs({ visible: false, lanHere: false, mdnsSeen: false })).toBe(MAX_RETRY_MS)
    // Seen (mDNS, the sweep, the tailnet, the cable) but not answering: CalmOS may just not be running yet.
    expect(retryCapMs({ visible: true, lanHere: false, mdnsSeen: true })).toBe(NEAR_RETRY_MS)
    // Last on this Wi-Fi, where mDNS never showed it: the network may block mDNS.
    expect(retryCapMs({ visible: false, lanHere: true, mdnsSeen: false })).toBe(NEAR_RETRY_MS)
    // mDNS works here: it will tell when the phone is back.
    expect(retryCapMs({ visible: false, lanHere: true, mdnsSeen: true })).toBe(MAX_RETRY_MS)
    // A long wait drops to the cap at once when the cap shrinks, and grows on from where it was.
    expect(retryWaits(MAX_RETRY_MS, NEAR_RETRY_MS)).toEqual({ wait: NEAR_RETRY_MS, next: MAX_RETRY_MS })
  })

  test('long waits read in minutes', () => {
    expect(retryWait(7_200)).toBe('8 s')
    expect(retryWait(89_000)).toBe('89 s')
    expect(retryWait(15 * 60_000)).toBe('15 min')
    expect(retryWait(0)).toBe('1 s')
  })
})

describe('a phone that is away', () => {
  beforeEach(() => jest.useFakeTimers())
  afterEach(() => jest.useRealTimers())

  const flush = async () => {
    for (let i = 0; i < 20; i++) await Promise.resolve()
  }

  function awayLink(state: { mdns: boolean; addresses: string[] }) {
    const discovery = {
      lanPhones: () => [],
      tailnetPhones: () => [],
      usbPhones: () => [],
      mdnsSaw: () => state.mdns,
    } as unknown as Discovery
    const phone: PairedPhone = { id: 'abc', publicKey: '00', name: 'Pixel', platform: 'android', pairedAt: 0, lastSeen: 0, lastPath: null, addresses: state.addresses }
    const local = { key: generateKeyPair(), name: 'Mac', platform: 'macos' as const, version: '1', features: () => [] }
    const hooks = { onMessage() {}, onConnected() {}, onDisconnected() {}, onChange() {}, onUnpaired() {}, onPhoneUpdated() {} }
    const link = new PhoneLink(phone, local, discovery, hooks)
    let dials = 0
    ;(link as unknown as { race: () => Promise<never> }).race = () => {
      dials++
      return Promise.reject(new Error('nothing answered'))
    }
    return { link, dials: () => dials }
  }

  async function waitsOf(link: PhoneLink, count: number): Promise<number[]> {
    const waits: number[] = []
    link.start()
    jest.advanceTimersByTime(0)
    await flush()
    for (let i = 0; i < count; i++) {
      const wait = link.nextTry! - Date.now()
      waits.push(wait)
      jest.advanceTimersByTime(wait)
      await flush()
    }
    return waits
  }

  test('dials back off to 15 minutes, and a kick dials at once and starts over', async () => {
    const { link, dials } = awayLink({ mdns: false, addresses: ['203.0.113.9'] })
    const waits = await waitsOf(link, 12)
    expect(waits[0]).toBe(2000)
    expect(waits.at(-1)).toBe(MAX_RETRY_MS)
    const before = dials()
    // A change of network, a wake, a beacon or Try now.
    link.kick()
    jest.advanceTimersByTime(0)
    await flush()
    expect(dials()).toBe(before + 1)
    expect(link.nextTry! - Date.now()).toBe(2000)
    link.stop()
  })

  test('a phone last on a network where mDNS has not shown it is dialed every two minutes at most', async () => {
    // A typed name cannot be placed on a subnet, so it counts as on this network, as nearHost has it.
    const blocked = awayLink({ mdns: false, addresses: ['pixel.local'] })
    expect(Math.max(...(await waitsOf(blocked.link, 10)))).toBe(NEAR_RETRY_MS)
    blocked.link.stop()
    // Where mDNS showed it, mDNS tells of its return: the long wait again.
    const heard = awayLink({ mdns: true, addresses: ['pixel.local'] })
    expect(Math.max(...(await waitsOf(heard.link, 12)))).toBe(MAX_RETRY_MS)
    heard.link.stop()
  })
})
