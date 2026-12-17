import { expect, test } from 'bun:test'
import { ConnectTimes } from '../src/shared/linktiming'

test('nothing before the link came up', () => {
  expect(new ConnectTimes().text()).toBe('')
})

test('dials, the time away, moves and failovers', () => {
  const t = new ConnectTimes()
  t.add({ kind: 'dial', path: 'tailscale', ms: 1400 })
  t.add({ kind: 'dial', path: 'lan', ms: 600, awayMs: 12_000 })
  t.add({ kind: 'move', path: 'lan', ms: 300 })
  expect(t.text()).toBe(
    [
      'Link',
      'Connect (dial to secure session): 600 ms median, 1400 ms p95 (2); last 600 ms over same Wi-Fi',
      'Back after a drop: 12000 ms median, last 12000 ms (1)',
      'Move to a nearer route: 300 ms median, 300 ms p95 (1); last 300 ms over same Wi-Fi',
    ].join('\n'),
  )
  t.add({ kind: 'failover', path: 'relay', ms: 2100 })
  expect(t.text('Nord 6').split('\n')[0]).toBe('Link, Nord 6')
  expect(t.text()).toContain('Failover from a quiet session: 2100 ms median, 2100 ms p95 (1); last 2100 ms over relay')
})

test('only moves or failovers so far: no connect yet', () => {
  const t = new ConnectTimes()
  t.add({ kind: 'move', path: 'lan', ms: 200 })
  expect(t.text()).toContain('Connect (dial to secure session): —')
})

test('nonsense is dropped, and it keeps the last 100', () => {
  const t = new ConnectTimes()
  t.add({ kind: 'dial', path: 'lan', ms: Number.NaN })
  t.add({ kind: 'dial', path: 'lan', ms: -5 })
  t.add({ kind: 'nope' as 'dial', path: 'lan', ms: 5 })
  expect(t.count).toBe(0)
  for (let i = 0; i < 150; i++) t.add({ kind: 'dial', path: 'lan', ms: i })
  expect(t.count).toBe(100)
  expect(t.text()).toContain('(100); last 149 ms')
})
