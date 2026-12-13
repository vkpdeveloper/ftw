import { describe, expect, test } from 'bun:test'
import { spokenBanner } from '../src/shared/banners'
import { incomingCallLabel, phonePillText } from '../src/shared/home'
import { stillRunningNotice } from '../src/main/notices'

describe('the phone pill in the title bar', () => {
  test('name, route and battery', () => {
    expect(phonePillText({ name: 'Nord 6', connected: true, path: 'lan', device: { battery: 82, charging: false } })).toBe('Nord 6 · Wi-Fi · 82%')
    expect(phonePillText({ name: 'Nord 6', connected: true, path: 'tailscale', device: { battery: 40, charging: true } })).toBe('Nord 6 · Tailscale · 40% charging')
    expect(phonePillText({ name: 'Nord 6', connected: true, path: 'usb', device: null })).toBe('Nord 6 · USB')
  })

  test('away, and the profile last', () => {
    expect(phonePillText({ name: 'Nord 6', connected: false, path: null, device: { battery: 82, charging: false } })).toBe('Nord 6 · away')
    expect(phonePillText({ name: 'Nord 6', connected: true, path: 'lan', device: { battery: 82, charging: false }, profile: 'Work' })).toBe('Nord 6 · Wi-Fi · 82% · Work')
  })
})

describe('screen readers', () => {
  test('the call card is named for who is calling', () => {
    expect(incomingCallLabel('Sam', '+1 555 0100')).toBe('Incoming call from Sam')
    expect(incomingCallLabel(null, '+1 555 0100')).toBe('Incoming call from +1 555 0100')
    expect(incomingCallLabel('', '')).toBe('Incoming call from an unknown number')
  })

  test('a banner is read with its app, title and text', () => {
    expect(spokenBanner({ title: 'Sam', body: 'See you at 3', phone: { appName: 'Messages' } })).toBe('Messages: Sam. See you at 3')
    expect(spokenBanner({ title: 'Screenshot saved', body: '' })).toBe('Screenshot saved')
  })
})

describe('closing the window', () => {
  test('says where CalmOS keeps running on each system', () => {
    expect(stillRunningNotice('darwin')).toEqual({ title: 'CalmOS is still running in the menu bar', body: 'Quit it from there.' })
    expect(stillRunningNotice('win32').title).toBe('CalmOS is still running in the system tray')
    expect(stillRunningNotice('linux').title).toBe('CalmOS is still running in the system tray')
  })
})
