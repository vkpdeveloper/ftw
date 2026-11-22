import { expect, test } from 'bun:test'
import { emptyLive, reduceLive } from '../src/main/link'
import type { PairedPhone } from '../src/main/store'

const phone = { id: 'p1', name: 'Pixel', lastPath: null } as unknown as PairedPhone

test('live.state replaces the whole list, and an empty one clears it', () => {
  const live = emptyLive(phone)
  const ride = { key: 'k1', pkg: 'com.ubercab', appName: 'Uber', title: 'Your ride', status: '3 min away', trip: true }

  expect(reduceLive(live, { t: 'live.state', items: [ride] })).toBe(true)
  expect(live.liveUpdates).toEqual([ride])

  reduceLive(live, { t: 'live.state', items: [{ ...ride, status: 'Arriving now' }] })
  expect(live.liveUpdates.map((u) => u.status)).toEqual(['Arriving now'])

  reduceLive(live, { t: 'live.state', items: [] })
  expect(live.liveUpdates).toEqual([])
})

test('a malformed live.state shows nothing instead of breaking the view', () => {
  const live = emptyLive(phone)
  reduceLive(live, { t: 'live.state' })
  expect(live.liveUpdates).toEqual([])
})
