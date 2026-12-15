import { execFile, spawn, type ChildProcess } from 'node:child_process'
import { existsSync } from 'node:fs'
import { join } from 'node:path'
import { app, shell, systemPreferences } from 'electron'
import type { Peer } from '../core/peer'
import type { PhoneHeadsetStatus, UnlockOutcome } from '../shared/bridge'
import {
  CallPause,
  HEADSET_CHUNK_BYTES,
  HEADSET_DEVICE_NAME,
  HEADSET_MAX_QUEUED_BYTES,
  headsetEvent,
  headsetStartParams,
  leftoverSinks,
  type MacRecordAccess,
  macRecordProblem,
  phoneAllowsCheck,
  MAC_OUT_DRIVER,
  MAC_OUT_UID,
  MAC_TAP_UID,
  MEDIA_PAUSE,
  MEDIA_PLAY,
  mediaRemoteScript,
  nullSinkArgs,
  parecArgs,
  PULSE_SINK,
  sinkInputs,
  SoundMeter,
} from '../shared/headset'
import { MAC_HAL_DIR } from '../shared/phonemic'
import type { PhoneLink } from './link'
import { macMediaScript } from './remote'
import { asAdmin } from './unlock'

// The phone as this computer's headset: what the computer plays comes out of
// whatever is paired with or plugged into the phone, and the computer's own
// speakers stay quiet. On a Mac the sound goes to the CalmOS Phone driver
// (native/calmos_mic, installed once from Settings), made the default output
// while it runs; calmos-phone-tap records it back from the driver's hidden
// tap. On Linux a PulseAudio or PipeWire null sink takes its place, recorded
// from its monitor with parec. Either way CalmOS streams 48 kHz stereo PCM to
// the phone, which plays it as media.
//
// When a call rings or starts on the phone, it says so (headset.call) and
// whatever was playing here pauses; when the call ends it plays again, only
// if it was playing before and CalmOS paused it.

const MAC = process.platform === 'darwin'
const LINUX = process.platform === 'linux'

/** Where the computer's sound comes from: the tap helper on a Mac, parec on Linux. */
interface SoundSource {
  /** Resolves once sound can come out, or rejects with why not. */
  ready: Promise<void>
  onData(listener: (chunk: Buffer) => void): void
  onEnd(listener: (why: string) => void): void
  close(): void
}

interface Session {
  link: PhoneLink
  peer: Peer
  stream: number
  source: SoundSource
  calls: CallPause
  meter: SoundMeter
  /** How the last pause for a call went, so the resume goes the same way. */
  pausedBy: PausedBy
}

export function phoneHeadsetSupported(): boolean {
  return MAC || LINUX
}

export class PhoneHeadset {
  private session: Session | null = null
  private starting: Promise<{ on: boolean; error?: string }> | null = null

  constructor(private readonly hooks: { changed(): void; notice(title: string, body: string): void }) {}

  get active(): boolean {
    return !!this.session
  }

  get phoneName(): string | null {
    return this.session?.link.phone.name ?? null
  }

  get calling(): boolean {
    return this.session?.calls.calling ?? false
  }

  busyWith(peer: Peer): boolean {
    return this.session?.peer === peer
  }

  /** Whether [link]'s phone can play this computer's sound now: it lists `headset`, and the driver or pactl is here. */
  canStart(link: PhoneLink | null): boolean {
    return !!link?.peer && link.live.features.includes('headset') && !setupMissing()
  }

  /**
   * Starts sending this computer's sound to [link]'s phone. [interactive]
   * is false for the start on connect, which opens no System Settings pane.
   */
  start(link: PhoneLink | null, interactive = true): Promise<{ on: boolean; error?: string }> {
    if (this.starting) return this.starting
    this.starting = this.begin(link, interactive).finally(() => (this.starting = null))
    return this.starting
  }

  private async begin(link: PhoneLink | null, interactive: boolean): Promise<{ on: boolean; error?: string }> {
    const peer = link?.peer
    if (!link || !peer) return { on: false, error: 'The phone is not connected' }
    if (this.session?.peer === peer) return { on: true }
    if (!link.live.features.includes('headset')) return { on: false, error: 'Turn on “Play the computer’s sound” for this computer on the phone' }
    const missing = setupMissing()
    if (missing) return { on: false, error: missing }
    if (MAC) {
      const problem = await macRecordAccess(interactive)
      if (problem) return { on: false, error: problem }
    }
    this.stop(true)
    let source: SoundSource
    try {
      source = MAC ? macSource() : linuxSource()
      await source.ready
    } catch (e) {
      return { on: false, error: String((e as Error)?.message || e) }
    }
    if (link.peer !== peer) {
      source.close()
      return { on: false, error: 'The phone is not connected' }
    }
    const stream = peer.allocStream()
    try {
      await peer.request('headset.start', headsetStartParams(stream), { timeoutMs: 8000 })
    } catch (e) {
      source.close()
      return { on: false, error: String((e as Error)?.message || e) }
    }
    const session: Session = { link, peer, stream, source, calls: new CallPause(), meter: new SoundMeter(), pausedBy: null }
    this.session = session
    let pending: Buffer = Buffer.alloc(0)
    source.onData((data) => {
      if (this.session !== session) return
      pending = pending.length ? Buffer.concat([pending, data]) : data
      while (pending.length >= HEADSET_CHUNK_BYTES) {
        const chunk = pending.subarray(0, HEADSET_CHUNK_BYTES)
        pending = pending.subarray(HEADSET_CHUNK_BYTES)
        session.meter.heard(chunk, Date.now())
        // On a call the phone plays none of it, so none of it goes.
        if (session.calls.calling) continue
        // Behind already: this audio would only add delay.
        if (peer.channel.pendingBytes > HEADSET_MAX_QUEUED_BYTES) continue
        peer.sendRawChunk(stream, Buffer.from(chunk))
      }
    })
    source.onEnd((why) => {
      if (this.session !== session) return
      this.stop(true)
      this.hooks.notice('Phone headset stopped', why)
    })
    this.hooks.notice(`This computer’s sound plays on ${link.phone.name}`, `“${HEADSET_DEVICE_NAME}” is the output while it does`)
    this.hooks.changed()
    return { on: true }
  }

  /** `headset.stop` and `headset.call` from the phone. */
  onMessage(peer: Peer | null, message: unknown) {
    const event = headsetEvent(message)
    const session = this.session
    if (!event || !session || session.peer !== peer) return
    if (event.t === 'stop') {
      this.stop(false)
      if (event.reason) this.hooks.notice('Phone headset stopped', event.reason)
      return
    }
    const act = session.calls.onCall(event.active, session.meter.playing(Date.now()))
    if (act === 'pause') void mediaPause(session.meter).then((by) => (session.pausedBy = by))
    if (act === 'resume') void mediaResume(session.meter, session.pausedBy)
    this.hooks.changed()
  }

  /** `headset.ask` {on} from the phone: its tile or its notification. */
  async ask(link: PhoneLink | null, peer: Peer, message: Record<string, unknown>) {
    const id = typeof message.id === 'number' ? message.id : null
    if (message.on === false) {
      if (this.session?.peer === peer) this.stop(true)
      if (id !== null) peer.reply(id, { on: false })
      return
    }
    const outcome = await this.start(link)
    if (id === null) return
    if (outcome.on) peer.reply(id, { on: true })
    else peer.replyError(id, 'unsupported', outcome.error ?? 'This computer can’t play on the phone now')
  }

  onDisconnected(peer: Peer) {
    if (this.session?.peer === peer) this.stop(false)
  }

  /** Stops the sound going to the phone; the Mac goes back to its own output. The phone is told when [tellPhone]. */
  stop(tellPhone: boolean) {
    const session = this.session
    if (!session) return
    this.session = null
    session.calls.reset()
    session.source.close()
    session.peer.cancelOutgoing(session.stream)
    if (tellPhone) session.peer.send({ t: 'headset.stop' })
    this.hooks.changed()
  }

  /** The tray and Settings: on or off for the phone in use. */
  async toggle(link: PhoneLink | null, on: boolean): Promise<{ on: boolean; error?: string }> {
    if (!on) {
      this.stop(true)
      return { on: false }
    }
    return this.start(link)
  }

  /** [link]: the phone in use, whose own switch for this computer is shown when it is connected. */
  async status(auto: boolean, link: PhoneLink | null = null): Promise<PhoneHeadsetStatus> {
    const base = { active: this.active, phone: this.phoneName, calling: this.calling, device: HEADSET_DEVICE_NAME, auto }
    const shown = this.session?.link ?? (link?.peer ? link : null)
    const allowed = phoneAllowsCheck(shown ? { name: shown.phone.name, headset: shown.live.features.includes('headset') } : null)
    const onPhone = allowed ? [allowed] : []
    if (MAC) {
      const installed = macInstalled()
      const access = macAccess()
      const problem = macRecordProblem(access)
      return {
        ...base,
        supported: true,
        // A refusal still leaves Start on: pressing it opens the Microphone pane, the one way back from here.
        ready: installed && existsSync(tapPath()) && access !== 'restricted',
        installed,
        canInstall: existsSync(nativePath('install-mac.sh')) && existsSync(nativePath(MAC_OUT_DRIVER)),
        checks: [
          { label: 'CalmOS Phone driver', ok: installed, detail: installed ? undefined : 'Not installed yet' },
          { label: 'Sound helper', ok: existsSync(tapPath()) },
          {
            label: 'Permission to record the Mac’s sound (Microphone)',
            ok: access === 'granted',
            detail: problem ?? (access === 'granted' ? undefined : 'macOS asks the first time the sound goes to the phone'),
          },
          ...onPhone,
        ],
      }
    }
    if (LINUX) {
      const [pactl, parec] = await Promise.all([has('pactl'), has('parec')])
      return {
        ...base,
        supported: true,
        ready: pactl && parec,
        installed: pactl && parec,
        canInstall: false,
        reason: pactl && parec ? undefined : 'Needs pactl and parec (PulseAudio or PipeWire with pipewire-pulse)',
        checks: [
          { label: 'pactl (PulseAudio or pipewire-pulse)', ok: pactl },
          { label: 'parec', ok: parec },
          ...onPhone,
        ],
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

  /** Mac: installs the CalmOS Phone driver behind the administrator prompt. */
  async install(): Promise<UnlockOutcome> {
    if (!MAC) return { ok: false, message: 'Only a Mac needs this' }
    const script = nativePath('install-mac.sh')
    const driver = nativePath(MAC_OUT_DRIVER)
    if (!existsSync(script) || !existsSync(driver)) return { ok: false, message: 'This build has no phone headset driver' }
    const outcome = await asAdmin([script, driver])
    this.hooks.changed()
    return outcome
  }

  async uninstall(): Promise<UnlockOutcome> {
    if (!MAC) return { ok: false, message: 'Only a Mac needs this' }
    this.stop(true)
    const outcome = await asAdmin([nativePath('uninstall-mac.sh'), MAC_OUT_DRIVER])
    this.hooks.changed()
    return outcome
  }

  /**
   * At launch: a crash may have left the Mac playing into CalmOS Phone with
   * nothing to hear it, or a Linux sink behind. Puts the sound back.
   */
  cleanup() {
    if (MAC && macInstalled() && existsSync(tapPath())) execFile(tapPath(), ['--restore', MAC_OUT_UID], { timeout: 5000 }, () => {})
    if (LINUX) {
      execFile('pactl', ['list', 'short', 'modules'], { timeout: 5000 }, (error, stdout) => {
        if (error) return
        for (const index of leftoverSinks(String(stdout))) execFile('pactl', ['unload-module', String(index)], () => {})
      })
    }
  }
}

/** The Mac's Microphone setting for CalmOS, which covers the CalmOS Phone tap. */
function macAccess(): MacRecordAccess {
  try {
    return systemPreferences.getMediaAccessStatus('microphone') as MacRecordAccess
  } catch {
    return 'unknown'
  }
}

/**
 * Mac: makes sure macOS lets CalmOS, and the tap helper it starts, record.
 * Asks the first time (needs NSMicrophoneUsageDescription, in
 * electron-builder.yml); once refused and [openPane], opens the Microphone
 * pane so the person can switch CalmOS on there. Null when the sound can go.
 */
async function macRecordAccess(openPane: boolean): Promise<string | null> {
  let access = macAccess()
  if (access === 'not-determined') access = (await systemPreferences.askForMediaAccess('microphone').catch(() => false)) ? 'granted' : 'denied'
  const problem = macRecordProblem(access)
  if (problem && access === 'denied' && openPane) void shell.openExternal('x-apple.systempreferences:com.apple.preference.security?Privacy_Microphone').catch(() => {})
  return problem
}

/** Why the sound can't go to the phone yet, or null. */
function setupMissing(): string | null {
  if (MAC) {
    if (!macInstalled()) return 'Set up the phone headset in CalmOS Settings on the Mac first'
    if (!existsSync(tapPath())) return 'This CalmOS build has no phone headset helper'
    return null
  }
  if (LINUX) return null
  return 'This computer can’t play on the phone yet'
}

function macInstalled(): boolean {
  return existsSync(join(MAC_HAL_DIR, MAC_OUT_DRIVER))
}

/** The packaged app's Resources/native/calmos_mic; a dev run uses the source folder and its `make mac` output. */
function nativePath(name: string): string {
  if (app.isPackaged) return join(process.resourcesPath, 'native', 'calmos_mic', name)
  const source = join(app.getAppPath(), 'native', 'calmos_mic')
  return name.endsWith('.sh') ? join(source, name) : join(source, 'build', 'mac', name)
}

function tapPath(): string {
  return nativePath('calmos-phone-tap')
}

/** A child that writes PCM on stdout, with "ready" on stderr (the Mac tap) or right away (parec). */
function childSource(child: ChildProcess, readyOn: 'stderr' | 'spawn', cleanup: () => void = () => {}): SoundSource {
  let stderr = ''
  let closed = false
  const ends: ((why: string) => void)[] = []
  const ready = new Promise<void>((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error('The phone headset sound did not start')), 5000)
    if (readyOn === 'spawn') {
      child.once('spawn', () => {
        clearTimeout(timer)
        resolve()
      })
    }
    child.stderr?.on('data', (d: Buffer) => {
      stderr = (stderr + d.toString()).slice(-400)
      if (readyOn === 'stderr' && stderr.includes('ready')) {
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
      const why = stderr.replace('ready', '').trim().split('\n').pop() || 'The phone headset sound stopped'
      reject(new Error(why))
      if (!closed) for (const end of ends) end(why)
      cleanup()
    })
  })
  ready.catch(() => {})
  child.stdin?.on('error', () => {})
  return {
    ready,
    onData: (listener) => child.stdout?.on('data', listener),
    onEnd: (listener) => ends.push(listener),
    close() {
      if (closed) return
      closed = true
      // The tap puts the Mac's output back when its stdin closes; a kill is only for one that hangs.
      child.stdin?.end()
      child.kill('SIGTERM')
      setTimeout(() => child.kill('SIGKILL'), 2000).unref()
    },
  }
}

/** Mac: calmos-phone-tap records the driver's hidden tap and makes CalmOS Phone the output while it runs. */
function macSource(): SoundSource {
  const child = spawn(tapPath(), [MAC_TAP_UID, '--switch', MAC_OUT_UID], { stdio: ['pipe', 'pipe', 'pipe'] })
  return childSource(child, 'stderr')
}

/**
 * Linux: a null sink named CalmOS Phone, made the default and given every
 * stream playing now, recorded from its monitor; all put back on close.
 */
function linuxSource(): SoundSource {
  let module: number | null = null
  let before: string | null = null
  let child: ChildProcess | null = null
  let closed = false
  const dataListeners: ((chunk: Buffer) => void)[] = []
  const endListeners: ((why: string) => void)[] = []
  const run = (args: string[]) =>
    new Promise<string>((resolve, reject) =>
      execFile('pactl', args, { timeout: 5000 }, (error, stdout, stderr) =>
        error ? reject(new Error(String(stderr).trim() || error.message)) : resolve(String(stdout).trim()),
      ),
    )
  const moveAll = async (sink: string) => {
    const inputs = sinkInputs(await run(['list', 'short', 'sink-inputs']).catch(() => ''))
    await Promise.all(inputs.map((input) => run(['move-sink-input', String(input), sink]).catch(() => '')))
  }
  const putBack = async () => {
    if (before) {
      await run(['set-default-sink', before]).catch(() => '')
      await moveAll(before)
    }
    if (module !== null) await run(['unload-module', String(module)]).catch(() => '')
  }
  const ready = (async () => {
    before = (await run(['get-default-sink']).catch(() => '')) || null
    if (before === PULSE_SINK) before = null
    const index = Number(await run(nullSinkArgs()))
    if (!Number.isInteger(index)) throw new Error('Could not add the CalmOS Phone output')
    module = index
    if (closed) throw new Error('Stopped')
    const recorder = spawn('parec', parecArgs(), { stdio: ['ignore', 'pipe', 'pipe'] })
    child = recorder
    const source = childSource(recorder, 'spawn')
    source.onData((chunk) => dataListeners.forEach((l) => l(chunk)))
    source.onEnd((why) => endListeners.forEach((l) => l(why)))
    await source.ready
    await run(['set-default-sink', PULSE_SINK])
    await moveAll(PULSE_SINK)
  })()
  ready.catch(() => {
    child?.kill()
    void putBack()
  })
  return {
    ready,
    onData: (listener) => dataListeners.push(listener),
    onEnd: (listener) => endListeners.push(listener),
    close() {
      if (closed) return
      closed = true
      child?.kill()
      void putBack()
    },
  }
}

function osascript(script: string): Promise<boolean> {
  return new Promise((resolve) => execFile('osascript', ['-l', 'JavaScript', '-e', script], { timeout: 5000 }, (error) => resolve(!error)))
}

function playerctl(args: string[]): Promise<boolean> {
  return new Promise((resolve) => execFile('playerctl', args, { timeout: 5000 }, (error) => resolve(!error)))
}

const wait = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms))

type PausedBy = 'remote' | 'key' | 'playerctl' | null

/**
 * Pauses what is playing for a call. Mac: MediaRemote's Pause, the Now
 * Playing control; if sound still comes a moment later, the play/pause key
 * once (it needs CalmOS allowed under Accessibility). Linux: every MPRIS player.
 */
async function mediaPause(meter: SoundMeter): Promise<PausedBy> {
  if (LINUX) return (await playerctl(['--all-players', 'pause'])) ? 'playerctl' : null
  if (!MAC) return null
  await osascript(mediaRemoteScript(MEDIA_PAUSE))
  await wait(1700)
  if (!meter.playing(Date.now())) return 'remote'
  return (await osascript(macMediaScript(16))) ? 'key' : null
}

/** Plays again after the call what [mediaPause] paused, the way it paused it; the key too if nothing plays by then. */
async function mediaResume(meter: SoundMeter, by: PausedBy): Promise<void> {
  if (by === 'playerctl') await playerctl(['play'])
  if (!MAC || (by !== 'remote' && by !== 'key')) return
  if (by === 'key') {
    await osascript(macMediaScript(16))
    return
  }
  await osascript(mediaRemoteScript(MEDIA_PLAY))
  await wait(1700)
  if (!meter.playing(Date.now())) await osascript(macMediaScript(16))
}

function has(cmd: string): Promise<boolean> {
  return new Promise((resolve) => execFile('which', [cmd], (error) => resolve(!error)))
}
