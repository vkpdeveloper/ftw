import { open, stat } from 'node:fs/promises'
import { basename, isAbsolute } from 'node:path'
import type { Peer } from '../core/peer'
import {
  apkName,
  DEV_AGENTS_HINT,
  DEV_MODE_HINT,
  DEV_UPDATE_HINT,
  installWhy,
  NOT_ADOPTED,
  needsRedrop,
  personWhy,
  REDROP_WHY,
  type DropApp,
  type DropProgress,
  type DropResult,
} from '../shared/mirrordrop'
import type { Feature } from '../shared/protocol'
import { PROGRESS_MS, type SendStop, type Transfers } from './files'
import { type CableRun, DEV_DROP, installOn, lastLine, RESULT_WAIT_MS } from './mcp/devinstall'
import type { PhonePort } from './mcp/phone'
import { MAX_APK } from './mcp/tools'

// Files dropped on the phone screen window, sent to the phone (see shared/mirrordrop.ts). An APK goes to a phone
// with Dev Mode as an app to install, as dev_install does, and becomes a test app there.

/** The name the phone keeps for who installed an app dropped by the person. */
export const DROP_AGENT = 'CalmOS'

/** The most files one drop sends. */
export const MAX_DROP = 100

/**
 * One drop on its way. It knows the whole drop up front (how many plain files
 * and their bytes), which file goes now and its row in the transfers list, so
 * the window can show true totals; and Stop cancels the file going now on the
 * wire (the phone deletes its half file) and sends no more.
 */
export class DropRun implements SendStop {
  stopped = false
  private stream: number | null = null
  private count = 0
  private size = 0
  private index = 0
  private name = ''
  /** Bytes of the files already over, sent or not. */
  private before = 0
  private job: string | null = null
  /** The file going now is an app to install: its size, the bytes streamed so far, and whether the phone has it all. */
  private app: { size: number; sent: number; installing: boolean } | null = null
  private shownAt = 0

  constructor(
    private readonly peer: Peer,
    private readonly onChange: () => void = () => {},
  ) {}

  /** The plain files of the drop, before any goes. */
  plan(files: readonly { size: number }[]) {
    this.count = files.length
    this.size = files.reduce((sum, f) => sum + f.size, 0)
  }

  /** File [index] (from 1) of the drop starts; [app] when it is an APK of [app].size bytes the phone installs. */
  next(index: number, name: string, app?: { size: number }) {
    this.index = index
    this.name = name
    this.job = null
    this.app = app ? { size: app.size, sent: 0, installing: false } : null
    this.onChange()
  }

  /** An app's stream, so Stop can cancel it. */
  streaming(stream: number) {
    this.stream = stream
  }

  /** Bytes of the app going now on the wire; the windows hear at most ten times a second. */
  sent(bytes: number) {
    if (!this.app) return
    this.app.sent = bytes
    const now = Date.now()
    if (now - this.shownAt < PROGRESS_MS && bytes < this.app.size) return
    this.shownAt = now
    this.onChange()
  }

  /** The app is all on the phone (or adb is at it), which installs it now. */
  installing() {
    if (!this.app) return
    this.app.installing = true
    this.onChange()
  }

  /** The file going now is over, sent or not. */
  over(size: number) {
    this.before += size
  }

  started(stream: number, job: string) {
    this.stream = stream
    this.job = job
  }

  ended(stream: number) {
    if (this.stream === stream) this.stream = null
  }

  cancel() {
    if (this.stopped) return
    this.stopped = true
    if (this.stream !== null) this.peer.cancelOutgoing(this.stream)
  }

  /** Where the drop is, with the bytes of the file going now from its row in [rows]. Null before the first file. */
  progress(rows: readonly { id: string; done: number; size: number }[]): DropProgress | null {
    if (this.index === 0) return null
    if (this.app) {
      const { size, sent, installing } = this.app
      const now = installing ? size : Math.min(sent, size)
      return { name: this.name, index: this.index, count: this.count, done: this.before + now, size: this.size, install: true, ...(installing ? { installing: true } : {}) }
    }
    const row = this.job ? rows.find((r) => r.id === this.job) : undefined
    const now = row ? Math.min(row.done, row.size) : 0
    return { name: this.name, index: this.index, count: this.count, done: this.before + now, size: this.size }
  }
}

/** The phone as the install code sees it, for APKs dropped on a phone with Dev Mode. */
export interface DropInstall {
  phone: PhonePort
  adb?: CableRun
  /**
   * The phone's features now, looked at again before each APK: Dev Mode turned off partway through a drop stops
   * the APKs after that from going in (over the cable, nothing on the phone would stop them).
   */
  features?: () => readonly string[] | undefined
}

/** Whether the file at [path] is an Android app: named .apk, and a zip inside. */
export async function isApk(path: string): Promise<boolean> {
  if (!apkName(basename(path))) return false
  const file = await open(path, 'r').catch(() => null)
  if (!file) return false
  try {
    const head = Buffer.alloc(4)
    const { bytesRead } = await file.read(head, 0, 4, 0)
    return bytesRead === 4 && head[0] === 0x50 && head[1] === 0x4b && head[2] === 0x03 && head[3] === 0x04
  } catch {
    return false
  } finally {
    await file.close().catch(() => {})
  }
}

/**
 * Whether an APK dropped now is installed, and if not, the line that says how it could be: the phone lists `dev`
 * (Dev Mode on, full build, AI agents on for this computer) and [DEV_DROP] (it takes installs the person started).
 */
export function apkMode(features: readonly string[] | undefined, install: DropInstall | undefined): { install: true } | { install: false; hint: string } {
  const has = (f: string) => !!features?.includes(f)
  if (has('dev') && has(DEV_DROP) && install) return { install: true }
  if (has('dev')) return { install: false, hint: DEV_UPDATE_HINT }
  return { install: false, hint: has('agent') ? DEV_MODE_HINT : DEV_AGENTS_HINT }
}

/** dev.adopt's stand-in answer when the phone refused it, so a cable install isn't reported as a test app. */
const ADOPT_FAILED = 'adoptFailed'

const s = (v: unknown) => (typeof v === 'string' ? v : typeof v === 'number' ? String(v) : '')
const versionWords = (name: unknown, code: unknown): string => {
  const v = s(name).trim()
  const c = s(code).trim()
  return [v, c ? `(${c})` : ''].filter(Boolean).join(' ')
}

/**
 * One dropped APK onto the phone, as dev_install does it (over the cable, else the phone's own install), marked as
 * the person's. Null when it never got to the phone because of Stop or the phone going away.
 */
async function installDropped(peer: Peer, install: DropInstall, path: string, size: number, run?: DropRun): Promise<DropApp | null> {
  const name = basename(path)
  const { phone } = install
  if (size > MAX_APK) return { name, state: 'failed', why: "it's bigger than the phone takes" }
  let stream = -1
  try {
    const outcome = await installOn(phone, path, size, {
      agent: DROP_AGENT,
      person: true,
      adb: install.adb,
      result: (token) => phone.request('dev.result', { token, waitMs: RESULT_WAIT_MS }, RESULT_WAIT_MS + 10_000),
      // adb already put it in; a phone that can't name it or take it as a test app still has it, under the file's name here.
      adopt: (since) => phone.request('dev.adopt', { since, agent: DROP_AGENT, person: true }, 20_000).catch(() => ({ [ADOPT_FAILED]: true })),
      onStream: (id) => {
        stream = id
        run?.streaming(id)
      },
      onSent: (sent) => run?.sent(sent),
      onInstalling: () => run?.installing(),
      // Stop ends the wait; the phone (or adb) may still finish the install, which is left alone.
      stopped: run ? () => run.stopped : undefined,
    })
    switch (outcome.kind) {
      case 'cable': {
        const { adopted } = outcome
        if (adopted[ADOPT_FAILED] === true) return { name, state: 'installed', why: NOT_ADOPTED }
        return { name, state: 'installed', label: s(adopted.label) || s(adopted.pkg) || undefined, version: versionWords(adopted.versionName, adopted.versionCode) || undefined }
      }
      case 'cableFailed':
        return { name, state: 'failed', why: installWhy(lastLine(outcome.text)) }
      case 'cantSend':
        return { name, state: 'failed', why: "this computer's CalmOS can't send apps; update it" }
      case 'unsent':
        if (run?.stopped || peer.closed) return null
        return { name, state: 'failed', why: 'the phone didn\'t take it; check that Dev Mode is on in Labs' }
      case 'timeout':
        return { name, state: 'failed', why: "the phone didn't say it was installed; look at the phone" }
      case 'stopped':
        return { name, state: 'stopped' }
      case 'phone': {
        const { reply } = outcome
        const state = s(reply.state)
        const label = s(reply.label) || s(reply.pkg) || undefined
        if (state === 'installed') return { name, state: 'installed', label, version: versionWords(reply.versionName, reply.versionCode) || undefined }
        // Android doesn't let CalmOS install apps: the phone let the APK go, so it has to be dropped again once allowed.
        if (state === 'person' && needsRedrop(s(reply.message))) return { name, state: 'failed', label, why: REDROP_WHY }
        // Cancelled on Android's Install screen: nothing is left to wait for.
        if (state === 'person' && !/cancel/i.test(s(reply.message))) return { name, state: 'person', label, why: personWhy(s(reply.message)) }
        if (state === 'person') return { name, state: 'failed', label, why: 'it was cancelled on the phone' }
        return { name, state: 'failed', label, why: installWhy(s(reply.message)) }
      }
    }
    return null
  } catch (error) {
    if (peer.closed) return null
    const message = error instanceof Error && error.message ? error.message : ''
    return { name, state: 'failed', why: installWhy(message || 'the phone stopped answering') }
  } finally {
    run?.ended(stream)
  }
}

/**
 * Files dropped on the phone screen window, sent one after another with the
 * same file.offer as Send files, so they show in the transfers list too.
 * Only plain files go; folders are counted as skipped. The phone must list
 * `files`, which it leaves out when its access switch for this computer is off.
 * APKs, when the phone has Dev Mode for this computer ([apkMode]), are installed
 * instead, one at a time with the rest; otherwise they are copied, and the
 * result's hint says how to have them installed.
 */
export async function sendDropped(
  peer: Peer | null | undefined,
  features: readonly Feature[] | undefined,
  paths: unknown,
  transfers: Transfers,
  run?: DropRun,
  install?: DropInstall,
): Promise<DropResult> {
  if (!peer) return { sent: 0, failed: 0, skipped: 0, reason: 'The phone is not connected.' }
  if (!features?.includes('files')) return { sent: 0, failed: 0, skipped: 0, reason: 'Sending files is off for this computer on the phone.' }
  const list = Array.isArray(paths) ? [...new Set(paths.filter((p): p is string => typeof p === 'string' && isAbsolute(p)))].slice(0, MAX_DROP) : []
  const result: DropResult = { sent: 0, failed: 0, skipped: 0 }
  const files: { path: string; size: number; apk: boolean }[] = []
  for (const path of list) {
    const info = await stat(path).catch(() => null)
    if (info?.isFile()) files.push({ path, size: info.size, apk: await isApk(path) })
    else result.skipped++
  }
  const mode = apkMode(features, install)
  const apps: DropApp[] = []
  run?.plan(files)
  for (const [i, file] of files.entries()) {
    if (run?.stopped || peer.closed) {
      result.failed++
      continue
    }
    // Dev Mode may have gone off since the drop started: each APK looks at the phone's features again.
    const now = file.apk && install?.features ? apkMode(install.features(), install) : mode
    if (file.apk && now.install && install) {
      run?.next(i + 1, basename(file.path), { size: file.size })
      const app = await installDropped(peer, install, file.path, file.size, run)
      run?.over(file.size)
      if (app) apps.push(app)
      else result.failed++
      continue
    }
    run?.next(i + 1, basename(file.path))
    const ok = await transfers.send(peer, file.path, run).catch(() => false)
    run?.over(file.size)
    if (ok) result.sent++
    else result.failed++
    if (ok && file.apk && !now.install) result.hint = now.hint
  }
  if (apps.length) result.apps = apps
  if (run?.stopped && (result.failed > 0 || apps.some((a) => a.state === 'stopped'))) result.cancelled = true
  else if (peer.closed && result.failed > 0) result.lost = true
  return result
}
