// One APK onto one phone with Dev Mode (Settings > Labs on the phone): over the USB cable when the phone is on it,
// else streamed to the phone, which installs it itself. dev_install and an APK dropped on the phone screen window
// both use it. No Electron, so the tools and the window's drop share it.

import { execFile } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import { basename } from 'node:path'
import type { PhonePort } from './phone'

export const CALMOS = 'com.vkpdeveloper.ftw'
/** How long one dev.result waits on the phone, and the install as a whole. */
export const RESULT_WAIT_MS = 20_000
export const INSTALL_MS = 5 * 60_000
/**
 * The phone takes a dev.install and dev.adopt the person started from this computer, with no agent session behind
 * them (an APK dropped on the phone screen window). Listed with `dev` by phones that know it.
 */
export const DEV_DROP = 'devDrop'

export type CableRun = (bin: string, args: string[], timeoutMs: number) => Promise<{ ok: boolean; stdout: string; stderr: string }>

/** adb over the cable, with no shell between. */
export const runAdb: CableRun = (bin, args, timeoutMs) =>
  new Promise((done) => {
    execFile(bin, args, { timeout: timeoutMs, maxBuffer: 16 * 1024 * 1024, windowsHide: true }, (error, stdout, stderr) =>
      done({ ok: !error, stdout: String(stdout ?? ''), stderr: String(stderr ?? '') || (error ? error.message : '') }),
    )
  })

export const lastLine = (text: string) => text.trim().split('\n').filter(Boolean).at(-1)?.trim().slice(0, 300) ?? ''

export interface InstallOptions {
  /** The name the phone keeps for who installed it: the agent's, or "CalmOS" for the person. */
  agent: string
  /** Grant the app's runtime permissions as it goes in. */
  grant?: boolean
  /** The person started it on this computer: the phone takes it with no agent session (needs [DEV_DROP]). */
  person?: boolean
  adb?: CableRun
  now?: () => number
  /** One dev.result for [token]; dev_install's goes through its turn, so a failure is the tool's error. */
  result(token: string): Promise<Record<string, unknown>>
  /** dev.adopt after a cable install: the phone names what went in and adds it to its test apps. */
  adopt(since: number): Promise<Record<string, unknown>>
  /** Bytes of the APK on the wire so far, while it streams to the phone. */
  onSent?(sent: number): void
  /** The APK is on the phone (or adb is at it), and the install itself is under way. */
  onInstalling?(): void
  /** The stream the APK goes on, so a Stop can cancel it. */
  onStream?(stream: number): void
  /**
   * The person stopped (an APK dropped on the window): waiting for adb or the phone's answer ends at once, as
   * { kind: 'stopped' }; the install itself may still finish. dev_install passes none and always waits.
   */
  stopped?(): boolean
}

/** How an install went, before anyone words it. */
export type InstallOutcome =
  /** adb said Success, and the phone adopted the app. */
  | { kind: 'cable'; adopted: Record<string, unknown> }
  /** adb couldn't install it; [text] is all it said. */
  | { kind: 'cableFailed'; text: string }
  /** This computer's CalmOS can't stream files to the phone. */
  | { kind: 'cantSend' }
  /** The phone didn't take the APK, or the stream was stopped. */
  | { kind: 'unsent' }
  /** The phone's final dev.result: installed, failed or person. */
  | { kind: 'phone'; reply: Record<string, unknown> }
  /** The phone took it but never said it went in. */
  | { kind: 'timeout' }
  /** [InstallOptions.stopped] held while adb or the phone was at it; it may still go in. */
  | { kind: 'stopped' }

const s = (v: unknown) => (typeof v === 'string' ? v : typeof v === 'number' ? String(v) : '')
const ENDED = new Set(['installed', 'failed', 'person'])

/** How often a wait looks at [InstallOptions.stopped]. */
export const STOP_POLL_MS = 200
const STOPPED = Symbol('stopped')

/**
 * [work], or [STOPPED] as soon as [stopped] holds. Work that loses goes on by itself, and what it comes to is
 * dropped. With no [stopped], just [work].
 */
async function unlessStopped<T>(work: Promise<T>, stopped?: () => boolean): Promise<T | typeof STOPPED> {
  if (!stopped) return work
  work.catch(() => {})
  if (stopped()) return STOPPED
  let timer: ReturnType<typeof setInterval> | undefined
  const stop = new Promise<typeof STOPPED>((resolve) => {
    timer = setInterval(() => {
      if (stopped()) resolve(STOPPED)
    }, STOP_POLL_MS)
  })
  try {
    return await Promise.race([work, stop])
  } finally {
    clearInterval(timer)
  }
}

/** [path] (of [size] bytes) onto [phone]: over its cable when there is one, else the phone's dev.install stream and dev.result. */
export async function installOn(phone: PhonePort, path: string, size: number, o: InstallOptions): Promise<InstallOutcome> {
  const now = o.now ?? Date.now
  const began = now()
  const cable = phone.cable?.() ?? null
  if (cable) {
    o.onInstalling?.()
    const args = ['-s', cable.serial, 'install', '-r', '-t', ...(o.grant ? ['-g'] : []), '-i', CALMOS, path]
    const out = await unlessStopped((o.adb ?? runAdb)(cable.bin, args, INSTALL_MS), o.stopped)
    if (out === STOPPED) return { kind: 'stopped' }
    const text = `${out.stdout}\n${out.stderr}`
    if (!out.ok || !/\bSuccess\b/.test(text)) return { kind: 'cableFailed', text }
    const adopted = await unlessStopped(o.adopt(began - 5_000), o.stopped)
    if (adopted === STOPPED) return { kind: 'stopped' }
    return { kind: 'cable', adopted }
  }
  if (!phone.sendFile) return { kind: 'cantSend' }
  const token = randomBytes(8).toString('hex')
  const fields = { name: basename(path), size, agent: o.agent, token, grant: o.grant === true, ...(o.person ? { person: true } : {}) }
  const sent = await phone.sendFile('dev.install', fields, path, { onProgress: o.onSent, onStream: o.onStream })
  if (!sent) return { kind: 'unsent' }
  o.onInstalling?.()
  while (now() - began < INSTALL_MS) {
    const reply = await unlessStopped(o.result(token), o.stopped)
    if (reply === STOPPED) return { kind: 'stopped' }
    if (ENDED.has(s(reply.state))) return { kind: 'phone', reply }
  }
  return { kind: 'timeout' }
}
