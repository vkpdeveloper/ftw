import { expect, test } from 'bun:test'
import { delivered, deviceFromQuery, MAX_SIGNAL, signalOf } from '../src/devices'

const PHONE = 'a'.repeat(64)
const COMPUTER = 'b'.repeat(64)

function query(fields: Record<string, string>) {
  return new URLSearchParams({ key: PHONE, role: 'phone', platform: 'android', name: 'Nord', ...fields })
}

test('a device names its key, role, platform and a readable name', () => {
  expect(deviceFromQuery(query({}))).toEqual({ key: PHONE, name: 'Nord', platform: 'android', role: 'phone' })
  expect(deviceFromQuery(query({ key: 'A'.repeat(64) }))).toBeNull()
  expect(deviceFromQuery(query({ key: PHONE.slice(1) }))).toBeNull()
  expect(deviceFromQuery(query({ role: 'tablet' }))).toBeNull()
  expect(deviceFromQuery(query({ platform: 'Mac OS' }))).toBeNull()
  expect(deviceFromQuery(query({ name: ' \n\t ' }))).toBeNull()
})

test('a name loses control characters and stops at 64 characters', () => {
  expect(deviceFromQuery(query({ name: ' Mac\u0000 mini\n' }))?.name).toBe('Mac mini')
  // Counted in characters, so an emoji is never cut in half.
  const long = deviceFromQuery(query({ name: '📱'.repeat(70) }))?.name ?? ''
  expect([...long]).toHaveLength(64)
  expect(long).toBe('📱'.repeat(64))
})

test('a computer calls phones, and a phone asks computers to pair', () => {
  const call = JSON.stringify({ t: 'call', to: PHONE, region: 'apac-se' })
  expect(signalOf(call, 'computer')).toEqual({ t: 'call', to: PHONE, region: 'apac-se' })
  expect(signalOf(JSON.stringify({ t: 'call', to: PHONE, region: 'weur', pair: true }), 'computer')).toEqual({ t: 'call', to: PHONE, region: 'weur', pair: true })
  expect(signalOf(JSON.stringify({ t: 'pair', to: COMPUTER }), 'phone')).toEqual({ t: 'pair', to: COMPUTER })

  // The wrong way round, or anything else, is dropped.
  expect(signalOf(call, 'phone')).toBeNull()
  expect(signalOf(JSON.stringify({ t: 'pair', to: COMPUTER }), 'computer')).toBeNull()
  expect(signalOf(JSON.stringify({ t: 'call', to: PHONE, region: 'mars' }), 'computer')).toBeNull()
  expect(signalOf(JSON.stringify({ t: 'call', to: 'not a key', region: 'weur' }), 'computer')).toBeNull()
  expect(signalOf(JSON.stringify({ t: 'devices', to: PHONE }), 'computer')).toBeNull()
  expect(signalOf('not json', 'computer')).toBeNull()
  expect(signalOf('null', 'computer')).toBeNull()
  expect(signalOf(JSON.stringify({ t: 'call', to: PHONE, region: 'weur', pad: 'x'.repeat(MAX_SIGNAL) }), 'computer')).toBeNull()
})

test('a signal is delivered from its sender, never with more than the relay checked', () => {
  const signal = signalOf(JSON.stringify({ t: 'call', to: PHONE, region: 'apac-se', pair: 'yes', extra: 1 }), 'computer')
  expect(signal).not.toBeNull()
  if (!signal) return
  expect(JSON.parse(delivered(signal, COMPUTER))).toEqual({ t: 'call', region: 'apac-se', from: COMPUTER })
  expect(JSON.parse(delivered({ t: 'pair', to: COMPUTER }, PHONE))).toEqual({ t: 'pair', from: PHONE })
})
