import { describe, expect, test } from 'bun:test'
import { nearHost, RACE_TIMING, timingFor } from '../src/main/link'
import { afterBurst } from '../src/shared/startup'

describe('lists after the first burst', () => {
  test('start as soon as every first request has settled', async () => {
    let answer!: () => void
    let fail!: (error: Error) => void
    const one = new Promise<void>((resolve) => (answer = resolve))
    const two = new Promise<void>((_, reject) => (fail = reject))
    let started = false
    const lists = afterBurst([one, two], 10_000).then(() => (started = true))
    answer()
    await Promise.resolve()
    expect(started).toBe(false)
    fail(new Error('not offered'))
    await lists
    expect(started).toBe(true)
  })

  test('start anyway after the cap when the phone answers none', async () => {
    const t0 = performance.now()
    await afterBurst([new Promise(() => {})], 30)
    expect(performance.now() - t0).toBeGreaterThanOrEqual(25)
  })

  test('start at once with no first requests', async () => {
    const t0 = performance.now()
    await afterBurst([], 5_000)
    expect(performance.now() - t0).toBeLessThan(100)
  })
})

describe('away from home', () => {
  const subnets = ['192.168.1.40/24']
  const v6 = ['2401:4900:1c2a:7f10']
  test('a saved address on this network, or one mDNS saw, could be the phone', () => {
    expect(nearHost('192.168.1.23', [], subnets, v6)).toBe(true)
    expect(nearHost('10.0.0.8', ['10.0.0.8'], subnets, v6)).toBe(true)
    expect(nearHost('2401:4900:1c2a:7f10::5', [], subnets, v6)).toBe(true)
    expect(nearHost('fe80::1%en0', [], subnets, v6)).toBe(true)
  })

  test('a saved address from another network, or a Tailscale one, is not', () => {
    expect(nearHost('192.168.0.23', [], subnets, v6)).toBe(false)
    expect(nearHost('2401:4900:9999:1::5', [], subnets, v6)).toBe(false)
    expect(nearHost('100.101.102.103', [], subnets, v6)).toBe(false)
  })

  test('Tailscale starts at once only when nothing else could answer', () => {
    const away = timingFor(['192.168.0.23', '100.101.102.103'], (h) => nearHost(h, [], subnets, v6))
    expect(away.tailnetAfterMs).toBe(0)
    expect(away.lanGraceMs).toBe(RACE_TIMING.lanGraceMs)
    const home = timingFor(['192.168.1.23', '100.101.102.103'], (h) => nearHost(h, [], subnets, v6))
    expect(home).toEqual(RACE_TIMING)
  })

  test('the relay waits for Tailscale, and away from home without it starts at once', () => {
    const near = (h: string) => nearHost(h, [], subnets, v6)
    expect(timingFor(['192.168.0.23', '100.101.102.103', 'relay'], near).relayAfterMs).toBe(RACE_TIMING.relayAfterMs)
    expect(timingFor(['192.168.0.23', 'relay'], near).relayAfterMs).toBe(0)
    expect(timingFor(['192.168.1.23', 'relay'], near)).toEqual(RACE_TIMING)
  })
})
