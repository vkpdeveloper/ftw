// "Send to phone" from the computer's own menus: Send to on Windows, file
// manager menus on Linux, Open With and the Dock icon on macOS (Info.plist,
// see electron-builder.yml), and the browser extension's right-click menu.
// Everything waits a little for a phone, then says when none came.
import { app, shell } from 'electron'
import { chmodSync, mkdirSync, rmSync, statSync, writeFileSync } from 'node:fs'
import { homedir } from 'node:os'
import { basename, dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import type { Peer } from '../core/peer'
import type { Transfers } from './files'
import { Outbox, SEND_FLAG, isWebLink, kdeServiceMenu, nautilusScript, nemoAction, sendArgs, type Outgoing } from './sendtoPure'

export interface SendToDeps {
  /** A connected phone, one that takes files when [files] is set; null when there is none. */
  phone(files: boolean): { name: string; peer: Peer } | null
  transfers: Transfers
  notice(title: string, body: string): void
  used(feature: 'send_files' | 'send_text'): void
}

let deps: SendToDeps | null = null
/** Things that came before the app was ready. */
const early: Outgoing[] = []
const earlyNotices: [string, string][] = []
let openedBeforeReady = false
let sending: Promise<unknown> = Promise.resolve()

const outbox = new Outbox({
  send: (items) => (deps ? sendNow(deps, items) : items),
  giveUp: (items) => {
    if (!deps) return
    const files = items.some((item) => item.kind === 'file')
    if (files && deps.phone(false)) deps.notice('Your phone cannot take files', 'Update CalmOS on your phone, then try again.')
    else deps.notice('Phone is not connected', 'Nothing was sent. Open CalmOS on your phone and try again.')
  },
})

function queue(items: Outgoing[]) {
  if (deps) outbox.add(items)
  else early.push(...items)
}

/** The command a menu runs, without the flag: a dev run needs the app's folder too. */
function command(exe: string): string[] {
  return process.defaultApp ? [exe, app.getAppPath()] : [exe]
}

/** Paths from the command line or Finder: files go in the queue, folders and missing paths get a notice. */
function queuePaths(paths: string[], cwd: string) {
  const files: Outgoing[] = []
  let folders = 0
  let missing = 0
  for (const raw of paths) {
    try {
      const path = raw.startsWith('file://') ? fileURLToPath(raw) : resolve(cwd, raw)
      const stat = statSync(path)
      if (stat.isDirectory()) folders++
      else if (stat.isFile()) files.push({ kind: 'file', path })
      else missing++
    } catch {
      missing++
    }
  }
  const say = (title: string, body: string) => (deps ? deps.notice(title, body) : earlyNotices.push([title, body]))
  if (folders) say("Folders can't be sent yet", files.length ? 'The files were sent without them.' : 'Choose the files inside instead.')
  if (missing) say(missing === 1 ? 'A file was not found' : `${missing} files were not found`, 'It may have moved or be on a drive CalmOS cannot read.')
  queue(files)
}

/**
 * Handles a command line from a menu. True when it was one (so the caller
 * leaves the window alone), false for an ordinary launch.
 */
export function queueSendArgs(argv: readonly string[], cwd: string): boolean {
  const paths = sendArgs(argv, process.defaultApp ? [app.getAppPath()] : [])
  if (!paths) return false
  queuePaths(paths, cwd)
  return true
}

/** Files dropped on the menu bar icon. */
export function queueSendPaths(paths: string[]) {
  queuePaths(paths, '/')
}

/** From the browser extension. */
export function queueSendText(kind: 'link' | 'text', value: string) {
  queue([{ kind: kind === 'link' && isWebLink(value) ? 'link' : 'text', value: kind === 'link' ? value.trim() : value }])
}

/**
 * Must run before app ready: macOS sends files from Open With and the Dock
 * icon as open-file, the ones that launched CalmOS before ready.
 */
export function listenForOpenFile() {
  if (process.platform !== 'darwin') return
  app.on('open-file', (event, path) => {
    event.preventDefault()
    if (!app.isReady()) openedBeforeReady = true
    queuePaths([path], '/')
  })
}

/** True when CalmOS was started only to send something, so it opens no window. */
export function launchedToSend(): boolean {
  return openedBeforeReady || sendArgs(process.argv) !== null
}

/** Wires the queue up once the app is ready; what came early is tried now. */
export function startSendTo(wiring: SendToDeps) {
  deps = wiring
  for (const [title, body] of earlyNotices.splice(0)) wiring.notice(title, body)
  outbox.add(early.splice(0))
}

/** A phone connected or changed what it offers. */
export function phoneReady() {
  outbox.flush()
}

function sendNow(d: SendToDeps, items: Outgoing[]): Outgoing[] {
  const left: Outgoing[] = []
  const files = items.filter((item): item is Extract<Outgoing, { kind: 'file' }> => item.kind === 'file')
  const filePhone = files.length ? d.phone(true) : null
  if (files.length && !filePhone) left.push(...files)
  if (filePhone) {
    d.used('send_files')
    const paths = files.map((f) => f.path)
    sending = sending.then(() => sendFiles(d, filePhone, paths))
  }
  for (const item of items) {
    if (item.kind === 'file') continue
    const phone = d.phone(false)
    if (!phone) {
      left.push(item)
      continue
    }
    d.used('send_text')
    if (item.kind === 'link') {
      phone.peer.send({ t: 'link.open', url: item.value })
      d.notice(`Link sent to ${phone.name}`, item.value.length > 80 ? `${item.value.slice(0, 79)}…` : item.value)
    } else {
      phone.peer.send({ t: 'clip.set', text: item.value })
      d.notice(`Copied on ${phone.name}`, 'Paste it on your phone.')
    }
  }
  return left
}

async function sendFiles(d: SendToDeps, phone: { name: string; peer: Peer }, paths: string[]) {
  let sent = 0
  for (const path of paths) {
    await d.transfers.send(phone.peer, path).catch(() => {})
    const row = d.transfers.list.find((t) => t.direction === 'out' && t.path === path)
    if (row?.state === 'done') sent++
  }
  const one = paths.length === 1 ? basename(paths[0]) : null
  if (sent === paths.length) d.notice(one ? `Sent ${one}` : `Sent ${sent} files`, `To ${phone.name}`)
  else if (sent === 0) d.notice(one ? `${one} was not sent` : 'Files were not sent', 'You can try again from CalmOS.')
  else d.notice(`Sent ${sent} of ${paths.length} files`, `To ${phone.name}. You can try the rest again from CalmOS.`)
}

// ---- menus ----------------------------------------------------------------

const dataHome = () => process.env.XDG_DATA_HOME || join(homedir(), '.local', 'share')

/** Each menu file this computer gets, with what goes in it. */
function menuFiles(): { path: string; body: () => string; mode: number }[] {
  if (process.platform !== 'linux') return []
  const cmd = command(process.env.APPIMAGE ?? process.execPath)
  return [
    { path: join(dataHome(), 'nautilus', 'scripts', 'Send to phone'), body: () => nautilusScript(cmd), mode: 0o755 },
    // KDE only lists service menus that are executable.
    { path: join(dataHome(), 'kio', 'servicemenus', 'calmos-send-to-phone.desktop'), body: () => kdeServiceMenu(cmd), mode: 0o755 },
    { path: join(dataHome(), 'nemo', 'actions', 'calmos-send-to-phone.nemo_action'), body: () => nemoAction(cmd), mode: 0o644 },
  ]
}

const windowsShortcut = () => join(app.getPath('appData'), 'Microsoft', 'Windows', 'SendTo', 'Phone (CalmOS).lnk')

/**
 * Adds or removes "Send to phone" in this user's file manager menus. Safe to
 * run on every start. Only packaged builds touch them, so a dev run never
 * points the installed app's menus at itself; CALMOS_SEND_MENUS=1 allows it.
 */
export function setSendMenus(on: boolean) {
  if (!app.isPackaged && process.env.CALMOS_SEND_MENUS !== '1') return
  if (process.platform === 'win32') {
    try {
      if (on) {
        const [exe, ...rest] = command(process.execPath)
        const args = [...rest.map((arg) => `"${arg}"`), SEND_FLAG].join(' ')
        mkdirSync(dirname(windowsShortcut()), { recursive: true })
        const ok = shell.writeShortcutLink(windowsShortcut(), 'create', {
          target: exe,
          args,
          description: 'Send to your phone with CalmOS',
          icon: exe,
          iconIndex: 0,
        })
        if (!ok) console.warn('[sendto] could not write the Send to shortcut')
      } else {
        rmSync(windowsShortcut(), { force: true })
      }
    } catch (error) {
      console.warn('[sendto] Send to shortcut', error)
    }
    return
  }
  for (const file of menuFiles()) {
    try {
      if (on) {
        mkdirSync(dirname(file.path), { recursive: true })
        writeFileSync(file.path, file.body(), { mode: file.mode })
        chmodSync(file.path, file.mode)
      } else {
        rmSync(file.path, { force: true })
      }
    } catch (error) {
      console.warn(`[sendto] ${file.path}`, error)
    }
  }
}
