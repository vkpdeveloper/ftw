import { describe, expect, test } from 'bun:test'
import { allowed, freshUsageFile, phoneUsageOf, Usage, type Sink, type UsageFile } from '../src/main/analytics'

const PHONE_ID = '019a6f2e-1c2b-7d3e-8f40-123456789abc'

function setup(stored: UsageFile = freshUsageFile()) {
  const sent: { kind: 'capture' | 'alias'; distinctId: string; event?: string; alias?: string; properties?: Record<string, unknown> }[] = []
  const sink: Sink = {
    capture: (distinctId, event, properties) => sent.push({ kind: 'capture', distinctId, event, properties }),
    alias: (distinctId, alias) => sent.push({ kind: 'alias', distinctId, alias }),
  }
  let saved = stored
  let switchOn = true
  let now = new Date(2026, 10, 11, 9).getTime()
  const make = () =>
    new Usage(sink, saved, (file) => (saved = file), { app_version: '0.1.0', os: 'macos', arch: 'arm64' }, () => switchOn, () => now)
  return {
    usage: make(),
    sent,
    stored: () => saved,
    /** A fresh start of the app with what was saved. */
    restart: make,
    setSwitch: (on: boolean) => (switchOn = on),
    later: (ms: number) => (now += ms),
  }
}

describe('one id across phone and computer', () => {
  test('events before pairing use the local id, then the phone id after one alias', () => {
    const { usage, sent, stored } = setup()
    const localId = stored().localId
    usage.track({ event: 'pairing_started' })
    expect(sent[0]).toMatchObject({ kind: 'capture', distinctId: localId, event: 'pairing_started' })

    usage.phoneSaid('phone-a', { share: true, id: PHONE_ID })
    usage.track({ event: 'pairing_finished' })

    // PostHog merges the alias (this computer's old id) into the phone's id.
    expect(sent[1]).toEqual({ kind: 'alias', distinctId: PHONE_ID, alias: localId })
    expect(sent[2]).toMatchObject({ kind: 'capture', distinctId: PHONE_ID, event: 'pairing_finished' })
    expect(stored()).toMatchObject({ distinctId: PHONE_ID, aliased: true })
  })

  test('the alias is sent once, and survives a restart', () => {
    const { usage, sent, restart } = setup()
    usage.phoneSaid('phone-a', { share: true, id: PHONE_ID })
    usage.track({ event: 'phone_connected', path: 'lan' })
    usage.phoneSaid('phone-a', { share: true, id: PHONE_ID })
    usage.track({ event: 'phone_disconnected', minutes: 3 })

    const again = restart()
    again.track({ event: 'daily_active' })
    expect(sent.filter((s) => s.kind === 'alias')).toHaveLength(1)
    expect(sent.filter((s) => s.kind === 'capture').map((s) => s.distinctId)).toEqual([PHONE_ID, PHONE_ID, PHONE_ID])
  })

  test('a second phone is switched to without another alias', () => {
    const { usage, sent } = setup()
    usage.phoneSaid('phone-a', { share: true, id: PHONE_ID })
    usage.track({ event: 'daily_active' })
    const other = '019a6f2e-0000-7000-8000-000000000002'
    usage.phoneSaid('phone-b', { share: true, id: other })
    usage.track({ event: 'pairing_finished' })
    expect(sent.filter((s) => s.kind === 'alias')).toHaveLength(1)
    expect(sent.at(-1)).toMatchObject({ distinctId: other })
  })

  test('an older phone without usage fields changes nothing', () => {
    const { usage, sent, stored } = setup()
    usage.phoneSaid('phone-a', phoneUsageOf({ t: 'hello', v: 1, app: '0.0.60', features: [] }))
    usage.track({ event: 'daily_active' })
    expect(sent).toHaveLength(1)
    expect(sent[0]!.distinctId).toBe(stored().localId)
  })

  test('every event says it came from the desktop, with version, OS and arch', () => {
    const { usage, sent } = setup()
    usage.track({ event: 'feature_used', feature: 'photos', source: 'main' })
    expect(sent[0]!.properties).toEqual({
      feature: 'photos',
      source: 'main',
      platform: 'desktop',
      app_version: '0.1.0',
      os: 'macos',
      arch: 'arm64',
      $geoip_disable: true,
      $process_person_profile: false,
    })
  })
})

describe('the phone switch rules the computer', () => {
  test('phone says off: nothing is sent, not even the alias', () => {
    const { usage, sent } = setup()
    usage.phoneSaid('phone-a', { share: false })
    usage.track({ event: 'phone_connected', path: 'lan' })
    usage.opened()
    usage.tick()
    usage.track({ event: 'feature_used', feature: 'messages', source: 'main' })
    expect(sent).toHaveLength(0)
    expect(usage.phoneOff).toBe(true)
  })

  test('off stays off across a restart, before the phone connects again', () => {
    const { usage, sent, restart } = setup()
    usage.phoneSaid('phone-a', { share: false })
    restart().tick()
    expect(sent).toHaveLength(0)
  })

  test('phone back on: events resume and the alias goes out then', () => {
    const { usage, sent, stored } = setup()
    usage.phoneSaid('phone-a', { share: false })
    usage.track({ event: 'daily_active' })
    usage.phoneSaid('phone-a', { share: true, id: PHONE_ID })
    usage.track({ event: 'daily_active' })
    expect(sent).toEqual([
      { kind: 'alias', distinctId: PHONE_ID, alias: stored().localId },
      expect.objectContaining({ kind: 'capture', distinctId: PHONE_ID }),
    ])
  })

  test('unpairing an off phone lets the computer send again', () => {
    const { usage, sent } = setup()
    usage.phoneSaid('phone-a', { share: false })
    usage.phoneForgotten('phone-a')
    usage.track({ event: 'daily_active' })
    expect(sent).toHaveLength(1)
  })

  test("this computer's own switch off sends nothing", () => {
    const { usage, sent, setSwitch } = setup()
    setSwitch(false)
    usage.phoneSaid('phone-a', { share: true, id: PHONE_ID })
    usage.track({ event: 'daily_active' })
    expect(sent).toHaveLength(0)
  })
})

describe('throttles', () => {
  test('the same feature from the same place counts once per five minutes', () => {
    const { usage, sent, later } = setup()
    usage.track({ event: 'feature_used', feature: 'photos', source: 'main' })
    usage.track({ event: 'feature_used', feature: 'photos', source: 'main' })
    usage.track({ event: 'feature_used', feature: 'photos', source: 'tray' })
    later(5 * 60 * 1000)
    usage.track({ event: 'feature_used', feature: 'photos', source: 'main' })
    expect(sent).toHaveLength(3)
  })

  test('daily_active once per day, app_opened once per half hour', () => {
    const { usage, sent, later } = setup()
    usage.tick()
    usage.tick()
    usage.opened()
    later(10 * 60 * 1000)
    usage.opened()
    later(25 * 60 * 1000)
    usage.opened()
    later(24 * 60 * 60 * 1000)
    usage.tick()
    expect(sent.map((s) => s.event)).toEqual(['daily_active', 'app_opened', 'app_opened', 'daily_active'])
  })
})

describe('no content leaves the computer', () => {
  test('unknown keys and text-like values are dropped', () => {
    expect(
      allowed({
        feature: 'photos',
        text: 'hey are we still on for tonight',
        name: 'Pixel 9',
        path: '/Users/someone/Downloads/passport.pdf',
        code: 'denied',
        request: 'sms.send',
        minutes: 12,
        reason: 'see you at 8 pm',
        $set: { email: 'a@b.c' },
        $ip: '1.2.3.4',
      }),
    ).toEqual({ feature: 'photos', code: 'denied', request: 'sms.send', minutes: 12 })
  })

  test('a phone id that is not a plain id is ignored', () => {
    expect(phoneUsageOf({ usage: { share: true, id: 'Vaibhav’s phone' } })).toEqual({ share: true })
    expect(phoneUsageOf({ usage: { share: true, id: PHONE_ID } })).toEqual({ share: true, id: PHONE_ID })
    expect(phoneUsageOf({ usage: { share: 'yes' } })).toBeNull()
  })
})
