import { describe, expect, test } from 'bun:test'
import { dialReport, outcomeOf, routeResult, routeStatuses, routeWords, thingsToCheck, type RouteContext } from '../src/shared/routes'
import { cableState } from '../src/main/usb'

const ctx: RouteContext = { cable: 'none', tailscaleHere: true, dialing: false }
const noneSeen = { lan: false, tailscale: false, usb: false, relay: false }

describe('what each route found', () => {
  test('the most telling outcome of a route wins', () => {
    expect(routeResult([])).toBe('none')
    expect(routeResult(['no_answer', 'not_finished', 'no_answer'])).toBe('not_finished')
    expect(routeResult(['other_phone', 'no_answer'])).toBe('other_phone')
  })

  test('outcomes from how a dial failed', () => {
    expect(outcomeOf('connect', new Error('timeout'))).toBe('no_answer')
    expect(outcomeOf('handshake', new Error('a different phone answered'))).toBe('other_phone')
    expect(outcomeOf('handshake', new Error('closed'))).toBe('not_finished')
  })

  test('a report takes each address on its route', () => {
    const report = dialReport(
      [
        { path: 'lan', outcome: 'no_answer' },
        { path: 'lan', outcome: 'not_finished' },
        { path: 'tailscale' },
      ],
      { ...noneSeen, lan: true },
      42,
    )
    expect(report).toEqual({
      at: 42,
      tries: [
        { path: 'lan', result: 'not_finished', seen: true },
        { path: 'tailscale', result: 'no_answer', seen: false },
        { path: 'relay', result: 'none', seen: false },
        { path: 'usb', result: 'none', seen: false },
      ],
    })
  })
})

describe('the words Home shows', () => {
  test('before any dial, and while one runs', () => {
    expect(routeStatuses(null, ctx).map((r) => r.result)).toEqual(['Not tried yet', 'Not tried yet', 'Not signed in', 'Not plugged in'])
    expect(routeStatuses(null, { ...ctx, dialing: true, relay: 'signed_in' }).map((r) => r.result)).toEqual(['Trying now', 'Trying now', 'Trying now', 'Not plugged in'])
  })

  test('same Wi-Fi', () => {
    expect(routeWords('lan', { path: 'lan', result: 'none', seen: false }, ctx)).toBe('Not found on this network')
    expect(routeWords('lan', { path: 'lan', result: 'no_answer', seen: false }, ctx)).toBe('Not found on this network')
    expect(routeWords('lan', { path: 'lan', result: 'no_answer', seen: true }, ctx)).toBe('Seen, but no answer')
    expect(routeWords('lan', { path: 'lan', result: 'other_phone', seen: true }, ctx)).toBe('A different phone answered')
    // Its old address now belongs to another device: it is simply not here.
    expect(routeWords('lan', { path: 'lan', result: 'other_phone', seen: false }, ctx)).toBe('Not found on this network')
  })

  test('Tailscale', () => {
    expect(routeWords('tailscale', undefined, { ...ctx, tailscaleHere: false })).toBe('Tailscale is not running here')
    expect(routeWords('tailscale', { path: 'tailscale', result: 'none', seen: false }, ctx)).toBe('Phone offline on Tailscale')
    expect(routeWords('tailscale', { path: 'tailscale', result: 'not_finished', seen: true }, ctx)).toBe('Answered, but did not finish connecting')
    // With no Tailscale name yet, every phone on the tailnet is tried; others answering says nothing.
    expect(routeWords('tailscale', { path: 'tailscale', result: 'other_phone', seen: false }, ctx)).toBe('Phone offline on Tailscale')
    expect(routeWords('tailscale', { path: 'tailscale', result: 'no_answer', seen: true }, ctx)).toBe('Seen, but no answer')
  })

  test('Relay', () => {
    const signedIn = { ...ctx, relay: 'signed_in' as const }
    expect(routeWords('relay', undefined, ctx)).toBe('Not signed in')
    expect(routeWords('relay', undefined, { ...ctx, relay: 'other_account' })).toBe('Phone uses another account')
    expect(routeWords('relay', { path: 'relay', result: 'no_answer', seen: false }, signedIn)).toBe('Phone not on the relay')
    expect(routeWords('relay', { path: 'relay', result: 'not_finished', seen: false }, signedIn)).toBe('Answered, but did not finish connecting')
    const report = dialReport([{ path: 'relay' }], noneSeen, 1)
    expect(thingsToCheck(report, { tailscaleHere: true, phoneOnTailnet: false, relayOtherAccount: true })).toBe(
      'Your phone is signed in to the relay with another Google account. Sign in with the same one on both.',
    )
  })

  test('USB cable follows what adb sees', () => {
    expect(routeWords('usb', undefined, { ...ctx, cable: 'no_adb' })).toBe('Needs adb on this computer')
    expect(routeWords('usb', undefined, { ...ctx, cable: 'unauthorized' })).toBe('Allow USB debugging on the phone')
    expect(routeWords('usb', undefined, { ...ctx, cable: 'device' })).toBe('Plugged in')
    expect(routeWords('usb', { path: 'usb', result: 'no_answer', seen: true }, { ...ctx, cable: 'device' })).toBe('Plugged in, no answer')
    expect(routeWords('usb', undefined, { ...ctx, cable: 'offline' })).toBe('Plugged in, but adb sees it offline')
  })

  test('the cable as it is now wins over the last dial on it', () => {
    const tried = { path: 'usb' as const, result: 'no_answer' as const, seen: true }
    expect(routeWords('usb', tried, { ...ctx, cable: 'none' })).toBe('Not plugged in')
    expect(routeWords('usb', tried, { ...ctx, cable: 'unauthorized' })).toBe('Allow USB debugging on the phone')
    expect(routeWords('usb', tried, { ...ctx, cable: 'offline' })).toBe('Plugged in, but adb sees it offline')
    expect(routeWords('usb', tried, { ...ctx, cable: 'no_adb' })).toBe('Needs adb on this computer')
    expect(routeWords('usb', { ...tried, result: 'not_finished' }, { ...ctx, cable: 'device' })).toBe('Answered, but did not finish connecting')
  })

  test('the cable state from adb', () => {
    expect(cableState({ adb: false, devices: [] })).toBe('no_adb')
    expect(cableState({ adb: true, devices: [] })).toBe('none')
    expect(cableState({ adb: true, devices: [{ serial: 'abc', state: 'unauthorized' }] })).toBe('unauthorized')
    expect(cableState({ adb: true, devices: [{ serial: 'abc', state: 'device' }] })).toBe('device')
    expect(cableState({ adb: true, devices: [{ serial: 'abc', state: 'offline' }] })).toBe('offline')
    expect(cableState({ adb: true, devices: [{ serial: 'abc', state: 'offline' }, { serial: 'def', state: 'device' }] })).toBe('device')
    // A phone over wireless debugging is not on the cable.
    expect(cableState({ adb: true, devices: [{ serial: '192.168.1.5:5555', state: 'device' }] })).toBe('none')
  })
})
