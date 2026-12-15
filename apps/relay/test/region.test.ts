import { expect, test } from 'bun:test'
import { regionOf } from '../src/region'

test('a room goes where the traffic comes in, not where the device is', () => {
  expect(regionOf({ colo: 'BLR', continent: 'AS', country: 'IN' })).toBe('apac-se')
  // India on the free plan can come in at Paris: the room belongs there.
  expect(regionOf({ colo: 'CDG', continent: 'AS', country: 'IN' })).toBe('weur')
  expect(regionOf({ colo: 'NRT' })).toBe('apac-ne')
  expect(regionOf({ colo: 'SJC' })).toBe('wnam')
  expect(regionOf({ colo: 'EWR' })).toBe('enam')
  expect(regionOf({ colo: 'SYD' })).toBe('oc')
  expect(regionOf({ colo: 'DXB' })).toBe('me')
})

test('an unknown data center falls back to where the device is', () => {
  expect(regionOf({ colo: 'ZZZ', continent: 'AS', country: 'IN' })).toBe('apac-se')
  expect(regionOf({ continent: 'AS', country: 'JP' })).toBe('apac-ne')
  expect(regionOf({ continent: 'AS', country: 'AE' })).toBe('me')
  expect(regionOf({ continent: 'NA', longitude: '-122.4' })).toBe('wnam')
  expect(regionOf({ continent: 'EU', longitude: '21.0' })).toBe('eeur')
  expect(regionOf(undefined)).toBe('enam')
})
