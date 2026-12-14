import { execFile, spawn, type ChildProcess } from 'node:child_process'
import { createWriteStream, existsSync, mkdtempSync, rmSync, type WriteStream } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { app } from 'electron'
import type { Peer } from '../core/peer'
import type { PhoneMicStatus, UnlockOutcome } from '../shared/bridge'
import {
  leftoverModules,
  MAC_DRIVER,
  MAC_FEED_UID,
  MAC_HAL_DIR,
  MAX_QUEUED_BYTES,
  MIC_DEVICE_NAME,
  micEvent,
  parsePcmStream,
  pipeSourceArgs,
} from '../shared/phonemic'
import type { PhoneLink } from './link'
import { asAdmin } from './unlock'

// The phone's mic as an input device here. The phone asks `mic.start` with a
// live stream of 48 kHz mono 16-bit PCM; CalmOS feeds it into a device any
// app can pick: on a Mac the CalmOS Phone Mic driver (native/calmos_mic,
// installed once by the person from Settings), on Linux a PulseAudio or
// PipeWire pipe source loaded for the length of the call. Windows would need
// a signed audio driver, so it says so instead.

const MAC = process.platform === 'darwin'
const LINUX = process.platform === 'linux'
/** Acks often so the phone sees right away when audio piles up and drops it, not delays it. */
const MIC_ACK_EVERY = 4096

/** Where audio from the phone goes: the platform's device. */
interface MicSink {
  /** Resolves once audio can go in, or rejects with why not. */
  ready: Promise<void>
  write(chunk: Buffer): void
  close(): void
}

interface Session {
  link: PhoneLink
  peer: Peer
  stream: number
  hold: boolean
  sink: MicSink
}

export function phoneMicSupported(): boolean {
  return MAC || LINUX
}

export class PhoneMic {
  private session: Session | null = null

  constructor(private readonly hooks: { changed(): void; notice(title: string, body: string): void }) {}

  get active(): boolean {
    return !!this.session
  }

  /** The phone's name while its mic is on here. */
  get phoneName(): string | null {
    return this.session?.link.phone.name ?? null
  }

  busyWith(peer: Peer): boolean {
    return this.session?.peer === peer
  }

  /** The phone's `mic.start`. Call while handling it, so its stream is taken before its chunks. */
  start(link: PhoneLink, peer: Peer, message: Record<string, unknown>) {
    const id = typeof message.id === 'number' ? message.id : null
    const parsed = parsePcmStream(message)
    if ('error' in parsed) {
      if (id !== null) peer.replyError(id, 'unsupported', parsed.error)
      return
    }
    const missing = setupMissing()
    if (missing) {
      if (id !== null) peer.replyError(id, 'unsupported', missing)
      peer.cancelIncoming(parsed.stream)
      return
    }
    this.stop(true)
    let sink: MicSink
    try {
      sink = MAC ? macSink() : linuxSink()
    } catch (e) {
      if (id !== null) peer.replyError(id, 'failed', String((e as Error).message || e))
      return
    }
    const session: Session = { link, peer, stream: parsed.stream, hold: parsed.hold, sink }
    this.session = session
    let open = false
    const early: Buffer[] = []
    peer.acceptStream(
      parsed.stream,
      {
        data: (chunk) => (open ? sink.write(chunk) : early.length < 50 && early.push(Buffer.from(chunk))),
        end: () => {
          if (this.session === session) this.stop(false)
        },
      },
      { ackEvery: MIC_ACK_EVERY },
    )
    sink.ready.then(
      () => {
        if (this.session !== session) return
        open = true
        for (const chunk of early.splice(0)) sink.write(chunk)
        if (id !== null) peer.reply(id, { device: MIC_DEVICE_NAME })
        this.hooks.notice(`${link.phone.name} is your mic`, `Pick “${MIC_DEVICE_NAME}” as the input in any app`)
        this.hooks.changed()
      },
      (e: unknown) => {
        if (id !== null) peer.replyError(id, 'failed', String((e as Error)?.message || e))
        if (this.session === session) this.stop(false)
      },
    )
    this.hooks.changed()
  }

  /** `mic.stop` and `mic.state` from the phone. */
  onMessage(peer: Peer | null, message: unknown) {
    const event = micEvent(message)
    const session = this.session
    if (!event || !session || session.peer !== peer) return
    if (event.t === 'stop') this.stop(false)
    else {
      session.hold = event.hold
      this.hooks.changed()
    }
  }

  onDisconnected(peer: Peer) {
    if (this.session?.peer === peer) this.stop(false)
  }

  /** Ends the mic here; the phone is told when [tellPhone]. */
  stop(tellPhone: boolean) {
    const session = this.session
    if (!session) return
    this.session = null
    session.sink.close()
    session.peer.cancelIncoming(session.stream)
    if (tellPhone) session.peer.send({ t: 'mic.stop' })
    this.hooks.changed()
  }

  /**
   * The tray's toggle: asks the phone to start or stop. The phone starts at
   * once when CalmOS is in front there, and otherwise shows a tap-to-start notification.
   */
  async ask(link: PhoneLink | null, on: boolean): Promise<{ on: boolean; pending?: boolean; error?: string }> {
    if (!on && this.session) {
      this.stop(true)
      return { on: false }
    }
    const peer = link?.peer
    if (!peer || !link.live.features.includes('mic')) return { on: false, error: 'Turn on “Use the phone as a mic” for this computer on the phone' }
    const missing = on ? setupMissing() : null
    if (missing) return { on: false, error: missing }
    try {
      const reply = (await peer.request('mic.ask', { on }, { timeoutMs: 8000 })) as { on?: boolean; pending?: boolean }
      return { on: reply.on === true, pending: reply.pending === true }
    } catch (e) {
      return { on: false, error: String((e as Error)?.message || e) }
    }
  }

  async status(): Promise<PhoneMicStatus> {
    const base = { active: this.active, phone: this.phoneName, hold: this.session?.hold ?? false, device: MIC_DEVICE_NAME }
    if (MAC) {
      const installed = macInstalled()
      return {
        ...base,
        supported: true,
        ready: installed && existsSync(feedPath()),
        installed,
        canInstall: existsSync(nativePath('install-mac.sh')) && existsSync(nativePath(MAC_DRIVER)),
        checks: [
          { label: 'CalmOS Phone Mic driver', ok: installed, detail: installed ? undefined : 'Not installed yet' },
          { label: 'Feed helper', ok: existsSync(feedPath()) },
        ],
      }
    }
    if (LINUX) {
      const pactl = await has('pactl')
      return {
        ...base,
        supported: true,
        ready: pactl,
        installed: pactl,
        canInstall: false,
        reason: pactl ? undefined : 'Needs pactl (PulseAudio or PipeWire with pipewire-pulse)',
        checks: [{ label: 'pactl (PulseAudio or pipewire-pulse)', ok: pactl }],
      }
    }
    return {
      ...base,
      supported: false,
      ready: false,
      installed: false,
      canInstall: false,
      reason: 'Windows needs a signed audio driver for this, which CalmOS does not have yet',
      checks: [],
    }
  }

  /** Mac: installs the driver behind the administrator prompt, then restarts Core Audio so apps list it. */
  async install(): Promise<UnlockOutcome> {
    if (!MAC) return { ok: false, message: 'Only a Mac needs this' }
    const script = nativePath('install-mac.sh')
    const driver = nativePath(MAC_DRIVER)
    if (!existsSync(script) || !existsSync(driver)) return { ok: false, message: 'This build has no phone mic driver' }
    const outcome = await asAdmin([script, driver])
    this.hooks.changed()
    return outcome
  }

  async uninstall(): Promise<UnlockOutcome> {
    if (!MAC) return { ok: false, message: 'Only a Mac needs this' }
    this.stop(true)
    const outcome = await asAdmin([nativePath('uninstall-mac.sh')])
    this.hooks.changed()
    return outcome
  }

  /** Linux: drops pipe sources a crash left behind, so apps never list a dead CalmOS mic. */
  cleanup() {
    if (!LINUX) return
    execFile('pactl', ['list', 'short', 'modules'], { timeout: 5000 }, (error, stdout) => {
      if (error) return
      for (const index of leftoverModules(String(stdout))) execFile('pactl', ['unload-module', String(index)], () => {})
    })
  }
}

/** Why the mic can't come here yet, or null. */
function setupMissing(): string | null {
  if (MAC) {
    if (!macInstalled()) return 'Set up the phone mic in CalmOS Settings on the Mac first'
    if (!existsSync(feedPath())) return 'This CalmOS build has no phone mic helper'
    return null
  }
  if (LINUX) return null
  return 'This computer can’t use the phone as a mic yet'
}

function macInstalled(): boolean {
  return existsSync(join(MAC_HAL_DIR, MAC_DRIVER))
}

/** The packaged app's Resources/native/calmos_mic; a dev run uses the source folder and its `make mac` output. */
function nativePath(name: string): string {
  if (app.isPackaged) return join(process.resourcesPath, 'native', 'calmos_mic', name)
  const source = join(app.getAppPath(), 'native', 'calmos_mic')
  return name.endsWith('.sh') ? join(source, name) : join(source, 'build', 'mac', name)
}

function feedPath(): string {
  return nativePath('calmos-mic-feed')
}

/**
 * Mac: calmos-mic-feed opens the driver's hidden feed device by its UID and
 * plays what it reads on stdin into it; the driver loops that into the
 * visible CalmOS Phone Mic input. It prints "ready" once the device runs.
 */
function macSink(): MicSink {
  const child: ChildProcess = spawn(feedPath(), [MAC_FEED_UID], { stdio: ['pipe', 'pipe', 'pipe'] })
  let queued = 0
  let closed = false
  let stderr = ''
  child.stderr?.on('data', (d: Buffer) => (stderr = (stderr + d.toString()).slice(-400)))
  child.stdin?.on('error', () => {})
  child.stdin?.on('drain', () => (queued = 0))
  const ready = new Promise<void>((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error('The phone mic driver did not start')), 5000)
    child.stdout?.on('data', (d: Buffer) => {
      if (d.toString().includes('ready')) {
        clearTimeout(timer)
        resolve()
      }
    })
    child.on('error', (e) => {
      clearTimeout(timer)
      reject(e)
    })
    child.on('exit', () => {
      clearTimeout(timer)
      reject(new Error(stderr.trim().split('\n').pop() || 'The phone mic driver stopped'))
    })
  })
  ready.catch(() => {})
  return {
    ready,
    write(chunk) {
      if (closed || !child.stdin || child.stdin.destroyed) return
      // Behind already: this audio would only add delay.
      if (queued > MAX_QUEUED_BYTES) return
      if (!child.stdin.write(chunk)) queued += chunk.length
    },
    close() {
      if (closed) return
      closed = true
      child.stdin?.end()
      setTimeout(() => child.kill(), 1000).unref()
    },
  }
}

/**
 * Linux: a pipe source reading a FIFO, loaded with pactl for the length of
 * the call and unloaded after, so the input is listed only while it works.
 */
function linuxSink(): MicSink {
  const dir = mkdtempSync(join(tmpdir(), 'calmos-mic-'))
  const fifo = join(dir, 'mic')
  let module: number | null = null
  let out: WriteStream | null = null
  let closed = false
  let queued = 0
  const run = (cmd: string, args: string[]) =>
    new Promise<string>((resolve, reject) =>
      execFile(cmd, args, { timeout: 5000 }, (error, stdout, stderr) =>
        error ? reject(new Error(String(stderr).trim() || error.message)) : resolve(String(stdout).trim()),
      ),
    )
  const ready = (async () => {
    await run('mkfifo', ['-m', '600', fifo])
    const index = Number(await run('pactl', pipeSourceArgs(fifo)))
    if (!Number.isInteger(index)) throw new Error('Could not add the CalmOS Phone Mic input')
    module = index
    if (closed) throw new Error('Stopped')
    out = createWriteStream(fifo)
    out.on('error', () => {})
    out.on('drain', () => (queued = 0))
    await new Promise<void>((resolve, reject) => {
      out?.once('open', () => resolve())
      out?.once('error', reject)
    })
  })()
  ready.catch(() => {})
  return {
    ready,
    write(chunk) {
      if (closed || !out) return
      if (queued > MAX_QUEUED_BYTES) return
      if (!out.write(chunk)) queued += chunk.length
    },
    close() {
      if (closed) return
      closed = true
      out?.destroy()
      const done = () => rmSync(dir, { recursive: true, force: true })
      if (module !== null) execFile('pactl', ['unload-module', String(module)], done)
      else done()
    },
  }
}

function has(cmd: string): Promise<boolean> {
  return new Promise((resolve) => execFile('which', [cmd], (error) => resolve(!error)))
}
