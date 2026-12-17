import { describe, expect, test } from 'bun:test'
import { createDecipheriv, createECDH, createHash, createHmac, generateKeyPairSync, randomBytes, sign } from 'node:crypto'
import {
  authAsker,
  AUTH_CHECK_MS,
  AUTH_INSTALL_VERSION,
  authLastWords,
  authProblem,
  authWhyWords,
  parseAuthLast,
  authPayload,
  authReply,
  CLOSE_WITHIN_MS,
  isP256Key,
  KeychainApproval,
  keychainPayload,
  openPassword,
  pamReply,
  parsePamLine,
  pollWanted,
  sealForPlugin,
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

describe('login keychain', () => {
  const computer = '0123456789abcdef'
  const { k, sealed } = sealPassword('test ✓')
  const reply = (nonce: string) => ({ t: 'ok', sig: signs(keychainPayload(nonce, computer)), k: k.toString('base64') })

  test('the explicit check waits for an open keychain and verifies a signature without using the password', async () => {
    let requests = 0
    const peer = {
      request: async (_type: string, params?: object) => {
        requests++
        return reply(String(params && 'nonce' in params && params.nonce))
      },
    }
    const approval = new KeychainApproval(
      'unreadable',
      spki,
      computer,
      () => peer,
      async () => {
        throw Error('unexpected unlock')
      },
    )
    await approval.ask('check')
    expect(requests).toBe(0)
    approval.setLocked(false)
    expect(await approval.ask('check')).toBe('Fingerprint verified. No password opened')
    await approval.ask('check')
    approval.setLocked(true)
    await approval.ask('check')
    expect(requests).toBe(1)
  })

  test('diagnostics identify missing setup without exposing the phone error', async () => {
    const peer = {
      request: async () => {
        throw Error('Set up Unlock with phone on the computer again (private detail)')
      },
    }
    const approval = new KeychainApproval(
      sealed,
      spki,
      computer,
      () => peer,
      async () => {},
    )
    approval.setLocked(true)
    expect(await approval.ask()).toBe('Phone has no unlock key for this Mac')
  })

  test('waits for the phone, asks once per lock, and clears the password after use', async () => {
    const nonces: string[] = []
    const peer = {
      request: async (type: string, params?: object) => {
        if (type !== 'unlock.keychain' || !params || !('nonce' in params)) throw Error('unexpected request')
        const nonce = String(params.nonce)
        nonces.push(nonce)
        return reply(nonce)
      },
    }
    let connected = false
    const passwords: Buffer[] = []
    const approval = new KeychainApproval(
      sealed,
      spki,
      computer,
      () => (connected ? peer : null),
      async (password) => {
        expect(password.toString()).toBe('test ✓')
        passwords.push(password)
      },
    )
    approval.setLocked(true)
    await approval.ask()
    connected = true
    await Promise.all([approval.ask(), approval.ask()])
    approval.setLocked(true)
    await approval.ask()
    expect(nonces).toHaveLength(1)
    expect(passwords).toHaveLength(1)
    expect(passwords[0].every((byte) => byte === 0)).toBe(true)
    approval.setLocked(false)
    await approval.ask()
    expect(nonces).toHaveLength(1)
    approval.setLocked(true)
    await approval.ask()
    expect(new Set(nonces).size).toBe(2)
    expect(passwords).toHaveLength(2)
  })

  test('a denial, replay, screen unlock signature or wrong key leaves the password sealed without a retry', async () => {
    for (const failure of ['denied', 'replay', 'screen', 'key']) {
      let asks = 0
      let opened = false
      const peer = {
        request: async (_type: string, params?: object) => {
          asks++
          if (failure === 'denied') throw Error('denied')
          const fresh = String(params && 'nonce' in params && params.nonce)
          if (failure === 'replay') return reply(nonce)
          if (failure === 'screen') return { ...reply(fresh), sig: signs(unlockPayload(fresh, computer, 123)) }
          return { ...reply(fresh), k: randomBytes(32).toString('base64') }
        },
      }
      const approval = new KeychainApproval(
        sealed,
        spki,
        computer,
        () => peer,
        async () => {
          opened = true
        },
      )
      approval.setLocked(true)
      await approval.ask()
      await approval.ask()
      expect(asks).toBe(1)
      expect(opened).toBe(false)
    }
  })

  test('a valid answer expires if the keychain relocks, the session ends or the phone leaves', async () => {
    for (const change of ['relock', 'cancel', 'disconnect']) {
      let opened = false
      let connected = true
      const peer = {
        request: async (_type: string, params?: object) => reply(String(params && 'nonce' in params && params.nonce)),
      }
      const approval = new KeychainApproval(
        sealed,
        spki,
        computer,
        () => (connected ? peer : null),
        async () => {
          opened = true
        },
      )
      approval.setLocked(true)
      const pending = approval.ask()
      if (change === 'relock') {
        approval.setLocked(false)
        approval.setLocked(true)
      } else if (change === 'cancel') approval.cancel()
      else connected = false
      await pending
      expect(opened).toBe(false)
    }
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
    expect(authReply('MEUCIQ==', 'c2VhbGVk')).toBe('OK MEUCIQ== c2VhbGVk\n')
    expect(authReply('MEUCIQ==', null, 'set up unlock again')).toBe('NO set up unlock again\n')
    expect(authReply(null, 'c2VhbGVk')).toBe('NO no\n')
    expect(authReply('MEUCIQ==', 'not base64!')).toBe('NO no\n')
  })
  test('names the app asking', () => {
    expect(authAsker('/System/Applications/System Settings.app')).toBe('System Settings')
    expect(authAsker('/System/Library/CoreServices/Installer.app/Contents/MacOS/Installer')).toBe('Installer')
    expect(authAsker('/usr/libexec/some-tool')).toBe('some-tool')
    expect(authAsker('?')).toBe('An app')
  })
})

describe('the password sealed to CalmOSAuth', () => {
  // The same key and sealed bytes as test_core.c, which opens them with the plugin's own code.
  const d = Buffer.from('1f'.repeat(32), 'hex')
  const recipient = createECDH('prime256v1')
  recipient.setPrivateKey(d)
  const spki = Buffer.concat([Buffer.from('3059301306072a8648ce3d020106082a8648ce3d030107034200', 'hex'), recipient.getPublicKey()]).toString('base64')
  const SEALED =
    'BAObhS22IkCKvlihjA8FZjGmykss/uwZiq4lAXytCdTo4gi2FuDcV3Wl2EB3XTja/UZ22jQQAhXovoV77SukrDAAESIzRFVmd4iZqrvM3e7/pCsqAD4Mu3O+1GfE1+XdUsmHkAPgj6PCGFpTCwd/WWekdTbAIJKBCUB64sFj/Sdh'

  /** calmos_open_password, written out again from calmos_seal.h. */
  function open(sealedB64: string, aad: string): string | null {
    const sealed = Buffer.from(sealedB64, 'base64')
    const e = sealed.subarray(0, 65)
    const iv = sealed.subarray(65, 81)
    const c = sealed.subarray(81, sealed.length - 32)
    const t = sealed.subarray(sealed.length - 32)
    const z = recipient.computeSecret(e)
    const key = (label: string) => createHash('sha256').update(`calmos-seal-v1 ${label}\0`).update(z).update(e).digest()
    const len = Buffer.alloc(4)
    len.writeUInt32BE(Buffer.byteLength(aad))
    const mac = createHmac('sha256', key('mac')).update(len).update(aad).update(e).update(iv).update(c).digest()
    if (!mac.equals(t)) return null
    const decipher = createDecipheriv('aes-256-cbc', key('enc'), iv)
    return Buffer.concat([decipher.update(c), decipher.final()]).toString('utf8')
  }

  test('seals exactly as the plugin expects', () => {
    const fixed = sealForPlugin(spki, 'Tm9uY2U=', 'correct horse', Buffer.from('2e'.repeat(32), 'hex'), Buffer.from('00112233445566778899aabbccddeeff', 'hex'))
    expect(fixed).toBe(SEALED)
    expect(open(SEALED, 'Tm9uY2U=')).toBe('correct horse')
    expect(open(SEALED, 'T3RoZXI=')).toBeNull()
  })

  test('uses a fresh key and IV every time', () => {
    const a = sealForPlugin(spki, 'n', 'pa ss ✓')!
    const b = sealForPlugin(spki, 'n', 'pa ss ✓')!
    expect(a).not.toBe(b)
    expect(open(a, 'n')).toBe('pa ss ✓')
    expect(open(b, 'n')).toBe('pa ss ✓')
  })

  test('refuses what the plugin would', () => {
    expect(sealForPlugin(spki, 'n', '')).toBeNull()
    expect(sealForPlugin(spki, 'n', 'a\0b')).toBeNull()
    expect(sealForPlugin(spki, 'n', 'x'.repeat(1025))).toBeNull()
    expect(sealForPlugin('not a key', 'n', 'pw')).toBeNull()
    const ed = generateKeyPairSync('ed25519').publicKey.export({ format: 'der', type: 'spki' }).toString('base64')
    expect(sealForPlugin(ed, 'n', 'pw')).toBeNull()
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

describe('admin prompts: is the plugin really there', () => {
  const healthy = { plugin: true, key: true, version: AUTH_INSTALL_VERSION, wrapped: true }
  const phone = { name: 'Nord 6', connected: true, offersUnlock: true }

  test('nothing wrong', () => {
    expect(authProblem(healthy, phone)).toBeNull()
    expect(authProblem({ ...healthy, wrapped: null }, phone)).toBeNull()
  })

  test('macOS took the plugin or its rights out: Fix puts it back', () => {
    for (const h of [{ plugin: false }, { key: false }, { wrapped: false }]) {
      const p = authProblem({ ...healthy, ...h }, phone)
      expect(p?.update).toBe(true)
      expect(p?.words).toContain('Press Fix')
    }
  })

  test('an install from before every right was wrapped: Update', () => {
    for (const version of [0, 1]) {
      const p = authProblem({ ...healthy, version }, phone)
      expect(p?.update).toBe(true)
      expect(p?.words).toContain('Press Update')
    }
    // 2 already covers every prompt: no nagging to update for the better record of 3.
    expect(authProblem({ ...healthy, version: 2 }, phone)).toBeNull()
  })

  test('macOS stopped taking changes partway: not shown as fully set up', () => {
    const p = authProblem({ ...healthy, stopped: true }, phone)
    expect(p?.update).toBe(true)
    expect(p?.words).toContain('some still ask for your password')
    expect(p?.words).toContain('Press Update')
  })

  test('the phone side', () => {
    expect(authProblem(healthy, { ...phone, connected: false })).toEqual({
      words: "Nord 6 isn't connected, so admin prompts ask for your password",
      update: false,
    })
    const off = authProblem(healthy, { ...phone, offersUnlock: false })
    expect(off?.update).toBe(false)
    expect(off?.words).toContain('Turn on Unlock this computer for this Mac on Nord 6')
  })

  test('the last prompt, as the plugin writes it', () => {
    expect(parseAuthLast('1765764000\tsystem.preferences\t/System/Applications/System Settings.app\tapproved\tapproved on the phone\n')).toEqual({
      at: 1765764000_000,
      right: 'system.preferences',
      client: '/System/Applications/System Settings.app',
      outcome: 'approved',
      why: 'approved on the phone',
    })
    expect(parseAuthLast('1765764000\tcom.apple.desktopservices\t/System/Library/CoreServices/Finder.app\tpassword\tno CalmOS app to ask')?.outcome).toBe('password')
    expect(parseAuthLast('1765764000\tsystem.preferences\t?\tchecking\tapproved on the phone')?.outcome).toBe('checking')
    for (const bad of ['', 'x\ty\tz', '12\ta\tb\tmaybe\tc', 'soon\ta\tb\tapproved\tc', '1\ta\tb\tapproved\tc\td'])
      expect(parseAuthLast(bad)).toBeNull()
  })

  test('approved on the phone is not shown when the Mac turned the saved password down', () => {
    const at = 1765764000_000
    const last = { at, right: 'system.preferences', client: '?', why: 'approved on the phone' }
    const approved = authLastWords({ ...last, outcome: 'approved' }, 'System Settings', 'Nord 6', at + 60_000, true)
    expect(approved).toBe('The last admin prompt, from System Settings, was approved on Nord 6')
    // Still being checked a moment ago: not a failure yet.
    expect(authLastWords({ ...last, outcome: 'checking' }, 'System Settings', 'Nord 6', at + 1_000, true)).toBe(approved)
    const stale = authLastWords({ ...last, outcome: 'checking' }, 'System Settings', 'Nord 6', at + AUTH_CHECK_MS, true)
    expect(stale).toContain("the Mac didn't take the password CalmOS keeps")
    expect(stale).toContain('set up Unlock this Mac with my phone again')
    // A right whose phone rule has no CalmOSAuth:done (an older install, or a wrapper kept from one) never turns into approved.
    expect(authLastWords({ ...last, outcome: 'checking' }, 'System Settings', 'Nord 6', at + AUTH_CHECK_MS, false)).toBe(approved)
    expect(authLastWords({ ...last, outcome: 'password', why: 'not approved' }, 'Finder', 'Nord 6', at, true)).toBe(
      "The last admin prompt, from Finder, asked for your password because it wasn't approved on Nord 6 in time",
    )
  })

  test('why a prompt went to the password, in plain words', () => {
    expect(authWhyWords('not approved', 'Nord 6')).toBe("it wasn't approved on Nord 6 in time")
    expect(authWhyWords('no CalmOS app to ask')).toBe("CalmOS wasn't running")
    expect(authWhyWords('phone not connected', 'Nord 6')).toBe("Nord 6 wasn't connected")
    expect(authWhyWords('no usable /etc/calmos/auth.conf')).toBe('this needs turning off and on again')
    expect(authWhyWords('something new')).toBe('something went wrong')
  })
})
