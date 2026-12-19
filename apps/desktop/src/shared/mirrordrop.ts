// Drag and drop on the phone screen window: files dropped on it go to the
// phone through the usual file sending (file.offer), and the handle beside
// Options drags the picture out as a PNG. The screen itself never drags out.
// Pure, so the window and the tests share it.

import type { Rect } from './mirrorframe'

/** What the window knows of the phone a drop would go to. */
export interface DropPhone {
  name?: string
  connected: boolean
  /** The phone lists `files`: it takes file.offer from this computer. It drops it when its access switch is off. */
  files: boolean
}

/** What a drag of files over the window would do: send, or a short reason it can't. */
export type DropVerdict = { ok: true; title: string } | { ok: false; title: string; line: string }

/** Whether a drag carries files from the computer, rather than text or a link. */
export const carriesFiles = (types: readonly string[] | null | undefined): boolean => !!types && types.includes('Files')

export function dropVerdict(phone: DropPhone | null): DropVerdict {
  const name = phone?.name?.trim() || 'the phone'
  if (!phone?.connected) return { ok: false, title: 'Phone is not connected', line: 'Connect it to send files.' }
  if (!phone.files) return { ok: false, title: 'Sending files is off', line: 'Turn on Send files and links for this computer in Settings > Computers on the phone.' }
  return { ok: true, title: `Drop to send to ${name}` }
}

/** An app dropped on the window and installed on the phone (Dev Mode), as it went. */
export interface DropApp {
  /** The APK's file name. */
  name: string
  /** stopped: the person pressed Stop while the phone was installing it; it may still go in. */
  state: 'installed' | 'person' | 'failed' | 'stopped'
  /** The app's name on the phone, when it said. */
  label?: string
  /** Its version, "1.4.2 (142)", when installed. */
  version?: string
  /**
   * For person or failed: what is needed or what went wrong, in plain words (see [installWhy], [personWhy]). For
   * installed: what is still left to do ([NOT_ADOPTED]).
   */
  why?: string
}

/** How a send of dropped files went. */
export interface DropResult {
  /** Plain files copied to Downloads/CalmOS, and those that did not go (an APK that never went counts here too). */
  sent: number
  failed: number
  /** Folders and anything else that is not a plain file: never sent. */
  skipped: number
  /** Set when nothing could go at all. */
  reason?: string
  /** Stopped with Cancel before every file went. */
  cancelled?: boolean
  /** The phone went away partway; what was left did not go. */
  lost?: boolean
  /** APKs installed, or tried, on a phone with Dev Mode, one at a time. */
  apps?: DropApp[]
  /** One plain line for the done banner: an APK was copied as a file, and how to have it installed next time. */
  hint?: string
}

/** The phone needs Dev Mode for a dropped APK to be installed; until then it is copied like any file. */
export const DEV_MODE_HINT = 'Turn on Dev Mode in Labs on the phone to install apps by dropping them.'
/** As [DEV_MODE_HINT], when the phone doesn't let this computer use AI agents (Dev Mode goes with them). */
export const DEV_AGENTS_HINT = 'Turn on Dev Mode in Labs on the phone, and AI agents for this computer in Settings > Computers, to install apps by dropping them.'
/** The phone has Dev Mode but its CalmOS is from before installs by dropping. */
export const DEV_UPDATE_HINT = 'Update CalmOS on the phone to install apps by dropping them.'

/** Installed over the cable, but the phone didn't add it to its test apps (Dev Mode went off meanwhile, say). */
export const NOT_ADOPTED = 'it isn\'t a test app yet; add it under Labs > Dev Mode > Test apps on the phone'

/**
 * The phone's answer when Android doesn't let CalmOS install apps: the phone dropped the APK, so allowing installs
 * isn't enough on its own; it has to be dropped again.
 */
export const needsRedrop = (message: string | undefined): boolean => /Install unknown apps|doesn't let CalmOS install/i.test(message ?? '')

/** Why a dropped APK didn't go in when Android doesn't let CalmOS install apps yet ([needsRedrop]). */
export const REDROP_WHY = 'allow installs from CalmOS on the phone (Install unknown apps), then drop it again'

/** Whether a file's name says it is an Android app. */
export const apkName = (name: string): boolean => /\.apk$/i.test(name.trim())

/** An APK's name without ".apk", as the card calls the app before the phone names it. */
export const appStem = (name: string): string => name.trim().replace(/\.apk$/i, '') || name

/** Android's install failures, by code, in plain words; the codes come from adb, the phone's lane and its installer. */
const INSTALL_FAILURES: [RegExp, string][] = [
  [/UPDATE_INCOMPATIBLE|signatures do not match|signatures don't match/i, 'signed with a different key than the build on the phone'],
  [/OLDER_SDK|requires newer sdk/i, 'needs a newer Android'],
  [/NO_MATCHING_ABIS/i, "no build for this phone's processor"],
  [/VERSION_DOWNGRADE|downgrade/i, 'older than the build on the phone'],
  [/INSUFFICIENT_STORAGE|not enough space|no space/i, 'the phone is out of space'],
  [/INSTALL_PARSE_FAILED|INVALID_APK|isn't an app Android can read/i, "not an app Android can read"],
]

/** Why an install failed, in plain words: Android's code mapped, else its own words cut short. */
export function installWhy(message: string | undefined): string {
  const text = (message ?? '').replace(/\s+/g, ' ').trim()
  for (const [code, words] of INSTALL_FAILURES) if (code.test(text)) return words
  const plain = text.replace(/^.*?Failure \[/i, '').replace(/\]\s*$/, '').trim()
  if (!plain) return 'Android gave no reason'
  return plain.length > 160 ? `${plain.slice(0, 157)}...` : plain
}

/** What an install waits on the person for, in plain words, from the phone's message. */
export function personWhy(message: string | undefined): string {
  const text = message ?? ''
  if (/Install unknown apps|doesn't let CalmOS install/i.test(text)) return 'allow installs from CalmOS'
  if (/Install screen/i.test(text)) return "answer Android's question on the Install screen"
  return 'finish the install there'
}

/** The note for one app once it is over. [many]: the drop has more than one app, so a wait names its app. */
export function appLine(a: DropApp, many = false): string {
  const name = a.label?.trim() || appStem(a.name)
  if (a.state === 'installed') return `Installed ${name}${a.version ? ` ${a.version}` : ''}${a.why ? `, but ${a.why}` : ''}`
  if (a.state === 'person') return `Waiting for you on the phone${many ? ` to install ${name}` : ''}: ${a.why || personWhy('')}`
  if (a.state === 'stopped') return many ? `Stopped waiting for ${name}. The phone may still finish installing it` : 'Stopped waiting. The phone may still finish installing'
  return `Couldn't install ${name}: ${a.why || installWhy('')}`
}

/** Lines joined as sentences, with no doubled stop. */
const sentences = (lines: string[]): string => lines.reduce((all, line) => (all ? `${all}${/[.!?]$/.test(all) ? '' : '.'} ${line}` : line), '')

const files = (n: number) => (n === 1 ? '1 file' : `${n} files`)

/** The line shown once a send is over. */
export function dropResultLine(result: DropResult, phoneName?: string): string {
  if (result.reason) return result.reason
  const apps = result.apps ?? []
  if (!apps.length) return copiedLine(result, phoneName)
  const lines = apps.map((a) => appLine(a, apps.length > 1))
  if (result.sent + result.failed > 0 || result.skipped) lines.push(copiedLine(result, phoneName))
  return sentences(lines)
}

/** The line for the plain files of a drop. */
function copiedLine(result: DropResult, phoneName?: string): string {
  const name = phoneName?.trim() || 'the phone'
  const total = result.sent + result.failed
  if (result.cancelled) return result.sent === 0 ? 'Stopped. Nothing was copied.' : `Stopped. Copied ${result.sent} of ${total} files to ${name}`
  if (result.lost) return result.sent === 0 ? 'The phone went away. Nothing was copied.' : `The phone went away. Copied ${result.sent} of ${total} files to ${name}`
  if (total === 0) return result.skipped ? 'Folders cannot be sent, only files.' : 'Nothing to send.'
  let line = result.failed === 0 ? `Sent ${files(result.sent)} to ${name}` : result.sent === 0 ? `${total === 1 ? 'The file' : 'The files'} could not be sent` : `Sent ${result.sent} of ${total} files to ${name}`
  if (result.skipped) line += result.skipped === 1 ? '. A folder was left out.' : `. ${result.skipped} folders were left out.`
  return line
}

const percent = (share: number) => `${Math.round(Math.max(0, Math.min(1, share)) * 100)}%`

/** A drop on its way, as the computer sees it: the file going now and the bytes of the whole drop. */
export interface DropProgress {
  /** The file going now. */
  name: string
  /** Its place in the drop, from 1. */
  index: number
  /** Plain files in the drop; folders and repeats are not counted. */
  count: number
  /** Bytes of the whole drop copied so far, and in all. */
  done: number
  size: number
  /** The file going now is an app the phone installs (Dev Mode). */
  install?: boolean
  /** It is all on the phone, which is installing it now. */
  installing?: boolean
}

/** How far along the whole drop is, 0 to 1. */
export const dropShare = (p: DropProgress): number => (p.size > 0 ? Math.max(0, Math.min(1, p.done / p.size)) : 1)

/** The card's first line: the file going now, and its place when there are more. */
export function sendingNote(p: DropProgress): string {
  const what = p.install ? `Installing ${appStem(p.name)}…` : `Copying ${p.name}`
  return p.count === 1 ? what : `${what} (${p.index} of ${p.count})`
}

/** Bytes as a person reads them: "820 KB", "12.4 MB", "1.2 GB". */
export function sizeText(bytes: number): string {
  const b = Math.max(0, bytes)
  if (b >= 1024 ** 3) return `${(b / 1024 ** 3).toFixed(1)} GB`
  if (b >= 1024 ** 2) return `${(b / 1024 ** 2).toFixed(1)} MB`
  return `${Math.round(b / 1024)} KB`
}

/** The line under the bar: "45%, 12.4 MB of 27.6 MB". */
export const sentLine = (p: DropProgress): string =>
  p.installing ? 'Installing on the phone' : `${percent(dropShare(p))}, ${sizeText(Math.min(p.done, p.size))} of ${sizeText(p.size)}`

/**
 * The banner on this computer once a drop is over, or null when there is
 * nothing to say there: nothing went, or it was stopped by hand.
 */
export function doneNotice(result: DropResult, phoneName?: string): { title: string; body: string } | null {
  if (result.reason || result.cancelled) return null
  const name = phoneName?.trim() || 'the phone'
  const apps = result.apps ?? []
  const total = result.sent + result.failed
  const what = result.failed === 0 ? (result.sent === 1 ? 'The file is' : `All ${result.sent} files are`) : 'They are'
  const copied = result.sent > 0 ? `${what} in Downloads/CalmOS on the phone.` : ''
  if (!apps.length) {
    if (result.sent === 0) return null
    const title = result.failed === 0 ? `Copied to ${name}` : `Copied ${result.sent} of ${total} files to ${name}`
    return { title, body: sentences([copied, ...(result.hint ? [result.hint] : [])]) }
  }
  const installed = apps.filter((a) => a.state === 'installed').length
  const appName = (a: DropApp) => a.label?.trim() || appStem(a.name)
  const upper = (text: string) => text.charAt(0).toUpperCase() + text.slice(1)
  let title: string
  const body: string[] = []
  if (apps.length === 1) {
    const [a] = apps
    if (a.state === 'installed') {
      title = `Installed ${appName(a)}${a.version ? ` ${a.version}` : ''}`
      body.push(a.why ? `It's on ${name}, but ${a.why}.` : `It's on ${name} as a test app.`)
    } else if (a.state === 'person') {
      title = `Waiting for you on ${name}`
      body.push(`${upper(a.why || personWhy(''))} on the phone to install ${appName(a)}.`)
    } else if (a.state === 'stopped') {
      title = `Stopped waiting for ${appName(a)}`
      body.push('The phone may still finish installing it.')
    } else {
      title = `Couldn't install ${appName(a)}`
      body.push(`${upper(a.why || installWhy(''))}.`)
    }
  } else {
    title = installed === apps.length ? `Installed ${apps.length} apps on ${name}` : `Installed ${installed} of ${apps.length} apps on ${name}`
    for (const a of apps) {
      if (a.state === 'installed') {
        if (a.why) body.push(`${appName(a)}: installed, but ${a.why}.`)
        continue
      }
      const what = a.state === 'person' ? `waiting for you to ${a.why || personWhy('')}` : a.state === 'stopped' ? 'stopped waiting; the phone may still finish installing it' : a.why || installWhy('')
      body.push(`${appName(a)}: ${what}.`)
    }
  }
  if (copied) body.push(copied)
  return { title, body: sentences(body) }
}

/** The drag handle beside the Options chip, on the title's side of it, [gap] px apart. */
export function dragHandleRect(options: Rect, mac: boolean, gap = 6): Rect {
  const x = mac ? options.x - options.width - gap : options.x + options.width + gap
  return { x, y: options.y, width: options.width, height: options.height }
}

/** The title, narrowed on both sides so it stays centred and clear of the handle. */
export function titleBeside(title: Rect, handle: Rect, gap = 6): Rect {
  const by = handle.width + gap
  return { ...title, x: title.x + by, width: Math.max(0, title.width - 2 * by) }
}

/** How far the pointer moves with the button down before a drag starts, in px. */
export const DRAG_SLOP = 4

export const draggedFar = (from: { x: number; y: number }, to: { x: number; y: number }): boolean =>
  Math.hypot(to.x - from.x, to.y - from.y) >= DRAG_SLOP

/**
 * Whether a drop is the window's own screenshot coming back: a drag out that
 * is let go over the window again. [draggingOut] is set while one may be on.
 */
export const ownShotDrop = (names: readonly string[], draggingOut: boolean): boolean =>
  draggingOut && names.length === 1 && /^Phone screen .*\.png$/i.test(names[0])
