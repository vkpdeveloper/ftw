import { describe, expect, test } from 'bun:test'
import { generateKeyPairSync, randomBytes, sign } from 'node:crypto'
import {
  authAsker,
  authPayload,
  authReply,
  CLOSE_WITHIN_MS,
  isP256Key,
  openPassword,
  pamReply,
  parsePamLine,
  pollWanted,
  sealPassword,
  sudoPayload,
  TRY_GAP_MS,
  unlockPayload,
  verifySignature,
  whyNot,
  type TryState,
} from '../src/main/unlockcore'

const phone = generateKeyPairSync('ec', { namedCurve: 'prime256v1' })
const spki = phone.publicKey.export({ format: 'der', type: 'spki' }).toString('base64')
const signs = (payload: Buffer) => sign('sha256', payload, phone.privateKey).toString('base64')
const b64 = (text: string) => Buffer.from(text, 'utf8').toString('base64')
const nonce = randomBytes(32).toString('base64')

describe('the sealed password', () => {
  test('opens with its key and nothing else', () => {
    const { k, sealed } = sealPassword('correct horse battery staple ✓')
    expect(sealed).not.toContain('horse')
    expect(openPassword(k, sealed)).toBe('correct horse battery staple ✓')
    expect(openPassword(randomBytes(32), sealed)).toBeNull()
    expect(openPassword(k, sealed.slice(0, -4) + 'AAAA')).toBeNull()
    expect(openPassword(k.subarray(0, 16), sealed)).toBeNull()
  })

  test('is new every time, so two set-ups share nothing', () => {
    const a = sealPassword('same')
    const b = sealPassword('same')
    expect(a.k.equals(b.k)).toBe(false)
    expect(a.sealed).not.toBe(b.sealed)
  })
})

describe('the phone signature', () => {
  test('checks out over the exact unlock payload only', () => {
    const payload = unlockPayload(nonce, '0123456789abcdef', 1765700000000)
    expect(payload.toString()).toBe(`calmos-unlock-v1\n${nonce}\n0123456789abcdef\n1765700000000`)
    const signature = signs(payload)
    expect(verifySignature(spki, payload, signature)).toBe(true)
    expect(verifySignature(spki, unlockPayload(nonce, 'fedcba9876543210', 1765700000000), signature)).toBe(false)
    expect(verifySignature(spki, unlockPayload(nonce, '0123456789abcdef', 1765700000001), signature)).toBe(false)
  })

  test('from another key, or junk, does not', () => {
    const other = generateKeyPairSync('ec', { namedCurve: 'prime256v1' })
    const payload = sudoPayload(nonce, 'vaibhav', 'mac-mini', 'rm -rf /tmp/x')
    const signature = sign('sha256', payload, other.privateKey).toString('base64')
    expect(verifySignature(spki, payload, signature)).toBe(false)
    expect(verifySignature(spki, payload, 'not a signature')).toBe(false)
    expect(verifySignature('junk', payload, signs(payload))).toBe(false)
    expect(verifySignature(spki, payload, undefined)).toBe(false)
  })

  test('only P-256 keys are taken', () => {
    expect(isP256Key(spki)).toBe(true)
    const rsa = generateKeyPairSync('rsa', { modulusLength: 1024 }).publicKey.export({ format: 'der', type: 'spki' }).toString('base64')
    expect(isP256Key(rsa)).toBe(false)
    const p384 = generateKeyPairSync('ec', { namedCurve: 'secp384r1' }).publicKey.export({ format: 'der', type: 'spki' }).toString('base64')
    expect(isP256Key(p384)).toBe(false)
    expect(isP256Key(42)).toBe(false)
  })
})

describe('the line from pam_calmos', () => {
  const line = `CALMOS1 sudo ${nonce} ${b64('vaibhav')} ${b64('mac-mini')} ${b64('sudo launchctl kickstart -k system/com.example')}\n`

  test('reads into the request it carries', () => {
    expect(parsePamLine(line)).toEqual({
      kind: 'sudo',
      nonce,
      user: 'vaibhav',
      host: 'mac-mini',
      command: 'sudo launchctl kickstart -k system/com.example',
    })
  })

  test('anything else is refused', () => {
    expect(parsePamLine('')).toBeNull()
    expect(parsePamLine(line.replace('CALMOS1', 'CALMOS2'))).toBeNull()
    expect(parsePamLine(line.replace(' sudo ', ' unlock '))).toBeNull()
    expect(parsePamLine(line.replace(nonce, 'AAAA'))).toBeNull()
    expect(parsePamLine(`CALMOS1 sudo ${nonce} ${b64('')} ${b64('h')} ${b64('c')}`)).toBeNull()
    expect(parsePamLine(`CALMOS1 sudo ${nonce} ${b64('u')} ${b64('h')} ${b64('x'.repeat(2000))}`)).toBeNull()
    expect(parsePamLine(`CALMOS1 sudo ${nonce} not*b64 ${b64('h')} ${b64('c')}`)).toBeNull()
  })

  test('answers in the shape calmos_parse_reply reads', () => {
    expect(pamReply('MEUCIQ==')).toBe('OK MEUCIQ==\n')
    expect(pamReply(null, 'Not approved\non the phone')).toBe('NO Not approved on the phone\n')
    expect(pamReply('bad sig!')).toBe('NO no\n')
  })
})

describe('the line from CalmOSAuth', () => {
  const command = 'system.preferences.sharing\n/System/Applications/System Settings.app'
  const line = `CALMOS1 auth ${nonce} ${b64('vaibhav')} ${b64('mac-mini')} ${b64(command)}\n`

  test('reads into the right and the app asking', () => {
    expect(parsePamLine(line)).toEqual({
      kind: 'auth',
      nonce,
      user: 'vaibhav',
      host: 'mac-mini',
      right: 'system.preferences.sharing',
      client: '/System/Applications/System Settings.app',
    })
  })

  test('a right that is not a right name, or no app, is refused', () => {
    expect(parsePamLine(`CALMOS1 auth ${nonce} ${b64('u')} ${b64('h')} ${b64('system.preferences')}`)).toBeNull()
    expect(parsePamLine(`CALMOS1 auth ${nonce} ${b64('u')} ${b64('h')} ${b64('\n/x')}`)).toBeNull()
    expect(parsePamLine(`CALMOS1 auth ${nonce} ${b64('u')} ${b64('h')} ${b64('rm -rf /\n/x')}`)).toBeNull()
    expect(parsePamLine(`CALMOS1 auth ${nonce} ${b64('u')} ${b64('h')} ${b64('a.b\n/x\ny')}`)).toBeNull()
  })

  test('the signature covers the right and the app, byte for byte as calmos_auth_payload builds them', () => {
    const payload = authPayload(nonce, 'vaibhav', 'mac-mini', 'system.preferences.sharing', '/System/Applications/System Settings.app')
    expect(payload.toString()).toBe(`calmos-auth-v1\n${nonce}\nvaibhav\nmac-mini\nsystem.preferences.sharing\n/System/Applications/System Settings.app`)
    const signature = signs(payload)
    expect(verifySignature(spki, payload, signature)).toBe(true)
    expect(verifySignature(spki, authPayload(nonce, 'vaibhav', 'mac-mini', 'system.privilege.admin', '/System/Applications/System Settings.app'), signature)).toBe(false)
    // A sudo approval is not an admin-prompt one.
    expect(verifySignature(spki, sudoPayload(nonce, 'vaibhav', 'mac-mini', 'system.preferences.sharing'), signature)).toBe(false)
  })

  test('answers in the shape calmos_parse_auth_reply reads', () => {
    expect(authReply('MEUCIQ==', 'pa ss ✓')).toBe(`OK MEUCIQ== ${b64('pa ss ✓')}\n`)
    expect(authReply('MEUCIQ==', null, 'set up unlock again')).toBe('NO set up unlock again\n')
    expect(authReply(null, 'pw')).toBe('NO no\n')
    expect(authReply('MEUCIQ==', 'a\0b')).toBe('NO no\n')
  })

  test('names the app asking', () => {
    expect(authAsker('/System/Applications/System Settings.app')).toBe('System Settings')
    expect(authAsker('/System/Library/CoreServices/Installer.app/Contents/MacOS/Installer')).toBe('Installer')
    expect(authAsker('/usr/libexec/some-tool')).toBe('some-tool')
    expect(authAsker('?')).toBe('An app')
  })
})

describe('when to try unlocking', () => {
  const ready: TryState = {
    now: 1_000_000,
    locked: true,
    idleS: 0,
    triedThisLock: false,
    lastTryAt: 0,
    closeAt: 1_000_000 - 2000,
    path: 'usb',
    phoneOffers: true,
    setUp: true,
  }

  test('someone at the keys, the phone close by on USB or the same Wi-Fi', () => {
    expect(whyNot(ready)).toBeNull()
    expect(whyNot({ ...ready, path: 'lan' })).toBeNull()
  })

  test('never over Tailscale, never twice for one lock, never with nobody there', () => {
    expect(whyNot({ ...ready, path: 'tailscale' })).toBe('phone not near')
    expect(whyNot({ ...ready, path: null })).toBe('phone not connected')
    expect(whyNot({ ...ready, triedThisLock: true })).toBe('tried this lock')
    expect(whyNot({ ...ready, lastTryAt: ready.now - TRY_GAP_MS + 1 })).toBe('tried lately')
    expect(whyNot({ ...ready, idleS: 30 })).toBe('nobody at the keys')
    expect(whyNot({ ...ready, locked: false })).toBe('not locked')
    expect(whyNot({ ...ready, setUp: false })).toBe('not set up')
    expect(whyNot({ ...ready, phoneOffers: false })).toBe('phone does not offer it')
  })

  test('the phone has to have been heard close by just now', () => {
    expect(whyNot({ ...ready, closeAt: null })).toBe('phone not close by')
    expect(whyNot({ ...ready, closeAt: ready.now - CLOSE_WITHIN_MS - 1 })).toBe('phone not close by')
  })
})

describe('the lock-screen watch', () => {
  test('runs only while locked with Unlock with phone set up', () => {
    expect(pollWanted(true, true)).toBe(true)
    // Locked, but never set up: no 300 ms watch for everyone else.
    expect(pollWanted(true, false)).toBe(false)
    expect(pollWanted(false, true)).toBe(false)
    expect(pollWanted(false, false)).toBe(false)
  })
})
