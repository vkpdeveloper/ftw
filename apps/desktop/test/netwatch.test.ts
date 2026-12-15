import { expect, jest, test } from 'bun:test'
import { addressEvent, monitorCommand, NET_BURST_MS, NET_FAST_MS, NET_FIRST_LOOK_MS, NET_POLL_MS, NET_SLOW_MS, NetWatch, nextLookMs, SettledChange } from '../src/main/netwatch'

test('new addresses count once they held for a second look', () => {
  const settled = new SettledChange('A')
  expect(settled.see('A')).toBe('same')
  expect(settled.see('B')).toBe('pending')
  expect(settled.waiting).toBe(true)
  expect(settled.see('B')).toBe('changed')
  expect(settled.waiting).toBe(false)
  expect(settled.see('B')).toBe('same')
  // A blip that goes back drops nothing.
  expect(settled.see('C')).toBe('pending')
  expect(settled.see('B')).toBe('same')
  // Still changing: waits for the newest to hold.
  expect(settled.see('D')).toBe('pending')
  expect(settled.see('E')).toBe('pending')
  expect(settled.see('E')).toBe('changed')
})

test('addresses are looked at every second only around a change', () => {
  const now = 1_000_000
  expect(nextLookMs({ now, fastUntil: now + 1, waiting: false, monitored: true })).toBe(NET_FAST_MS)
  expect(nextLookMs({ now, fastUntil: 0, waiting: true, monitored: true })).toBe(NET_FAST_MS)
  expect(nextLookMs({ now, fastUntil: now, waiting: false, monitored: true })).toBe(NET_SLOW_MS)
  expect(nextLookMs({ now, fastUntil: 0, waiting: false, monitored: false })).toBe(NET_POLL_MS)
  expect(NET_SLOW_MS).toBeGreaterThanOrEqual(15_000)
  expect(NET_SLOW_MS).toBeLessThanOrEqual(30_000)
})

test('only address and interface messages from the route monitor count on a Mac', () => {
  expect(addressEvent('RTM_NEWADDR: address being added to iface: len 112, metric 0, flags:<UP>', 'darwin')).toBe(true)
  expect(addressEvent('RTM_DELADDR: address being removed from iface: len 112, metric 0, flags:', 'darwin')).toBe(true)
  expect(addressEvent('RTM_IFINFO: iface status change: len 112, if# 15, flags:<UP,BROADCAST,RUNNING>', 'darwin')).toBe(true)
  // A neighbour learned on the LAN is not a new network.
  expect(addressEvent('RTM_ADD: Add Route: len 132, pid: 0, seq 0, errno 0, flags:<UP,HOST,DONE,LLINFO>', 'darwin')).toBe(false)
  expect(addressEvent('got message of size 112 on Mon Dec 14 10:00:00 2026', 'darwin')).toBe(false)
  expect(addressEvent('3: wlan0    inet 192.168.1.20/24 brd 192.168.1.255 scope global dynamic wlan0', 'linux')).toBe(true)
  expect(addressEvent('', 'linux')).toBe(false)
})

test('the monitor is the system one where there is one', () => {
  expect(monitorCommand('darwin')).toEqual({ bin: '/sbin/route', args: ['-n', 'monitor'] })
  expect(monitorCommand('linux')).toEqual({ bin: 'ip', args: ['monitor', 'address'] })
  expect(monitorCommand('win32')).toBeNull()
})

test('a change is acted on after it held, and a burst brings the next look closer', () => {
  jest.useFakeTimers()
  try {
    let signature = 'A'
    let looks = 0
    let changes = 0
    const watch = new NetWatch(
      () => {
        looks++
        return signature
      },
      () => changes++,
      'win32',
    )
    looks = 0
    watch.start()
    // No monitor here: a look every NET_POLL_MS, not every second.
    jest.advanceTimersByTime(NET_POLL_MS * 4)
    expect(looks).toBe(4)
    // The Wi-Fi changed: seen on the next look, acted on one second later.
    signature = 'B'
    jest.advanceTimersByTime(NET_POLL_MS)
    expect(changes).toBe(0)
    jest.advanceTimersByTime(NET_FAST_MS)
    expect(changes).toBe(1)
    // After the change, looks stay close for a moment, then slow down again.
    looks = 0
    jest.advanceTimersByTime(NET_BURST_MS + NET_POLL_MS * 4)
    expect(looks).toBeLessThanOrEqual(NET_BURST_MS / NET_FAST_MS + 5)

    // A wake: the next look comes within a second.
    looks = 0
    watch.burst()
    jest.advanceTimersByTime(NET_FAST_MS)
    expect(looks).toBe(1)
    watch.stop()
    looks = 0
    jest.advanceTimersByTime(60_000)
    expect(looks).toBe(0)
  } finally {
    jest.useRealTimers()
  }
})

test('the monitor telling of a change brings a look at once, and addresses that just went already stir the links', () => {
  jest.useFakeTimers()
  try {
    let signature = 'A'
    let stirs = 0
    let changes = 0
    const watch = new NetWatch(() => signature, () => changes++, 'win32')
    watch.onStir = () => stirs++
    watch.start()
    signature = 'B'
    watch.burst(true)
    jest.advanceTimersByTime(NET_FIRST_LOOK_MS)
    expect(stirs).toBe(1)
    expect(changes).toBe(0)
    jest.advanceTimersByTime(NET_FAST_MS)
    expect(changes).toBe(1)
    watch.stop()
  } finally {
    jest.useRealTimers()
  }
})
