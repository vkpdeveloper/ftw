import { expect, test } from 'bun:test'
import { join } from 'node:path'
import {
  compare,
  compareTable,
  drainBetween,
  mcpMetrics,
  measureInfo,
  parseAppCpu,
  parseAppMah,
  parseBattery,
  parseCopyStats,
  parseCpuTime,
  parseUid,
  phaseMetrics,
  uidName,
  type RunFile,
} from '../bench/phonestats'
import { BarTimes } from '../src/shared/bartiming'
import { AgentTimes } from '../src/main/mcp/timings'
import { ConnectTimes } from '../src/shared/linktiming'

// The panel's own rows as diagnosticsText writes them, then the blocks the real code writes.
function copied(): string {
  const bar = new BarTimes()
  bar.add([
    { kind: 'reply', ms: 80, what: 'app' },
    { kind: 'reply', ms: 120, what: 'ring' },
    { kind: 'reply', ms: 400, what: 'media' },
  ])
  const agents = new AgentTimes()
  agents.add('agent.act', 620, { act: 40, settle: 520, read: 30 })
  agents.add('agent.act', 700, { act: 45, settle: 590, read: 35 })
  agents.add('agent.read', 60, { read: 35 })
  const link = new ConnectTimes()
  link.add({ kind: 'dial', path: 'lan', ms: 640 })
  link.add({ kind: 'dial', path: 'lan', ms: 900, awayMs: 4200 })
  return [
    [
      'Phone screen stats',
      'Route: Same Wi-Fi, direct',
      'Click to picture: 118 ms median, 190 ms p95 (42 clicks)',
      'First tap after idle: 160 ms median, last 150 ms (3 taps)',
      'Link round trip: 9 ms',
      'Round trip, split: 8 ms right after video (30), 14 ms after a pause (4)',
      'Phone and video (estimate): 70 ms',
      'This computer (decode and draw): 9 ms',
      'Video received: 3.1 Mbit/s',
      'Decoded: 58 fps, queue 0, peak 2',
      'Dropped here: 2 frames, 1 key frame asked',
      'Phone encoder: 3.0 Mbit/s, 58 fps',
      'Dropped on the phone: 4 frames',
      'Waiting for ack: 0 KB',
      'Phone network: Wi-Fi, signal -52 dBm',
      'Phone Wi-Fi: kept awake while controlled (40 nudges), not now',
      'First picture after asking: 812 ms (counts any OK on the phone)',
    ].join('\n'),
    bar.text(),
    agents.text(),
    link.text(),
  ].join('\n\n')
}

test('Copy stats: every row the bench compares is read', () => {
  const s = parseCopyStats(copied())
  expect(s.route).toBe('Same Wi-Fi, direct')
  expect(s.metrics).toEqual({
    'mirror.clickMedianMs': 118,
    'mirror.clickP95Ms': 190,
    'mirror.idleTapMs': 160,
    'link.rttMs': 9,
    'link.rttAwakeMs': 8,
    'link.rttPauseMs': 14,
    'mirror.firstPictureMs': 812,
    'mirror.droppedOnPhone': 4,
    'mirror.droppedHere': 2,
    'mirror.waitingAckKB': 0,
    'bar.replyMedianMs': 120,
    'bar.replyP95Ms': 400,
    'link.connectMedianMs': 640,
    'link.connectP95Ms': 900,
    'link.backAfterDropMs': 4200,
  })
  expect(s.agents['agent.act']).toEqual({ n: 2, median: 620, p95: 700, settle: 520 })
  expect(s.agents['agent.read'].settle).toBeNull()
})

test("Copy stats from 0.1.80: the rows it had, and nothing from the ones it didn't", () => {
  const old = [
    'Phone screen stats',
    'Route: Tailscale, direct',
    'Click to picture: 171 ms median, 260 ms p95 (20 clicks)',
    'First tap after idle: —',
    'Link round trip: 77 ms',
    'Round trip, split: 77 ms right after video (12), 77 ms after a pause (3)',
    'Dropped on the phone: 69 frames',
    'Waiting for ack: 30 KB',
    'Phone Wi-Fi: not kept awake',
  ].join('\n')
  const s = parseCopyStats(old)
  expect(s.route).toBe('Tailscale, direct')
  expect(s.metrics['mirror.clickMedianMs']).toBe(171)
  expect(s.metrics['mirror.idleTapMs']).toBeUndefined()
  expect(s.metrics['mirror.waitingAckKB']).toBe(30)
  expect(s.metrics['link.connectMedianMs']).toBeUndefined()
  expect(s.metrics['mirror.firstPictureMs']).toBeUndefined()
})

test('dumpsys battery: level, fuel gauge and power', () => {
  const text = `Current Battery Service state:
  AC powered: false
  USB powered: false
  Wireless powered: false
  Dock powered: false
  Max charging current: 0
  status: 3
  health: 2
  present: true
  level: 81
  scale: 100
  voltage: 4102
  temperature: 312
  technology: Li-poly
  Charge counter: 4352000
`
  expect(parseBattery(text)).toEqual({ level: 81, chargeUah: 4352000, plugged: false, temperature: 31.2 })
  expect(parseBattery(text.replace('USB powered: false', 'USB powered: true')).plugged).toBe(true)
  // A phone that says mAh.
  expect(parseBattery(text.replace('4352000', '4352')).chargeUah).toBe(4352000)
  expect(parseBattery(text.replace('  Charge counter: 4352000\n', '')).chargeUah).toBeNull()
})

test('uid, batterystats and ps', () => {
  expect(parseUid('package:com.vkpdeveloper.ftw uid:10234\n', 'com.vkpdeveloper.ftw')).toBe(10234)
  expect(parseUid('package:com.vkpdeveloper.ftw.other uid:10300\n', 'com.vkpdeveloper.ftw')).toBeNull()
  expect(uidName(10234)).toBe('u0a234')
  expect(uidName(1010234)).toBe('u10a234')
  expect(uidName(1000)).toBe('1000')
  const modern = '    UID u0a234: 3.42 fg: 1.1 bg: 2.3 fgs: 0 ( cpu=2.1 (12s 400ms) wakelock=0.12 wifi=1.2 )\n    UID u0a2345: 9.9 ( cpu=9 )'
  expect(parseAppMah(modern, 10234)).toBe(3.42)
  expect(parseAppMah('    Uid u0a234: 0.75 ( cpu=0.7 wake=0.05 )', 10234)).toBe(0.75)
  expect(parseAppMah('', 10234)).toBeNull()
  expect(parseCpuTime('12:34.56')).toBeCloseTo(754.56)
  expect(parseCpuTime('1:02:03')).toBe(3723)
  const ps = '     TIME+ NAME\n  3:10.50 com.vkpdeveloper.ftw\n  0:04.25 com.vkpdeveloper.ftw:link\n  9:00.00 com.vkpdeveloper.ftwx\n  1:00.00 system_server'
  expect(parseAppCpu(ps, 'com.vkpdeveloper.ftw')).toEqual({ seconds: 194.75, processes: 2 })
  expect(parseAppCpu(ps, 'com.example')).toBeNull()
})

test('drain over a phase', () => {
  const at = Date.UTC(2026, 11, 17, 12)
  const battery = { level: 80, chargeUah: 4_000_000, plugged: false, temperature: 30 }
  const a = { at, battery, appMah: 10, appCpu: 100 }
  const b = { at: at + 30 * 60_000, battery: { ...battery, level: 78, chargeUah: 3_900_000 }, appMah: 11.5, appCpu: 115 }
  const d = drainBetween(a, b)
  expect(d.minutes).toBe(30)
  expect(d.phoneMa).toBeCloseTo(200)
  expect(d.appMah).toBeCloseTo(3)
  expect(d.appCpu).toBeCloseTo(0.5)
  expect(d.levelPerHour).toBeCloseTo(4)
  expect(d.notes).toEqual([])
  // Charged in between: batterystats starts over, the gauge goes up.
  const charged = drainBetween(a, { ...b, battery: { ...b.battery, chargeUah: 4_100_000, plugged: true }, appMah: 0.2 })
  expect(charged.phoneMa).toBeNull()
  expect(charged.appMah).toBeNull()
  expect(charged.notes.length).toBe(3)
  expect(phaseMetrics('idle', d)).toEqual({ 'phase.idle.phoneMa': d.phoneMa!, 'phase.idle.appMah': d.appMah!, 'phase.idle.appCpu': d.appCpu!, 'phase.idle.levelPerHour': d.levelPerHour! })
  expect(phaseMetrics('agent-pointer-on', null, { calls: [100, 300, 200], rounds: [9000] })).toEqual({ 'phase.agent-pointer-on.callMs': 200, 'phase.agent-pointer-on.roundMs': 9000 })
})

test('MCP times: the session start apart, then each tool', () => {
  const m = mcpMetrics(
    [
      { tool: 'test_pointer', ms: 1500, first: true },
      { tool: 'read_screen', ms: 120 },
      { tool: 'read_screen', ms: 140 },
      { tool: 'tap', ms: 700 },
    ],
    [9000, 11000],
  )
  expect(m['mcp.sessionStartMs']).toBe(1500)
  expect(m['mcp.callMedianMs']).toBe(140)
  expect(m['mcp.tool.read_screen.medianMs']).toBe(120)
  expect(m['mcp.tool.tap.p95Ms']).toBe(700)
  expect(m['mcp.roundMs']).toBe(9000)
  // A failed call, fast or not, is left out, and a failed first call is no session start.
  const failed = mcpMetrics(
    [
      { tool: 'read_screen', ms: 5, first: true, ok: false },
      { tool: 'read_screen', ms: 3, ok: false },
      { tool: 'read_screen', ms: 120, ok: true },
    ],
    [],
  )
  expect(failed['mcp.sessionStartMs']).toBeUndefined()
  expect(failed['mcp.callMedianMs']).toBe(120)
  expect(failed['mcp.roundMs']).toBeUndefined()
  expect(measureInfo('mcp.tool.read_screen.p95Ms')?.label).toBe('MCP: read_screen (p95)')
  expect(measureInfo('phase.agent-pointer-off.appCpu')?.label).toBe('agent-pointer-off: CalmOS CPU')
  expect(measureInfo('nothing.here')).toBeNull()
})

test('the 0.1.80 baseline reads, and compares with a run', async () => {
  const base = (await Bun.file(join(import.meta.dir, '../bench/baseline-0.1.80.json')).json()) as RunFile
  for (const key of Object.keys(base.metrics)) expect(measureInfo(key)).not.toBeNull()
  const run: RunFile = { label: 'now', route: 'Same Wi-Fi, direct', metrics: { ...parseCopyStats(copied()).metrics, 'phase.idle.appMah': 2 } }
  const rows = compare(base, run)
  const click = rows.find((r) => r.key === 'mirror.clickMedianMs')!
  expect(click.verdict).toBe('better')
  expect(Math.round(click.change!)).toBe(-31)
  expect(rows.find((r) => r.key === 'link.rttMs')!.verdict).toBe('better')
  expect(rows.find((r) => r.key === 'phase.idle.appMah')).toMatchObject({ before: null, after: 2, verdict: '' })
  // From 30 KB to 0: better, with no percentage that means anything.
  expect(rows.find((r) => r.key === 'mirror.waitingAckKB')).toMatchObject({ verdict: 'better', change: -100 })
  const table = compareTable(base, run)
  expect(table).toContain('| Click to picture (median) | 171 ms | 118 ms | -31%, better |')
  expect(table).toContain('Routes differ')
})

test('a small change is the same', () => {
  const a: RunFile = { label: 'a', metrics: { 'link.rttMs': 100, 'mirror.droppedOnPhone': 0 } }
  const b: RunFile = { label: 'b', metrics: { 'link.rttMs': 105, 'mirror.droppedOnPhone': 3 } }
  const rows = compare(a, b)
  expect(rows[0].verdict).toBe('same')
  expect(rows[1]).toMatchObject({ change: null, verdict: 'worse' })
})
