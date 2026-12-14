// Passwords and SSH keys approved on the phone (or Touch ID), on any Mac:
// off until set up in Settings > Phone as a remote. The rules live in
// secretscore.ts; see docs/companion-protocol-unlock.md.
//
// Secrets: `calmos secret` and git-credential-calmos (native/calmos-cli) ask
// over a Unix socket. Each secret is sealed here under its own key K. With
// the phone as approver, only the phone keeps K and hands it back after a
// fingerprint, signed so this Mac knows it was that phone. With Touch ID,
// K stays here inside safeStorage and Touch ID gates each use. Either keeps
// both, and asks the phone when it is connected, Touch ID otherwise.
//
// SSH: an SSH agent on its own socket offers the phone's P-256 key, which
// never leaves the phone; each sign-in is signed there after a fingerprint.
//
// This does not answer macOS's own Keychain or administrator prompts: those
// take only the password or Touch ID. sudo is pam_calmos (main/unlock.ts).
import { app, safeStorage, systemPreferences } from 'electron'
import { randomBytes } from 'node:crypto'
import { chmodSync, mkdirSync, unlinkSync } from 'node:fs'
import { createServer, type Server, type Socket } from 'node:net'
import { homedir, userInfo } from 'node:os'
import { join } from 'node:path'
import type { PhoneLink } from './link'
import { readJson, writeJson } from './store'
import type { SecretsStatus, Settings, UnlockOutcome } from '../shared/bridge'
import { isP256Key, openPassword, sealPassword, verifySignature } from './unlockcore'
import {
  agentFailure,
  agentIdentities,
  agentSignature,
  AGENT,
  chooseApprover,
  MAX_LINE,
  newSecretId,
  parseSecretLine,
  parseSignRequest,
  SECRET_ASK_MS,
  secretPayload,
  splitAgentMessages,
  sshKeyBlob,
  sshPublicLine,
  userauthUser,
  whyNoApprover,
  type SecretApprover,
  type SecretOp,
} from './secretscore'

const MAC = process.platform === 'darwin'

interface SecretEntry {
  /** The phone's id for this secret's key; never the name. */
  id: string
  /** The value sealed under K, encrypted again by safeStorage, base64. */
  sealed: string
  /** K itself, under safeStorage, when Touch ID may open it (approver touchid or either). */
  macK?: string
  /** The phone given K, when it may open it (approver phone or either). */
  phoneId?: string
}

interface SecretsFile {
  /** The phone that approves secrets, and its fingerprint-bound key (base64 SPKI). */
  phoneId?: string
  approveKey?: string
  /** The phone whose SSH key the agent offers, and that key. */
  sshPhoneId?: string
  sshKey?: string
  items?: Record<string, SecretEntry>
}

type Reply = Record<string, unknown>

export class PhoneSecrets {
  private file: SecretsFile = {}
  private secretsServer: Server | null = null
  private sshServer: Server | null = null

  constructor(
    private readonly settings: () => Settings,
    private readonly links: () => Iterable<PhoneLink>,
    private readonly hooks: {
      /** This computer's fingerprint, which the phone signs into each answer. */
      fingerprint(): string
      save(patch: Partial<Settings>): void
      changed(): void
    },
  ) {}

  get supported(): boolean {
    return MAC || process.platform === 'linux'
  }

  get touchIdSupported(): boolean {
    return MAC && safeStorage.isEncryptionAvailable() && systemPreferences.canPromptTouchID()
  }

  start() {
    this.file = readJson<SecretsFile>('secrets.json', {})
    if (!this.supported) return
    this.sync()
    app.on('will-quit', () => this.stop())
  }

  stop() {
    this.secretsServer = closeServer(this.secretsServer, secretsSocketPath())
    this.sshServer = closeServer(this.sshServer, sshSocketPath())
  }

  /** Opens each socket while its switch is on, and closes it when off. */
  sync() {
    const settings = this.settings()
    const secretsOn = this.supported && !!settings?.secretsWithPhone
    const sshOn = this.supported && !!settings?.sshWithPhone && !!this.file.sshKey
    if (secretsOn && !this.secretsServer) this.secretsServer = openServer(secretsSocketPath(), (s) => this.onSecrets(s))
    if (!secretsOn) this.secretsServer = closeServer(this.secretsServer, secretsSocketPath())
    if (sshOn && !this.sshServer) this.sshServer = openServer(sshSocketPath(), (s) => this.onAgent(s))
    if (!sshOn) this.sshServer = closeServer(this.sshServer, sshSocketPath())
  }

  status(): SecretsStatus {
    const settings = this.settings()
    const phone = this.phoneLink(this.file.phoneId) ?? this.phoneLink(this.file.sshPhoneId)
    return {
      supported: this.supported,
      touchIdSupported: this.touchIdSupported,
      secretsOn: !!settings?.secretsWithPhone,
      approver: settings?.secretApprover ?? 'phone',
      count: Object.keys(this.file.items ?? {}).length,
      sshOn: !!settings?.sshWithPhone && !!this.file.sshKey,
      sshPublicKey: this.file.sshKey
        ? (sshPublicLine(this.file.sshKey, `calmos-${phone?.phone.name ?? 'phone'}`.replace(/\s+/g, '-')) ?? undefined)
        : undefined,
      phoneName: phone?.phone.name,
      phoneOffersSecrets: !!this.offering('secrets'),
      phoneOffersSsh: !!this.offering('ssh'),
      secretsSocket: secretsSocketPath(),
      sshSocket: sshSocketPath(),
      cliPath: cliPath(),
    }
  }

  // ---- setting up --------------------------------------------------------

  /** Turns secrets on with [approver]; the phone's key is fetched when the phone takes part. */
  async secretsOn(approver: unknown): Promise<UnlockOutcome> {
    if (!this.supported) return { ok: false, message: 'Not on this computer' }
    if (typeof approver !== 'string' || !['phone', 'touchid', 'either'].includes(approver)) return { ok: false, message: 'Pick who approves' }
    const mode = approver as SecretApprover
    if (mode !== 'phone' && !this.touchIdSupported) return { ok: false, message: 'This Mac has no Touch ID' }
    if (mode !== 'touchid') {
      const link = this.offering('secrets')
      if (!link?.peer) return { ok: false, message: 'Turn on Passwords and SSH keys for this computer on your phone first' }
      try {
        const reply = await link.peer.request('secret.key', {}, { timeoutMs: 15_000 })
        if (!isP256Key(reply.key)) return { ok: false, message: 'The phone sent a key this Mac cannot use' }
        if (this.file.phoneId && this.file.phoneId !== link.phone.id) await this.dropAll()
        this.file.phoneId = link.phone.id
        this.file.approveKey = reply.key
      } catch {
        return { ok: false, message: 'The phone did not answer. Try again with it unlocked.' }
      }
    }
    const older = Object.keys(this.file.items ?? {}).length > 0 && this.settings()?.secretApprover !== mode
    this.save()
    this.hooks.save({ secretsWithPhone: true, secretApprover: mode })
    this.sync()
    const who = mode === 'phone' ? 'your phone' : mode === 'touchid' ? 'Touch ID' : 'your phone or Touch ID'
    return { ok: true, message: `Saved passwords now open with ${who}${older ? '. Save older ones again to use them this way.' : ''}` }
  }

  /** Turns secrets off and forgets every one of them, here and on the phone. */
  async secretsOff(): Promise<void> {
    await this.dropAll()
    this.file.phoneId = undefined
    this.file.approveKey = undefined
    this.save()
    this.hooks.save({ secretsWithPhone: false })
    this.sync()
  }

  async sshSetup(): Promise<UnlockOutcome> {
    if (!this.supported) return { ok: false, message: 'Not on this computer' }
    const link = this.offering('ssh')
    if (!link?.peer) return { ok: false, message: 'Turn on Passwords and SSH keys for this computer on your phone first' }
    try {
      const reply = await link.peer.request('ssh.key', {}, { timeoutMs: 15_000 })
      if (!isP256Key(reply.key) || !sshKeyBlob(reply.key)) return { ok: false, message: 'The phone sent a key this Mac cannot use' }
      this.file.sshPhoneId = link.phone.id
      this.file.sshKey = reply.key
    } catch {
      return { ok: false, message: 'The phone did not answer. Try again with it unlocked.' }
    }
    this.save()
    this.hooks.save({ sshWithPhone: true })
    this.sync()
    return { ok: true, message: 'Your phone’s SSH key is ready. Add its public key where you sign in.' }
  }

  sshOff() {
    this.file.sshPhoneId = undefined
    this.file.sshKey = undefined
    this.save()
    this.hooks.save({ sshWithPhone: false })
    this.sync()
  }

  // ---- secrets -----------------------------------------------------------

  private async set(name: string, value: string): Promise<Reply> {
    const mode = this.settings()?.secretApprover ?? 'phone'
    if (!safeStorage.isEncryptionAvailable()) return { ok: false, error: 'no keyring' }
    const { k, sealed } = sealPassword(value)
    const entry: SecretEntry = { id: newSecretId(), sealed: safeStorage.encryptString(sealed).toString('base64') }
    try {
      if (mode !== 'touchid') {
        const link = this.phoneLink(this.file.phoneId)
        if (!link?.peer || !link.live.features.includes('secrets')) {
          if (mode === 'phone') return { ok: false, error: 'phone not connected' }
        } else {
          await link.peer.request('secret.seal', { id: entry.id, k: k.toString('base64') }, { timeoutMs: 15_000 })
          entry.phoneId = link.phone.id
        }
      }
      if (mode !== 'phone') entry.macK = safeStorage.encryptString(k.toString('base64')).toString('base64')
      if (!entry.phoneId && !entry.macK) return { ok: false, error: 'nothing can open it' }
    } catch {
      return { ok: false, error: 'the phone did not keep it' }
    } finally {
      k.fill(0)
    }
    const items = (this.file.items ??= {})
    const old = items[name]
    items[name] = entry
    this.save()
    if (old) this.forgetOnPhone(old)
    this.hooks.changed()
    return { ok: true }
  }

  private async get(name: string, who: string): Promise<Reply> {
    const entry = this.file.items?.[name]
    if (!entry) return { ok: false, error: 'not found' }
    const mode = this.settings()?.secretApprover ?? 'phone'
    const link = entry.phoneId ? this.phoneLink(entry.phoneId) : undefined
    const phoneReady = !!link?.peer && link.live.features.includes('secrets') && !!this.file.approveKey
    const approver = chooseApprover(mode, phoneReady, !!entry.macK && this.touchIdSupported)
    if (!approver) return { ok: false, error: whyNoApprover(mode) }
    let k: Buffer | null = null
    try {
      if (approver === 'phone') {
        const nonce = randomBytes(32).toString('base64')
        const reply = await link!.peer!.request('secret.ask', { id: entry.id, label: name, who, nonce }, { timeoutMs: SECRET_ASK_MS })
        if (!verifySignature(this.file.approveKey!, secretPayload(nonce, this.hooks.fingerprint(), entry.id), reply.sig)) {
          return { ok: false, error: 'bad signature' }
        }
        k = Buffer.from(String(reply.k), 'base64')
      } else {
        const reason = who ? `${who} wants ${name}` : `use ${name}`
        await systemPreferences.promptTouchID(reason.slice(0, 200))
        k = Buffer.from(safeStorage.decryptString(Buffer.from(entry.macK!, 'base64')), 'base64')
      }
      const value = openPassword(k, safeStorage.decryptString(Buffer.from(entry.sealed, 'base64')))
      return value === null ? { ok: false, error: 'it did not open' } : { ok: true, value }
    } catch {
      return { ok: false, error: 'not approved' }
    } finally {
      k?.fill(0)
    }
  }

  private rm(name: string): Reply {
    const entry = this.file.items?.[name]
    if (!entry) return { ok: true }
    delete this.file.items![name]
    this.save()
    this.forgetOnPhone(entry)
    this.hooks.changed()
    return { ok: true }
  }

  private async dropAll() {
    for (const entry of Object.values(this.file.items ?? {})) this.forgetOnPhone(entry)
    this.file.items = {}
  }

  private forgetOnPhone(entry: SecretEntry) {
    const link = this.phoneLink(entry.phoneId)
    if (link?.peer) void link.peer.request('secret.forget', { id: entry.id }, { timeoutMs: 5000 }).catch(() => {})
  }

  private onSecrets(socket: Socket) {
    let buffer = ''
    let answered = false
    const answer = (reply: Reply) => {
      if (answered) return
      answered = true
      socket.end(JSON.stringify(reply) + '\n')
    }
    socket.setEncoding('utf8')
    socket.setTimeout(SECRET_ASK_MS + 5000, () => socket.destroy())
    socket.on('error', () => {})
    socket.on('data', (text: string) => {
      if (answered) return
      buffer += text
      if (buffer.length > MAX_LINE) return answer({ ok: false, error: 'too long' })
      const at = buffer.indexOf('\n')
      if (at < 0) return
      const op = parseSecretLine(buffer.slice(0, at))
      buffer = ''
      if (!op) return answer({ ok: false, error: 'bad request' })
      void this.run(op).then(answer, () => answer({ ok: false, error: 'failed' }))
    })
  }

  private async run(op: SecretOp): Promise<Reply> {
    if (!this.settings()?.secretsWithPhone) return { ok: false, error: 'off' }
    switch (op.op) {
      case 'ls':
        return { ok: true, names: Object.keys(this.file.items ?? {}).sort() }
      case 'get':
        return this.get(op.name, op.who)
      case 'set':
        return this.set(op.name, op.value)
      case 'rm':
        return this.rm(op.name)
    }
  }

  // ---- SSH agent -----------------------------------------------------------

  private onAgent(socket: Socket) {
    let buffer: Buffer = Buffer.alloc(0)
    let busy = false
    const queue: Buffer[] = []
    const next = () => {
      if (busy) return
      const message = queue.shift()
      if (!message) return
      busy = true
      void this.agent(message)
        .catch(() => agentFailure())
        .then((reply) => {
          if (!socket.destroyed) socket.write(reply)
          busy = false
          next()
        })
    }
    socket.on('error', () => {})
    socket.on('data', (data: Buffer) => {
      buffer = Buffer.concat([buffer, data])
      const split = splitAgentMessages(buffer)
      if (!split) return socket.destroy()
      buffer = split.rest
      queue.push(...split.messages)
      next()
    })
  }

  private async agent(message: Buffer): Promise<Buffer> {
    const key = this.file.sshKey
    const blob = key ? sshKeyBlob(key) : null
    if (message[0] === AGENT.REQUEST_IDENTITIES) {
      const link = this.phoneLink(this.file.sshPhoneId)
      // Offers the key only while the phone can sign, so ssh moves on to other keys straight away otherwise.
      const ready = !!link?.peer && link.live.features.includes('ssh')
      return agentIdentities(ready ? blob : null, `CalmOS: ${link?.phone.name ?? 'phone'}`)
    }
    const ask = parseSignRequest(message)
    if (!ask || !blob || !key || !ask.blob.equals(blob)) return agentFailure()
    const link = this.phoneLink(this.file.sshPhoneId)
    if (!link?.peer || !link.live.features.includes('ssh')) return agentFailure()
    const reply = await link.peer.request('ssh.sign', { data: ask.data.toString('base64'), user: userauthUser(ask.data) }, { timeoutMs: SECRET_ASK_MS })
    if (!verifySignature(key, ask.data, reply.sig)) return agentFailure()
    return agentSignature(Buffer.from(String(reply.sig), 'base64')) ?? agentFailure()
  }

  // ---- helpers -----------------------------------------------------------

  private save() {
    writeJson('secrets.json', this.file)
  }

  private phoneLink(id: string | undefined): PhoneLink | undefined {
    if (!id) return undefined
    return [...this.links()].find((l) => l.phone.id === id)
  }

  private offering(feature: 'secrets' | 'ssh'): PhoneLink | undefined {
    return [...this.links()].find((l) => l.peer && l.live.features.includes(feature))
  }
}

function socketDir(): string {
  if (MAC) return join(homedir(), 'Library', 'Application Support', 'CalmOS')
  return join('/run/user', String(userInfo().uid))
}

/** Where `calmos secret` and git-credential-calmos dial. */
export function secretsSocketPath(): string {
  return join(socketDir(), 'calmos-secret.sock')
}

/** SSH_AUTH_SOCK, or IdentityAgent in ~/.ssh/config. */
export function sshSocketPath(): string {
  return join(socketDir(), 'calmos-ssh.sock')
}

/** The calmos command: inside the packaged app's Resources/native, or the source folder in a dev run. */
export function cliPath(): string {
  if (app.isPackaged) return join(process.resourcesPath, 'native', 'calmos')
  return join(app.getAppPath(), 'native', 'calmos-cli', 'calmos')
}

/** Only this user can connect: the socket is 600 inside a 700 folder. */
function openServer(path: string, onSocket: (socket: Socket) => void): Server {
  mkdirSync(join(path, '..'), { recursive: true, mode: 0o700 })
  try {
    unlinkSync(path)
  } catch {
    // None left from before.
  }
  const server = createServer(onSocket)
  server.on('error', () => server.close())
  server.listen(path, () => {
    try {
      chmodSync(path, 0o600)
    } catch {
      server.close()
    }
  })
  return server
}

function closeServer(server: Server | null, path: string): null {
  if (!server) return null
  server.close()
  try {
    unlinkSync(path)
  } catch {
    // Already gone.
  }
  return null
}
