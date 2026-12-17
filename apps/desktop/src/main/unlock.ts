// Unlock with phone and sudo with phone on this computer (macOS), both off
// until the person sets them up in Settings > Phone as a remote. The rules
// live in unlockcore.ts; see docs/companion-protocol-unlock.md.
//
// Unlock: the login password is checked, sealed with a fresh key K that
// only the phone keeps, and the sealed copy stays here inside safeStorage.
// When someone is at the locked computer and the phone is close by on USB or
// the same Wi-Fi, the phone is asked once for K; its signed answer opens the
// password, which calmos-keys types into the lock screen. One try per lock.
//
// Login keychain: the same sealed password with a separate fingerprint
// approval, once per keychain lock. No app-specific access is granted.
//
// sudo: pam_calmos (native/pam_calmos) asks over a Unix socket; the request
// goes to the phone as it is, and the phone's signature goes back to the
// module, which checks it against the key pinned in /etc/calmos itself.
//
// Admin prompts (macOS): the CalmOSAuth plugin (native/pam_calmos/calmos_auth.c)
// asks over the same socket when System Settings or an installer wants an
// administrator. The phone shows which app asks, signs it after a
// fingerprint and hands back K; this opens the sealed login password and
// sends it with the signature to the plugin, which checks the signature
// against its own pinned key and lets macOS check the password. Needs Unlock
// with phone set up, since that is where the sealed password and K live.
import { app, Notification, powerMonitor, safeStorage, systemPreferences } from 'electron'
import { type ChildProcess, execFile, spawn } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import { chmodSync, existsSync, lstatSync, mkdirSync, readFileSync, unlinkSync } from 'node:fs'
import { createServer, type Server, type Socket } from 'node:net'
import { homedir, userInfo } from 'node:os'
import { join } from 'node:path'
import { pathOf } from './discovery'
import type { PhoneLink } from './link'
import { readJson, writeJson } from './store'
import type { Settings, UnlockOutcome, UnlockStatus } from '../shared/bridge'
import {
  authAsker,
  type AuthHealth,
  AUTH_COVERS_ALL_VERSION,
  authPayload,
  authProblem,
  authReply,
  AUTH_CHECK_MS,
  authLastWords,
  parseAuthLast,
  CONFIRM_MS,
  isP256Key,
  KeychainApproval,
  openPassword,
  type PamAsk,
  pamReply,
  p256Point,
  parsePamLine,
  RTT_MAX_MS,
  sealForPlugin,
  sealPassword,
  SUDO_RELAY_MS,
  sudoPayload,
  unlockPayload,
  pollWanted,
  verifySignature,
  whyNot,
} from './unlockcore'

const POLL_MS = 300
const MAC = process.platform === 'darwin'
const LINUX = process.platform === 'linux'

interface UnlockFile {
  /** The phone that holds K, by its id (fingerprint). */
  phoneId?: string
  /** The sealed password, encrypted again by safeStorage, base64. */
  sealed?: string
  /** The phone's keys, base64 SPKI: quiet unlocks, and fingerprint approvals. */
  unlockKey?: string
  approveKey?: string
  /** sudo with phone: the phone whose key pam_calmos pins. */
  sudoPhoneId?: string
  sudoKey?: string
  /** Admin prompts with phone: the unlock phone's approval key, as pinned in /etc/calmos/auth.conf. */
  authPhoneId?: string
  authKey?: string
  /** The installer version a Mac notification last asked to update to (tellAuthUpdate), so it asks once. */
  authUpdateTold?: number
}

/** Checks the login password of the person signed in, without putting it on a command line. */
const VERIFY_PASSWORD = `
ObjC.import('Foundation')
ObjC.import('OpenDirectory')
function run(argv) {
  var data = $.NSFileHandle.fileHandleWithStandardInput.readDataToEndOfFile
  var password = $.NSString.alloc.initWithDataEncoding(data, $.NSUTF8StringEncoding)
  var node = $.ODNode.nodeWithSessionTypeError($.ODSession.defaultSession, 0x2200, $())
  var record = node.recordWithRecordTypeNameAttributesError('dsRecTypeStandard:Users', $(argv[0]), $(), $())
  if (!record || record.isNil()) return 'NO'
  return record.verifyPasswordError(password, $()) ? 'OK' : 'NO'
}
`

export class PhoneUnlock {
  private file: UnlockFile = {}
  private locked = false
  private keychain?: { watcher: ChildProcess; approval: KeychainApproval }
  private checkKeychain = process.argv.includes('--check-login-keychain')
  keychainStatus?: string
  private inactive = false
  private sleeping = false
  private triedThisLock = false
  private lastTryAt = 0
  private busy = false
  private poll: ReturnType<typeof setInterval> | null = null
  private confirm: ((ok: boolean) => void) | null = null
  private server: Server | null = null
  private lastNote: string | null = null
  /** Whether a right the installer always wraps still asks CalmOSAuth: null until checked, rechecked each minute while shown. */
  private authWrapped: boolean | null = null
  private authWrappedAt = 0
  private authChecking = false
  private authCheckTimer: ReturnType<typeof setTimeout> | null = null
  /** Bumped by authInstall, so a check that started before it can't store what it read then. */
  private authCheckRound = 0
  private authToldAt = 0

  constructor(
    private readonly settings: () => Settings,
    private readonly links: () => Iterable<PhoneLink>,
    private readonly hooks: {
      /** When the phone's beacon was last heard Close by (Nearby). */
      closeAt(phoneId: string): number | null
      /** This computer's fingerprint, which the phone signs into each unlock. */
      fingerprint(): string
      /** Settings that only this file changes. */
      save(patch: Partial<Settings>): void
      changed(): void
      /** [wantsScanner] may have changed (locked, unlocked): Nearby looks again now. */
      scannerChanged?(): void
    },
  ) {}

  get unlockSupported(): boolean {
    return MAC
  }

  /** Mac: sudo in Terminal. Linux: sudo and polkit (install-linux.sh). */
  get sudoSupported(): boolean {
    return MAC || LINUX
  }

  /** macOS's own administrator prompts, through the CalmOSAuth plugin. */
  get authSupported(): boolean {
    return MAC
  }

  /** Whether Unlock with phone is set up here. */
  get unlockSetUp(): boolean {
    return this.unlockSupported && !!this.settings()?.unlockWithPhone && !!this.file.sealed
  }

  /** Whether Nearby should listen all the time even with its own lock off: only while locked, the one time an unlock can happen. */
  get wantsScanner(): boolean {
    return pollWanted(this.locked, this.unlockSetUp)
  }

  start() {
    this.file = readJson<UnlockFile>('unlock.json', {})
    if (!this.unlockSupported && !this.sudoSupported) return
    if (this.unlockSupported) {
      powerMonitor.on('lock-screen', () => this.onLock())
      powerMonitor.on('unlock-screen', () => this.onUnlock())
      powerMonitor.on('user-did-resign-active', () => {
        this.inactive = true
        this.keychain?.approval.cancel()
      })
      powerMonitor.on('user-did-become-active', () => {
        this.inactive = false
        this.askKeychain()
      })
      powerMonitor.on('suspend', () => {
        this.sleeping = true
        this.keychain?.approval.cancel()
      })
      powerMonitor.on('resume', () => {
        this.sleeping = false
        this.askKeychain()
      })
      if (powerMonitor.getSystemIdleState(1) === 'locked') this.onLock()
      this.watchKeychain()
    }
    this.syncSudo()
    this.tellAuthUpdate()
    app.on('will-quit', () => this.stop())
  }

  stop() {
    this.stopKeychain()
    this.stopPoll()
    this.closeServer()
  }

  status(): UnlockStatus {
    const settings = this.settings()
    const phone = this.phoneLink(this.file.phoneId)
    const sudoPhone = this.phoneLink(this.file.sudoPhoneId)
    return {
      unlockSupported: this.unlockSupported,
      sudoSupported: this.sudoSupported,
      unlockOn: !!settings?.unlockWithPhone && !!this.file.sealed,
      sudoOn: !!settings?.sudoWithPhone && !!this.file.sudoKey,
      authSupported: this.authSupported,
      authOn: this.authOn,
      authStale: this.authInstalled && !this.authOn,
      ...this.authDiagnosis(),
      phoneName: phone?.phone.name ?? sudoPhone?.phone.name,
      phoneOffersUnlock: this.offers('unlock'),
      phoneOffersSudo: this.offers('sudo'),
      note: this.lastNote ?? undefined,
    }
  }

  // ---- setting up --------------------------------------------------------

  /** Checks [password], seals it, and hands K to the connected phone that offers unlock. */
  async setup(password: unknown): Promise<UnlockOutcome> {
    if (!this.unlockSupported) return { ok: false, message: 'Unlock with phone works on a Mac for now' }
    if (typeof password !== 'string' || !password || password.length > 1024) return { ok: false, message: 'Type your login password' }
    if (!safeStorage.isEncryptionAvailable()) return { ok: false, message: 'This Mac cannot keep it safe right now' }
    const link = this.offering('unlock')
    if (!link?.peer)
      return {
        ok: false,
        message: 'Turn on Unlock this computer for this Mac on your phone, in Settings > Computers',
      }
    if (!systemPreferences.isTrustedAccessibilityClient(true)) {
      return {
        ok: false,
        message: 'Allow CalmOS in System Settings > Privacy & Security > Accessibility, then try again',
      }
    }
    if (!(await checkPassword(password)))
      return {
        ok: false,
        message: "That isn't the login password for this Mac",
      }
    const { k, sealed } = sealPassword(password)
    try {
      const reply = await link.peer.request('unlock.setup', { k: k.toString('base64') }, { timeoutMs: 15_000 })
      if (!isP256Key(reply.unlockKey)) return { ok: false, message: 'The phone did not answer with its key' }
      this.file = {
        ...this.file,
        phoneId: link.phone.id,
        sealed: safeStorage.encryptString(sealed).toString('base64'),
        unlockKey: reply.unlockKey,
        approveKey: isP256Key(reply.approveKey) ? reply.approveKey : undefined,
      }
      writeJson('unlock.json', this.file)
      this.lastNote = null
      this.hooks.save({ unlockWithPhone: true })
      this.watchKeychain()
      this.syncPoll()
      return {
        ok: true,
        message: `${link.phone.name} can unlock this Mac now`,
      }
    } catch (error) {
      return {
        ok: false,
        message: error instanceof Error ? error.message : 'The phone did not answer',
      }
    } finally {
      k.fill(0)
    }
  }

  /** Turns unlocking off: the sealed password goes here, and K goes on the phone. */
  async forget(): Promise<void> {
    this.stopKeychain()
    const phone = this.phoneLink(this.file.phoneId)
    if (phone?.peer) void phone.peer.request('unlock.forget', {}, { timeoutMs: 5000 }).catch(() => {})
    this.file = {
      ...this.file,
      phoneId: undefined,
      sealed: undefined,
      unlockKey: undefined,
      approveKey: undefined,
    }
    writeJson('unlock.json', this.file)
    this.lastNote = null
    this.hooks.save({ unlockWithPhone: false })
    this.syncPoll()
  }

  /** Puts pam_calmos in place, with the phone's approval key, after macOS's administrator prompt. */
  async sudoInstall(): Promise<UnlockOutcome> {
    if (!this.sudoSupported) return { ok: false, message: 'sudo with phone works on a Mac or Linux for now' }
    const link = this.offering('sudo')
    if (!link?.peer)
      return {
        ok: false,
        message: 'Turn on Approve admin commands for this Mac on your phone, in Settings > Computers',
      }
    const module = nativePath(MAC ? 'pam_calmos.so.2' : 'pam_calmos.so')
    const script = nativePath(MAC ? 'install-mac.sh' : 'install-linux.sh')
    if (!existsSync(module) || !existsSync(script))
      return {
        ok: false,
        message: 'This build of CalmOS does not include sudo with phone',
      }
    let key: unknown
    try {
      key = (await link.peer.request('sudo.key', {}, { timeoutMs: 15_000 })).key
    } catch (error) {
      return {
        ok: false,
        message: error instanceof Error ? error.message : 'The phone did not answer',
      }
    }
    if (!isP256Key(key)) return { ok: false, message: 'The phone did not answer with its key' }
    const ran = await asAdmin([script, module, key])
    if (!ran.ok) return ran
    this.file = { ...this.file, sudoPhoneId: link.phone.id, sudoKey: key }
    writeJson('unlock.json', this.file)
    this.hooks.save({ sudoWithPhone: true })
    this.syncSudo()
    return {
      ok: true,
      message: `sudo in Terminal asks ${link.phone.name} first now`,
    }
  }

  async sudoUninstall(): Promise<UnlockOutcome> {
    const script = nativePath(MAC ? 'uninstall-mac.sh' : 'uninstall-linux.sh')
    if (!existsSync(script))
      return {
        ok: false,
        message: 'This build of CalmOS does not include sudo with phone',
      }
    const ran = await asAdmin([script])
    if (!ran.ok) return ran
    this.file = { ...this.file, sudoPhoneId: undefined, sudoKey: undefined }
    writeJson('unlock.json', this.file)
    this.hooks.save({ sudoWithPhone: false })
    this.syncSudo()
    return { ok: true, message: 'sudo asks for your password again' }
  }

  /**
   * Puts the CalmOSAuth plugin in place and wraps macOS's administrator rights
   * so the phone is asked first, after macOS's administrator prompt. Uses the
   * approval key and sealed password from Unlock with phone.
   */
  async authInstall(): Promise<UnlockOutcome> {
    if (!this.authSupported) return { ok: false, message: 'Admin prompts with phone work on a Mac' }
    if (!this.file.sealed || !this.file.phoneId) return { ok: false, message: 'Set up Unlock this Mac with my phone first' }
    if (!isP256Key(this.file.approveKey)) return { ok: false, message: 'Set up Unlock with phone again, so the phone can approve with your fingerprint' }
    const bundle = nativePath('CalmOSAuth.bundle')
    const script = nativePath('install-mac-auth.sh')
    if (!existsSync(bundle) || !existsSync(script) || !existsSync(nativePath('uninstall-mac-auth.sh')) || !existsSync(nativePath('calmos-auth-key')))
      return { ok: false, message: 'This build of CalmOS does not include admin prompts with phone' }
    // Wrapping every admin right takes about a second each: a minute or two.
    const ran = await asAdmin([script, bundle, this.file.approveKey], 600_000)
    // Forget what the last check saw, so a Fix that worked doesn't keep showing the warning for up to a minute.
    this.authCheckRound++
    this.authChecking = false
    this.authWrapped = null
    this.authWrappedAt = 0
    if (!ran.ok) return ran
    this.file = { ...this.file, authPhoneId: this.file.phoneId, authKey: this.file.approveKey }
    writeJson('unlock.json', this.file)
    this.hooks.save({ adminPromptsWithPhone: true })
    this.syncSudo()
    const phone = this.phoneLink(this.file.phoneId)
    const name = phone?.phone.name ?? 'your phone'
    if (readAuthHealth(null).stopped)
      return { ok: true, message: `Most admin prompts on this Mac ask ${name} first now, but macOS stopped taking changes before the rest` }
    return { ok: true, message: `Admin prompts on this Mac ask ${name} first now` }
  }

  async authUninstall(): Promise<UnlockOutcome> {
    const script = nativePath('uninstall-mac-auth.sh')
    if (!existsSync(script)) return { ok: false, message: 'This build of CalmOS does not include admin prompts with phone' }
    const ran = await asAdmin([script])
    if (!ran.ok) return ran
    this.file = { ...this.file, authPhoneId: undefined, authKey: undefined }
    writeJson('unlock.json', this.file)
    this.hooks.save({ adminPromptsWithPhone: false })
    this.syncSudo()
    return { ok: true, message: 'Admin prompts ask for your password again' }
  }

  /** The plugin is installed for this Mac (authInstall), whatever has changed since. */
  private get authInstalled(): boolean {
    return this.authSupported && !!this.settings()?.adminPromptsWithPhone && !!this.file.authKey
  }

  /**
   * Installed, and still for the phone and password Unlock with phone holds now:
   * forgetting it, or setting it up with another phone, leaves the plugin
   * pinned to a key that can no longer open the password, so prompts go
   * straight to the password until it is turned off and on again.
   */
  private get authOn(): boolean {
    return (
      this.authInstalled &&
      !!this.file.sealed &&
      this.file.authPhoneId === this.file.phoneId &&
      this.file.authKey === this.file.approveKey
    )
  }

  private get sudoOn(): boolean {
    return this.sudoSupported && !!this.settings()?.sudoWithPhone && !!this.file.sudoKey
  }

  // ---- unlocking ---------------------------------------------------------

  private onLock() {
    this.locked = true
    this.keychain?.approval.cancel()
    this.triedThisLock = false
    this.syncPoll()
    this.hooks.scannerChanged?.()
  }

  private onUnlock() {
    this.locked = false
    this.syncPoll()
    this.hooks.scannerChanged?.()
    this.confirm?.(true)
    this.askKeychain()
  }

  /** The lock-screen check runs only while locked with Unlock with phone set up; nobody else pays for it. */
  private syncPoll() {
    const want = pollWanted(this.locked, this.unlockSetUp)
    if (want && !this.poll) this.poll = setInterval(() => this.tick(), POLL_MS)
    if (!want) this.stopPoll()
  }

  private stopPoll() {
    if (this.poll) clearInterval(this.poll)
    this.poll = null
  }

  private tick() {
    if (this.busy) return
    const link = this.phoneLink(this.file.phoneId)
    const host = link?.sessionHost ?? null
    const why = whyNot({
      now: Date.now(),
      locked: this.locked,
      idleS: powerMonitor.getSystemIdleTime(),
      triedThisLock: this.triedThisLock,
      lastTryAt: this.lastTryAt,
      closeAt: link ? this.hooks.closeAt(link.phone.id) : null,
      path: link?.peer && host ? pathOf(host) : null,
      phoneOffers: !!link?.live.features.includes('unlock'),
      setUp: this.unlockSetUp,
    })
    if (why || !link) return
    this.busy = true
    this.triedThisLock = true
    this.lastTryAt = Date.now()
    void this.attempt(link).finally(() => (this.busy = false))
  }

  private async attempt(link: PhoneLink) {
    const peer = link.peer
    if (!peer || !this.file.sealed) return
    const askFirst = !!this.settings()?.unlockAskFirst
    const fail = (reason: string) => {
      this.lastNote = reason
      this.hooks.changed()
      peer.send({ t: 'unlock.result', ok: false, reason })
    }
    try {
      const sentAt = performance.now()
      await peer.request('unlock.ping', {}, { timeoutMs: 2000 })
      if (performance.now() - sentAt > RTT_MAX_MS) return fail('The phone answered too slowly to be beside the Mac.')
      const nonce = randomBytes(32).toString('base64')
      const t = Date.now()
      const reply = await peer.request('unlock.ask', { nonce, t, askFirst }, { timeoutMs: askFirst ? 25_000 : 5000 })
      // Ask on phone first takes only a fingerprint approval; quiet mode takes either.
      const key = reply.key === 'approve' ? this.file.approveKey : askFirst ? undefined : this.file.unlockKey
      if (!key || !verifySignature(key, unlockPayload(nonce, this.hooks.fingerprint(), t), reply.sig)) {
        return fail('The phone’s answer did not check out. Set up Unlock with phone again.')
      }
      if (!this.locked) return
      const k = typeof reply.k === 'string' ? Buffer.from(reply.k, 'base64') : Buffer.alloc(0)
      let password: string | null = null
      try {
        password = openPassword(k, safeStorage.decryptString(Buffer.from(this.file.sealed, 'base64')))
      } catch {
        password = null
      } finally {
        k.fill(0)
      }
      if (!password) return fail('Set up Unlock with phone again on the Mac.')
      await wakeDisplay()
      const typed = await typeIntoLockScreen(password)
      password = null
      if (!typed) return fail('The Mac would not take typing. Check Accessibility for CalmOS.')
      const unlocked = await this.waitForUnlock()
      if (!unlocked) return fail('The Mac did not unlock. If the password changed, set up Unlock with phone again.')
      this.lastNote = null
      peer.send({ t: 'unlock.result', ok: true })
    } catch (error) {
      fail(error instanceof Error ? error.message : 'The phone did not answer.')
    }
  }

  private waitForUnlock(): Promise<boolean> {
    if (!this.locked) return Promise.resolve(true)
    return new Promise((resolve) => {
      const timer = setTimeout(() => done(false), CONFIRM_MS)
      const done = (ok: boolean) => {
        clearTimeout(timer)
        this.confirm = null
        resolve(ok)
      }
      this.confirm = done
    })
  }

  // ---- login keychain ----------------------------------------------------

  private watchKeychain() {
    this.stopKeychain()
    const { sealed, approveKey } = this.file
    const computer = this.hooks.fingerprint()
    if (!this.unlockSetUp || !sealed || !computer || !isP256Key(approveKey)) return
    const helper = nativePath('calmos-keychain')
    if (!existsSync(helper)) return
    // safeStorage itself needs the login keychain. Unwrap only its outer layer
    // while CalmOS has access at startup. The inner copy still needs the phone.
    let inner: string
    try {
      inner = safeStorage.decryptString(Buffer.from(sealed, 'base64'))
    } catch {
      return
    }
    const approval = new KeychainApproval(
      inner,
      approveKey,
      computer,
      () => this.keychainPeer(),
      async (password) => {
        const ok = await unlockKeychain(helper, password)
        if (!ok && this.keychain?.approval === approval && Notification.isSupported()) {
          new Notification({
            title: 'Could not unlock the login keychain',
            body: 'Enter your keychain password on the Mac. It may be different from your login password.',
            silent: true,
          }).show()
        }
      },
    )
    const watcher = spawn(helper, ['watch'], { stdio: ['pipe', 'pipe', 'ignore'] })
    this.keychain = { watcher, approval }
    watcher.stdin.on('error', () => {})
    watcher.stdout.on('data', (states: Buffer) => {
      if (this.keychain?.watcher !== watcher) return
      for (const state of states.toString('ascii')) {
        if (state === 'L') this.checkKeychain = false
        approval.setLocked(state === 'L')
      }
      this.askKeychain()
    })
    const ended = () => {
      if (this.keychain?.watcher === watcher) this.stopKeychain()
    }
    watcher.on('error', ended)
    watcher.on('exit', ended)
  }

  private stopKeychain() {
    this.keychain?.approval.cancel()
    this.keychain?.watcher.stdin?.end()
    this.keychain = undefined
    this.keychainStatus = undefined
  }

  private keychainPeer() {
    if (!this.unlockSetUp) return 'Unlock not set up'
    if (this.locked || this.inactive || this.sleeping) return 'Waiting for active Mac session'
    const link = this.phoneLink(this.file.phoneId)
    if (!link?.peer || !link.sessionHost) return 'Waiting for paired phone'
    if (!link.live.features.includes('unlock')) return 'Phone does not offer unlock'
    if (!link.live.features.includes('loginKeychain')) return 'Phone does not offer keychain approval'
    const path = pathOf(link.sessionHost)
    if (path !== 'lan' && path !== 'usb') return 'Waiting for USB or Wi-Fi'
    const state = powerMonitor.getSystemIdleState(1)
    return state === 'active' || state === 'idle' ? link.peer : 'Mac screen locked or unavailable'
  }

  /** A lock may have happened while the Mac was asleep or the phone was away. */
  askKeychain() {
    const current = this.keychain
    if (!current) return
    void current.approval
      .ask(this.checkKeychain ? 'check' : 'unlock')
      .then((status) => {
        if (!status || this.keychain !== current || this.keychainStatus === status) return
        this.keychainStatus = status
        console.info('Login keychain:', status)
      })
      .catch(() => console.warn('Login keychain: check failed'))
  }

  // ---- sudo --------------------------------------------------------------

  /** The socket pam_calmos and CalmOSAuth dial: there only while sudo or admin prompts with phone are on. */
  syncSudo() {
    const on = this.sudoOn || this.authOn
    if (on && !this.server) this.openServer()
    if (!on && this.server) this.closeServer()
  }

  private openServer() {
    const path = socketPath()
    mkdirSync(join(path, '..'), { recursive: true, mode: 0o700 })
    try {
      unlinkSync(path)
    } catch {
      // None left from before.
    }
    const server = createServer((socket) => this.onPam(socket))
    server.on('error', () => this.closeServer())
    server.listen(path, () => {
      try {
        chmodSync(path, 0o600)
      } catch {
        this.closeServer()
      }
    })
    this.server = server
  }

  private closeServer() {
    const server = this.server
    this.server = null
    if (!server) return
    server.close()
    try {
      unlinkSync(socketPath())
    } catch {
      // Already gone.
    }
  }

  private onPam(socket: Socket) {
    let buffer = ''
    let answered = false
    const answer = (line: string) => {
      if (answered) return
      answered = true
      socket.end(line)
    }
    socket.setEncoding('utf8')
    socket.setTimeout(SUDO_RELAY_MS + 2000, () => socket.destroy())
    socket.on('error', () => {})
    socket.on('data', (text: string) => {
      buffer += text
      if (buffer.length > 8192) return answer(pamReply(null, 'too long'))
      const at = buffer.indexOf('\n')
      if (at < 0) return
      const ask = parsePamLine(buffer.slice(0, at + 1))
      if (!ask) return answer(pamReply(null, 'bad request'))
      if (ask.kind === 'auth') return this.onAuth(ask, answer)
      if (!this.sudoOn) return answer(pamReply(null, 'sudo with phone is off'))
      const link = this.phoneLink(this.file.sudoPhoneId)
      const key = this.file.sudoKey
      if (!link?.peer || !key || !link.live.features.includes('sudo')) return answer(pamReply(null, 'phone not connected'))
      link.peer
        .request(
          'sudo.ask',
          {
            nonce: ask.nonce,
            user: ask.user,
            host: ask.host,
            command: ask.command,
          },
          { timeoutMs: SUDO_RELAY_MS },
        )
        .then((reply) => {
          // pam_calmos checks it again against its own pinned key; this only keeps a bad answer from going there.
          const ok = verifySignature(key, sudoPayload(ask.nonce, ask.user, ask.host, ask.command), reply.sig)
          answer(pamReply(ok ? String(reply.sig) : null, ok ? undefined : 'bad signature'))
        })
        .catch(() => answer(pamReply(null, 'not approved')))
    })
  }

  /**
   * One of macOS's administrator prompts, from CalmOSAuth. The phone signs
   * what it showed and hands back K; the plugin gets the signature and the
   * password, and checks both itself. Anything wrong answers NO at once, so
   * macOS shows its normal password prompt.
   */
  private onAuth(ask: Extract<PamAsk, { kind: 'auth' }>, answer: (line: string) => void) {
    const key = this.file.authKey
    const sealed = this.file.sealed
    if (!this.authOn || !key || !sealed) return answer(authReply(null, null, 'admin prompts with phone are off'))
    if (ask.user !== userInfo().username) return answer(authReply(null, null, 'another user'))
    // Anyone running as this user can ask over the socket, so the password
    // only ever leaves sealed to the plugin's root-only key.
    const pluginKey = readPluginKey()
    if (!pluginKey) {
      this.tellAuthPassword(authAsker(ask.client))
      return answer(authReply(null, null, 'turn admin prompts with phone off and on again'))
    }
    const link = this.phoneLink(this.file.authPhoneId)
    if (!link?.peer || !link.live.features.includes('unlock')) {
      this.tellAuthPassword(authAsker(ask.client))
      return answer(authReply(null, null, 'phone not connected'))
    }
    const asker = authAsker(ask.client)
    if (Notification.isSupported()) {
      new Notification({ title: `Approve on ${link.phone.name}`, body: `${asker} wants to change system settings`, silent: true }).show()
    }
    link.peer
      .request(
        'unlock.auth',
        { nonce: ask.nonce, user: ask.user, host: ask.host, right: ask.right, client: ask.client },
        { timeoutMs: SUDO_RELAY_MS },
      )
      .then((reply) => {
        // The plugin checks the signature again against its own pinned key; this only keeps a bad answer from going there.
        if (!verifySignature(key, authPayload(ask.nonce, ask.user, ask.host, ask.right, ask.client), reply.sig)) {
          return answer(authReply(null, null, 'bad signature'))
        }
        const k = typeof reply.k === 'string' ? Buffer.from(reply.k, 'base64') : Buffer.alloc(0)
        let forPlugin: string | null = null
        try {
          const password = openPassword(k, safeStorage.decryptString(Buffer.from(sealed, 'base64')))
          forPlugin = password ? sealForPlugin(pluginKey, ask.nonce, password) : null
        } catch {
          forPlugin = null
        } finally {
          k.fill(0)
        }
        answer(authReply(String(reply.sig), forPlugin, forPlugin ? undefined : 'set up unlock again'))
      })
      .catch((error: unknown) => {
        // The phone lost K for this Mac, or has no fingerprint: the person can fix those, so say so.
        const words = String((error as { message?: unknown })?.message ?? error)
        if (/set up unlock|fingerprint/i.test(words)) {
          this.tellAuthPassword(asker, /fingerprint/i.test(words) ? `Set up a fingerprint on ${link.phone.name} first` : 'Set up Unlock this Mac with my phone again')
          return answer(authReply(null, null, 'set up unlock again'))
        }
        answer(authReply(null, null, 'not approved'))
      })
  }

  /**
   * What Settings shows under Admin prompts with my phone when it is on but
   * can't reach the phone: macOS took the plugin or its rights out (a macOS
   * update can), an older install covers only some prompts, macOS stopped
   * taking changes partway, or the phone isn't offering Unlock this computer.
   * And how the last prompt went.
   */
  private authDiagnosis(): Pick<UnlockStatus, 'authProblem' | 'authFix' | 'authLast'> {
    if (!this.authOn) return {}
    this.checkAuthWrapped()
    const link = this.phoneLink(this.file.authPhoneId)
    const name = link?.phone.name
    const health = readAuthHealth(this.authWrapped)
    const problem = authProblem(health, {
      name,
      connected: !!link?.peer,
      offersUnlock: !!link?.live.features.includes('unlock'),
    })
    const last = readAuthLast()
    let authLast: string | undefined
    const now = Date.now()
    if (last && now - last.at < AUTH_LAST_SHOWN_MS) {
      const asker = authAsker(last.client)
      authLast = authLastWords(last, asker, name, now, readAuthRecorded().has(last.right))
      // Its words change once the Mac had time to check the password: show that without waiting for something else to change.
      if (last.outcome === 'checking' && now - last.at < AUTH_CHECK_MS && !this.authCheckTimer) {
        this.authCheckTimer = setTimeout(() => {
          this.authCheckTimer = null
          this.hooks.changed()
        }, last.at + AUTH_CHECK_MS - now + 500)
      }
    }
    return { authProblem: problem?.words, authFix: problem?.update || undefined, authLast }
  }

  /** Reads one wrapped right as anyone can (security authorizationdb read), at most once a minute. */
  private checkAuthWrapped() {
    if (!MAC || this.authChecking || Date.now() - this.authWrappedAt < 60_000) return
    this.authChecking = true
    const round = this.authCheckRound
    execFile('/usr/bin/security', ['authorizationdb', 'read', AUTH_ALWAYS_WRAPPED], { timeout: 10_000 }, (error, stdout) => {
      // authInstall ran since this started: what it read is from before, and a fresh check follows.
      if (round !== this.authCheckRound) return
      this.authChecking = false
      this.authWrappedAt = Date.now()
      const wrapped = error ? null : String(stdout).includes(`${AUTH_PREFIX}.phone.`)
      if (wrapped === this.authWrapped) return
      this.authWrapped = wrapped
      this.hooks.changed()
    })
  }

  /** Once per installer version: an older install covers only some admin prompts until it is updated in Settings. */
  private tellAuthUpdate() {
    if (!this.authOn || (this.file.authUpdateTold ?? 0) >= AUTH_COVERS_ALL_VERSION) return
    if (readAuthHealth(null).version >= AUTH_COVERS_ALL_VERSION) return
    this.file = { ...this.file, authUpdateTold: AUTH_COVERS_ALL_VERSION }
    writeJson('unlock.json', this.file)
    if (!Notification.isSupported()) return
    new Notification({
      title: 'Admin prompts with your phone can cover more now',
      body: 'Some admin prompts still ask for your password. Press Update in Settings > Phone as a remote.',
      silent: true,
    }).show()
  }

  /** A prompt is about to ask for the password for a reason the person can fix: say so on the Mac, at most once a minute. */
  private tellAuthPassword(asker: string, why?: string) {
    const now = Date.now()
    if (now - this.authToldAt < 60_000 || !Notification.isSupported()) return
    this.authToldAt = now
    this.authWrappedAt = 0
    const problem = why ?? this.authDiagnosis().authProblem
    new Notification({
      title: `${asker} asks for your password`,
      body: problem ?? 'Your phone could not be asked. See Settings > Phone as a remote.',
      silent: true,
    }).show()
    this.hooks.changed()
  }

  // ---- helpers -----------------------------------------------------------

  private phoneLink(id: string | undefined): PhoneLink | undefined {
    if (!id) return undefined
    return [...this.links()].find((l) => l.phone.id === id)
  }

  private offering(feature: 'unlock' | 'sudo'): PhoneLink | undefined {
    return [...this.links()].find((l) => l.peer && l.live.features.includes(feature))
  }

  private offers(feature: 'unlock' | 'sudo'): boolean {
    return !!this.offering(feature)
  }
}

/** Where pam_calmos looks: fixed, so the module needs no setting (pam_calmos.c socket_path). */
export function socketPath(): string {
  if (MAC) return join(homedir(), 'Library', 'Application Support', 'CalmOS', 'calmos-pam.sock')
  return join('/run/user', String(userInfo().uid), 'calmos-pam.sock')
}

/** The packaged app's Resources/native; a dev run uses the source folder and its `make mac` output. */
function nativePath(name: string): string {
  if (app.isPackaged) return join(process.resourcesPath, 'native', name)
  const source = join(app.getAppPath(), 'native', 'pam_calmos')
  return name.endsWith('.sh') ? join(source, name) : join(source, 'build', MAC ? 'mac' : 'linux', name)
}

function checkPassword(password: string): Promise<boolean> {
  return new Promise((resolve) => {
    const child = execFile('osascript', ['-l', 'JavaScript', '-e', VERIFY_PASSWORD, userInfo().username], { timeout: 10_000 }, (error, stdout) =>
      resolve(!error && String(stdout).trim() === 'OK'),
    )
    child.stdin?.on('error', () => {})
    child.stdin?.end(password)
  })
}

function wakeDisplay(): Promise<void> {
  return new Promise((resolve) => {
    execFile('caffeinate', ['-u', '-t', '2'], () => {})
    setTimeout(resolve, 400)
  })
}

function unlockKeychain(helper: string, password: Buffer): Promise<boolean> {
  return new Promise((resolve) => {
    const child = execFile(helper, ['unlock'], { timeout: 5000 }, (error) => resolve(!error))
    child.stdin?.on('error', () => {})
    child.stdin?.end(password)
  })
}

/** calmos-keys reads the password on stdin and types it, then Return; it is never on a command line. */
function typeIntoLockScreen(password: string): Promise<boolean> {
  return new Promise((resolve) => {
    const child = spawn(nativePath('calmos-keys'), [], {
      stdio: ['pipe', 'ignore', 'ignore'],
    })
    child.on('error', () => resolve(false))
    child.on('exit', (code) => resolve(code === 0))
    child.stdin?.on('error', () => {})
    child.stdin?.end(password)
  })
}

/** Runs [args] as root behind the system's own administrator prompt: macOS's, or polkit's through pkexec. */
export function asAdmin(args: string[], timeoutMs = 120_000): Promise<UnlockOutcome> {
  if (!MAC) {
    return new Promise((resolve) => {
      execFile('pkexec', ['/bin/sh', ...args], { timeout: timeoutMs }, (error, _stdout, stderr) => {
        if (!error) return resolve({ ok: true, message: '' })
        // 126: the person dismissed the prompt; 127: not allowed.
        const code = (error as { code?: unknown }).code
        if (code === 126 || code === 127) return resolve({ ok: false, message: 'Nothing changed' })
        resolve({ ok: false, message: String(stderr).trim().split('\n').pop()?.slice(0, 200) || 'It did not work' })
      })
    })
  }
  const quoted = args.map((arg) => `quoted form of "${arg.replace(/\\/g, '\\\\').replace(/"/g, '\\"')}"`).join(' & " " & ')
  const script = `do shell script ${quoted} with administrator privileges`
  return new Promise((resolve) => {
    execFile('osascript', ['-e', script], { timeout: timeoutMs }, (error, _stdout, stderr) => {
      if (!error) return resolve({ ok: true, message: '' })
      // -128: the person pressed Cancel in the prompt.
      if (String(stderr).includes('-128')) return resolve({ ok: false, message: 'Nothing changed' })
      resolve({
        ok: false,
        message: String(stderr).trim().split('\n').pop()?.slice(0, 200) || 'It did not work',
      })
    })
  })
}

/** install-mac-auth.sh's own state: version, rights, backups, and the plugin's last prompt. */
const AUTH_STATE = '/Library/Application Support/CalmOS/auth'
const AUTH_PLUGIN = '/Library/Security/SecurityAgentPlugins/CalmOSAuth.bundle'
const AUTH_PREFIX = 'com.vkpdeveloper.calmos'
/** Wrapped by every install, #259's included, and asked by many prompts. */
const AUTH_ALWAYS_WRAPPED = 'system.privilege.admin'
/** How long Settings shows how the last admin prompt went. */
const AUTH_LAST_SHOWN_MS = 30 * 60_000

/** Root-owned and not writable by anyone else, so a file there says what the installer or plugin wrote. */
function rootFile(path: string): boolean {
  try {
    const st = lstatSync(path)
    return st.uid === 0 && (st.mode & 0o022) === 0
  } catch {
    return false
  }
}

function readAuthHealth(wrapped: boolean | null): AuthHealth {
  let version = 0
  try {
    const path = join(AUTH_STATE, 'version')
    if (rootFile(path)) version = Number.parseInt(readFileSync(path, 'utf8'), 10) || 0
  } catch {
    version = 0
  }
  // The installer leaves $STATE/stopped when macOS stopped taking new rules before every right was covered.
  const stopped = rootFile(join(AUTH_STATE, 'stopped'))
  return { plugin: rootFile(AUTH_PLUGIN), key: readPluginKey() !== null, version, wrapped, stopped }
}

/** $STATE/recorded: the rights whose phone rule ends in CalmOSAuth:done (installer 3 and later). */
function readAuthRecorded(): Set<string> {
  try {
    const path = join(AUTH_STATE, 'recorded')
    if (!rootFile(path)) return new Set()
    return new Set(readFileSync(path, 'utf8').slice(0, 65_536).split('\n').filter(Boolean))
  } catch {
    return new Set()
  }
}

function readAuthLast() {
  try {
    const path = join(AUTH_STATE, 'last')
    if (!rootFile(path)) return null
    return parseAuthLast(readFileSync(path, 'utf8').slice(0, 2048))
  } catch {
    return null
  }
}

/** The CalmOSAuth plugin's public key, written by install-mac-auth.sh; its private half is readable by root only. */
const PLUGIN_KEY_DIR = '/etc/calmos'
const PLUGIN_KEY = `${PLUGIN_KEY_DIR}/auth.pub`

/** The plugin's key, only from a root-owned file nobody else can change; null when it is missing or not that. */
function readPluginKey(): string | null {
  try {
    for (const path of [PLUGIN_KEY_DIR, PLUGIN_KEY]) {
      const st = lstatSync(path)
      if (st.uid !== 0 || (st.mode & 0o022) !== 0) return null
      if (path === PLUGIN_KEY && !st.isFile()) return null
    }
    const text = readFileSync(PLUGIN_KEY, 'utf8').trim()
    return p256Point(text) ? text : null
  } catch {
    return null
  }
}
