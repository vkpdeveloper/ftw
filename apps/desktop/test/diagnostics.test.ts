import { describe, expect, test } from 'bun:test'
import {
  CLICK_LOG,
  ClickLog,
  diagnosticsRows,
  diagnosticsText,
  formatBitrate,
  formatBytes,
  LinkLog,
  linkSplit,
  MirrorDiagnostics,
  NO_DIAGNOSTICS,
  parseScreenStats,
  percentile,
  PHONE_STATS_STALE_MS,
  radioLine,
  routeLine,
  networkLine,
  encoderLine,
  SlidingWindow,
  UNKNOWN,
} from '../src/shared/diagnostics'

const NO_PARTS = { link: null, phone: null, desktop: null }
const row = (rows: { label: string; value: string }[], label: string) => rows.find((r) => r.label === label)?.value

describe('percentile', () => {
  test('nearest rank', () => {
    expect(percentile([], 95)).toBeNull()
    expect(percentile([7], 95)).toBe(7)
    const hundred = Array.from({ length: 100 }, (_, i) => i + 1)
    expect(percentile(hundred, 95)).toBe(95)
    expect(percentile(hundred, 50)).toBe(50)
    expect(percentile(hundred, 100)).toBe(100)
    expect(percentile([30, 10, 20], 0)).toBe(10)
  })

  test('one slow click in twenty is the p95', () => {
    expect(percentile([...Array.from({ length: 19 }, () => 40), 400], 95)).toBe(40)
    expect(percentile([...Array.from({ length: 18 }, () => 40), 400, 400], 95)).toBe(400)
  })

  test('leaves out values that are not numbers', () => {
    expect(percentile([Number.NaN, 5, Number.POSITIVE_INFINITY], 95)).toBe(5)
  })
})

describe('click log', () => {
  test('median and p95 over the last clicks only', () => {
    const log = new ClickLog()
    for (let i = 0; i < 50; i++) log.add(900, false)
    for (let i = 0; i < CLICK_LOG; i++) log.add(i < 95 ? 40 : 200, false)
    expect(log.stats).toMatchObject({ median: 40, p95: 40, count: CLICK_LOG, idleCount: 0, idleMedian: null, idleLast: null })
  })

  test('first taps after idle have their own median, and count in the whole too', () => {
    const log = new ClickLog()
    log.add(40, false)
    log.add(150, true)
    log.add(42, false)
    log.add(130, true)
    log.add(120, true)
    expect(log.stats).toEqual({ median: 120, p95: 150, count: 5, idleMedian: 130, idleLast: 120, idleCount: 3 })
  })

  test('ignores what is not a time', () => {
    const log = new ClickLog()
    log.add(Number.NaN, true)
    log.add(-1, false)
    expect(log.stats.count).toBe(0)
  })
})

describe('sliding window', () => {
  test('a steady rate', () => {
    const w = new SlidingWindow(2_000)
    for (let t = 0; t <= 4_000; t += 100) w.add(t, 1_000)
    // 20 items in the last 2 s, the one at the window's edge left out.
    expect(w.perSecond(4_000)).toBe(10_000)
  })

  test('early on, over the time since the first, never under half a second', () => {
    const w = new SlidingWindow(2_000)
    expect(w.perSecond(0)).toBeNull()
    w.add(0, 100)
    expect(w.perSecond(10)).toBe(200)
    w.add(1_000, 100)
    expect(w.perSecond(1_000)).toBe(200)
  })

  test('nothing lately is zero, and the largest goes with the window', () => {
    const w = new SlidingWindow(2_000)
    w.add(0, 7)
    w.add(500, 3)
    expect(w.max(1_000)).toBe(7)
    expect(w.max(2_100)).toBe(3)
    expect(w.perSecond(10_000)).toBe(0)
    expect(w.max(10_000)).toBeNull()
  })
})

describe('screen.stats', () => {
  test('keeps only numbers 0 or more', () => {
    expect(parseScreenStats({ t: 'screen.stats', bitrate: 6_000_000, frames: 118, dropped: 2, ms: 2_000, unacked: 40_000 })).toEqual({
      bitrate: 6_000_000,
      frames: 118,
      dropped: 2,
      ms: 2_000,
      unacked: 40_000,
    })
    expect(parseScreenStats({ bitrate: 'fast', frames: -1, dropped: Number.NaN })).toEqual({})
    expect(parseScreenStats(null)).toBeNull()
    expect(parseScreenStats('x')).toBeNull()
  })
})

describe('mirror diagnostics', () => {
  test('nothing yet shows unknowns, not zeros', () => {
    const rows = diagnosticsRows(NO_DIAGNOSTICS, NO_PARTS)
    expect(row(rows, 'Click to picture')).toBe(UNKNOWN)
    expect(row(rows, 'First tap after idle')).toBe(UNKNOWN)
    expect(row(rows, 'Video received')).toBe(UNKNOWN)
    expect(row(rows, 'Decoded')).toBe(UNKNOWN)
    expect(row(rows, 'Dropped here')).toBe('0 frames, 0 key frames asked')
    expect(row(rows, 'Phone encoder')).toBe(UNKNOWN)
    expect(row(rows, 'Dropped on the phone')).toBe(UNKNOWN)
    expect(row(rows, 'Waiting for ack')).toBe(UNKNOWN)
  })

  test('what this computer receives, decodes and drops', () => {
    const d = new MirrorDiagnostics()
    for (let t = 0; t <= 2_000; t += 20) {
      d.received(10_000, t)
      d.queued(t === 1_000 ? 3 : 0, t)
      d.decoded(t)
    }
    d.skip()
    d.skip()
    d.askedKey()
    const s = d.snapshot(2_000)
    // 100 chunks of 10 KB in 2 s: 500 000 bytes a second.
    expect(s.received).toBe(4_000_000)
    expect(s.decoded).toBe(50)
    expect(s.queue).toBe(0)
    expect(s.queuePeak).toBe(3)
    const rows = diagnosticsRows(s, { link: 12.4, phone: 30, desktop: 5 })
    expect(row(rows, 'Video received')).toBe('4.0 Mbit/s')
    expect(row(rows, 'Decoded')).toBe('50 fps, queue 0, peak 3')
    expect(row(rows, 'Dropped here')).toBe('2 frames, 1 key frame asked')
    expect(row(rows, 'Link round trip')).toBe('12 ms')
  })

  test('clicks and first taps after idle', () => {
    const d = new MirrorDiagnostics()
    d.clicks.add(40, false)
    d.clicks.add(60, false)
    d.clicks.add(150, true)
    const rows = diagnosticsRows(d.snapshot(0), NO_PARTS)
    expect(row(rows, 'Click to picture')).toBe('60 ms median, 150 ms p95 (3 clicks)')
    expect(row(rows, 'First tap after idle')).toBe('150 ms median, last 150 ms (1 tap)')
  })

  test("the phone's numbers, its drops added up, gone once it stops sending", () => {
    const d = new MirrorDiagnostics()
    d.phoneSupport(true)
    d.phoneStats({ bitrate: 6_000_000, frames: 120, dropped: 3, ms: 2_000, unacked: 48 * 1024 }, 1_000)
    d.phoneStats({ bitrate: 4_500_000, frames: 100, dropped: 2, ms: 2_000, unacked: 64 * 1024 }, 3_000)
    let s = d.snapshot(3_500)
    expect(s.phone).toEqual({ support: 'yes', bitrate: 4_500_000, fps: 50, dropped: 5, unacked: 64 * 1024, radio: null, nudges: null, network: null, video: null })
    const rows = diagnosticsRows(s, NO_PARTS)
    expect(row(rows, 'Phone encoder')).toBe('4.5 Mbit/s, 50 fps')
    expect(row(rows, 'Dropped on the phone')).toBe('5 frames')
    expect(row(rows, 'Waiting for ack')).toBe('64 KB')
    s = d.snapshot(3_000 + PHONE_STATS_STALE_MS + 1)
    expect(s.phone.bitrate).toBeNull()
    expect(s.phone.fps).toBeNull()
    expect(s.phone.unacked).toBeNull()
  })

  test('a phone that leaves numbers out shows them as unknown', () => {
    const d = new MirrorDiagnostics()
    d.phoneStats({ frames: 60, ms: 2_000 }, 0)
    const rows = diagnosticsRows(d.snapshot(0), NO_PARTS)
    expect(row(rows, 'Phone encoder')).toBe(`${UNKNOWN}, 30 fps`)
    expect(row(rows, 'Dropped on the phone')).toBe(UNKNOWN)
  })

  test('copied as plain lines, saying when the phone sends none of its own', () => {
    const d = new MirrorDiagnostics()
    d.phoneSupport(false)
    const s = d.snapshot(0)
    const text = diagnosticsText(diagnosticsRows(s, NO_PARTS), s.phone.support)
    const lines = text.split('\n')
    expect(lines[0]).toBe('Phone screen stats')
    expect(lines).toContain(`Click to picture: ${UNKNOWN}`)
    expect(lines.at(-1)).toContain('does not send')
    expect(diagnosticsText([], 'yes')).toBe('Phone screen stats')
  })
})

describe('telling a slow link from a phone whose Wi-Fi dozes', () => {
  test('the route the session runs over', () => {
    expect(routeLine(null)).toBeNull()
    expect(routeLine('lan')).toBe('Same Wi-Fi, direct')
    expect(routeLine('usb')).toBe('USB cable')
    expect(routeLine('tailscale')).toBe('Tailscale, direct')
    expect(routeLine('tailscale', { relayed: true })).toBe('Tailscale, relayed')
    expect(routeLine('tailscale', { tailnetOnLan: true })).toBe('Tailscale, direct on this network')
    expect(routeLine('tailscale', { relayed: true, tailnetOnLan: true })).toBe('Tailscale, relayed')
    expect(routeLine('tailscale', { tailnetVia: 'internet' })).toBe('Tailscale, direct over the internet')
    expect(routeLine('tailscale', { tailnetVia: 'private' })).toBe('Tailscale, direct over another local network')
    expect(routeLine('tailscale', { tailnetVia: 'unknown' })).toBe('Tailscale (Tailscale did not say how)')
    const rows = diagnosticsRows(new MirrorDiagnostics().snapshot(0), NO_PARTS, 'Tailscale, direct')
    expect(row(rows, 'Route')).toBe('Tailscale, direct')
    expect(row(diagnosticsRows(NO_DIAGNOSTICS, NO_PARTS), 'Route')).toBe(UNKNOWN)
  })

  test('where the phone says its own Wi-Fi is tells a phone nearby from one far away', () => {
    expect(routeLine('tailscale', { tailnetVia: 'internet', phoneWifi: 'elsewhere' })).toBe('Tailscale, direct over the internet; the phone is on another Wi-Fi')
    expect(routeLine('tailscale', { tailnetVia: 'internet', phoneWifi: 'none' })).toBe('Tailscale, direct over the internet; the phone is not on Wi-Fi')
    expect(routeLine('tailscale', { tailnetVia: 'lan', phoneWifi: 'here' })).toBe('Tailscale, direct on this network; the phone is on this Wi-Fi')
    expect(routeLine('tailscale', { tailnetVia: 'lan', phoneWifi: 'here', lanRefused: true })).toBe(
      'Tailscale, direct on this network; the phone is on this Wi-Fi but did not answer there',
    )
    expect(routeLine('tailscale', { tailnetVia: 'lan', phoneWifi: 'here', routeHeld: true })).toBe(
      'Tailscale, direct on this network; the phone is on this Wi-Fi; moving there once the share ends',
    )
    // The same Wi-Fi says nothing more.
    expect(routeLine('lan', { phoneWifi: 'here' })).toBe('Same Wi-Fi, direct')
  })

  test('round trips right after video and after a pause, apart', () => {
    const log = new LinkLog()
    expect(linkSplit(log.stats)).toBe(UNKNOWN)
    log.add(10, true)
    log.add(14, true)
    log.add(90, false)
    log.add(-1, false)
    log.add(Number.NaN, true)
    expect(log.stats).toEqual({ awake: 12, awakeCount: 2, pause: 90, pauseCount: 1 })
    expect(linkSplit(log.stats)).toBe('12 ms right after video (2), 90 ms after a pause (1)')
    const only = new LinkLog()
    only.add(70, false)
    expect(linkSplit(only.stats)).toBe(`${UNKNOWN} right after video, 70 ms after a pause (1)`)
    const d = new MirrorDiagnostics()
    d.links.add(8, true)
    expect(row(diagnosticsRows(d.snapshot(0), NO_PARTS), 'Round trip, split')).toBe(`8 ms right after video (1), ${UNKNOWN} after a pause`)
  })

  test("whether the phone keeps its Wi-Fi awake, and its locks", () => {
    expect(parseScreenStats({ nudge: true, wifiLock: ['lowLatency', 3, 'highPerf'], inFront: false })).toEqual({
      nudge: true,
      wifiLock: ['lowLatency', 'highPerf'],
      inFront: false,
    })
    expect(parseScreenStats({ nudge: 'yes', wifiLock: 'lowLatency' })).toEqual({})
    expect(radioLine(null)).toBe(UNKNOWN)
    expect(radioLine({ nudge: true, wifiLock: ['lowLatency', 'highPerf'], inFront: false })).toBe(
      'kept awake, low-latency lock held, unused while CalmOS is not in front',
    )
    expect(radioLine({ nudge: false, wifiLock: ['lowLatency'], inFront: true })).toBe('not kept awake, low-latency lock held')
    expect(radioLine({ nudge: false, wifiLock: ['highPerf'], inFront: null })).toBe('not kept awake, high-performance lock held')
    expect(radioLine({ nudge: false, wifiLock: [], inFront: null })).toBe('not kept awake, no Wi-Fi lock')
    const d = new MirrorDiagnostics()
    d.phoneStats({ bitrate: 500_000, nudge: true, wifiLock: ['lowLatency'], inFront: false }, 0)
    expect(row(diagnosticsRows(d.snapshot(0), NO_PARTS), 'Phone Wi-Fi')).toBe('kept awake, low-latency lock held, unused while CalmOS is not in front')
    // An older phone says nothing of it.
    const old = new MirrorDiagnostics()
    old.phoneStats({ bitrate: 500_000 }, 0)
    expect(old.snapshot(0).phone.radio).toBeNull()
    expect(row(diagnosticsRows(old.snapshot(0), NO_PARTS), 'Phone Wi-Fi')).toBe(UNKNOWN)
  })

  test('keep-awake nudges are counted as they arrive, so a panel read later still shows they ran', () => {
    expect(radioLine({ nudge: false, wifiLock: [], inFront: null }, 412)).toBe('kept awake while controlled (412 nudges), not now, no Wi-Fi lock')
    expect(radioLine({ nudge: false, wifiLock: [], inFront: null }, 0)).toBe('not kept awake (no nudges arrived), no Wi-Fi lock')
    expect(radioLine({ nudge: true, wifiLock: [], inFront: null }, 412)).toBe('kept awake, no Wi-Fi lock')
    const d = new MirrorDiagnostics()
    d.phoneStats({ nudge: true, wifiLock: ['lowLatency'], inFront: true, nudgesSeen: 60 }, 0)
    d.phoneStats({ nudge: false, wifiLock: ['lowLatency'], inFront: true, nudgesSeen: 20 }, 2_000)
    d.phoneStats({ nudge: false, wifiLock: ['lowLatency'], inFront: true, nudgesSeen: 0 }, 4_000)
    expect(d.snapshot(4_000).phone.nudges).toBe(80)
    expect(row(diagnosticsRows(d.snapshot(4_000), NO_PARTS), 'Phone Wi-Fi')).toBe('kept awake while controlled (80 nudges), not now, low-latency lock held')
    expect(parseScreenStats({ nudgesSeen: -1 })).toEqual({})
  })

  test("the phone's network", () => {
    expect(parseScreenStats({ net: 'wifi', rssi: -61 })).toEqual({ net: 'wifi', rssi: -61 })
    expect(parseScreenStats({ net: 3, rssi: 20 })).toEqual({})
    expect(networkLine(null)).toBe(UNKNOWN)
    expect(networkLine({ net: 'wifi', rssi: -61 })).toBe('Wi-Fi, -61 dBm')
    expect(networkLine({ net: 'wifi', rssi: null })).toBe('Wi-Fi')
    expect(networkLine({ net: 'mobile', rssi: null })).toBe('mobile data, not Wi-Fi')
    expect(networkLine({ net: 'other', rssi: null })).toBe('no Wi-Fi')
    const d = new MirrorDiagnostics()
    d.phoneStats({ bitrate: 500_000, net: 'mobile' }, 0)
    expect(row(diagnosticsRows(d.snapshot(0), NO_PARTS), 'Phone network')).toBe('mobile data, not Wi-Fi')
    expect(row(diagnosticsRows(new MirrorDiagnostics().snapshot(0), NO_PARTS), 'Phone network')).toBe(UNKNOWN)
  })
})

describe('a still screen or a stuck picture', () => {
  test('a phone that sends no frames says whether its screen is still or it holds frames back', () => {
    const d = new MirrorDiagnostics()
    d.phoneStats({ bitrate: 500_000, frames: 0, ms: 2_000, idleMs: 12_400, held: false }, 0)
    expect(row(diagnosticsRows(d.snapshot(0), NO_PARTS), 'Phone encoder')).toBe('500 kbit/s, 0 fps, screen still for 12 s')
    d.phoneStats({ bitrate: 500_000, frames: 0, ms: 2_000, idleMs: 900, held: true }, 2_000)
    expect(row(diagnosticsRows(d.snapshot(2_000), NO_PARTS), 'Phone encoder')).toBe('500 kbit/s, 0 fps, holding frames back for a key frame')
    // Frames coming: nothing more to say.
    d.phoneStats({ bitrate: 500_000, frames: 60, ms: 2_000, idleMs: 10, held: false }, 4_000)
    expect(row(diagnosticsRows(d.snapshot(4_000), NO_PARTS), 'Phone encoder')).toBe('500 kbit/s, 30 fps')
    expect(encoderLine({ ...d.snapshot(4_000).phone, video: null })).toBe('500 kbit/s, 30 fps')
  })
})

describe('formats', () => {
  test('bit rates and bytes', () => {
    expect(formatBitrate(null)).toBe(UNKNOWN)
    expect(formatBitrate(800_000)).toBe('800 kbit/s')
    expect(formatBitrate(12_345_678)).toBe('12.3 Mbit/s')
    expect(formatBytes(null)).toBe(UNKNOWN)
    expect(formatBytes(512)).toBe('1 KB')
    expect(formatBytes(3 * 1024 * 1024)).toBe('3.0 MB')
  })
})
