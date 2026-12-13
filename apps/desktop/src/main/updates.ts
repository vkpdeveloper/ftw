import { app, dialog, net, powerMonitor } from 'electron'
import { autoUpdater, type UpdateCheckResult, type UpdateInfo } from 'electron-updater'
import { execFile, execFileSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import { accessSync, appendFileSync, constants, mkdirSync, readFileSync, renameSync, rmSync, statSync, writeFileSync } from 'node:fs'
import { writeFile } from 'node:fs/promises'
import { dirname, join } from 'node:path'
import { promisify } from 'node:util'
import { restartPlace } from '../shared/updatestatus'
import { type UpdateMenuState, CHECK_EVERY_MS, canInstallNow, isQuietRestart, newerThan, notesUrl, pickMacZip, readyNotice } from './updatePolicy'

/**
 * Release files from the private repo, served by the site (server/src/index.ts).
 * electron-builder.yml names the same URL so builds write latest*.yml for it.
 */
const FEED = process.env.CALMOS_UPDATE_FEED ?? 'https://ftw.ordinity.com/desktop/update'
/** How often a ready update looks for a quiet moment to install. */
const LOOK_FOR_QUIET_MS = 60_000
const LOG_MAX_BYTES = 256 * 1024

const userFile = (name: string) => join(app.getPath('userData'), name)

/** Updater steps and failures go to update.log in the profile folder, so a stuck update can be explained. */
function log(line: string) {
  try {
    const file = userFile('update.log')
    mkdirSync(dirname(file), { recursive: true })
    try {
      if (statSync(file).size > LOG_MAX_BYTES) renameSync(file, `${file}.old`)
    } catch {}
    appendFileSync(file, `${new Date().toISOString()} ${line}\n`)
  } catch {}
}

const logger = {
  info: (m: unknown) => log(`info ${String(m)}`),
  warn: (m: unknown) => log(`warn ${String(m)}`),
  error: (m: unknown) => log(`error ${String(m)}`),
}

/** The quiet restart that started this run, read by consumeQuietRestart. */
let lastQuiet: { at: number; version: string } | null = null

/**
 * True when the last run quit to install an update while nobody was at the computer, so CalmOS
 * comes back in the background as if started at login. Clears the mark.
 */
export function consumeQuietRestart() {
  const file = userFile('quiet-restart')
  try {
    const [at, version] = readFileSync(file, 'utf8').trim().split(' ')
    rmSync(file, { force: true })
    lastQuiet = { at: Number(at), version: version ?? '' }
  } catch {}
  return isQuietRestart(lastQuiet?.at ?? null, Date.now())
}


export interface UpdateHooks {
  /** A new version is downloaded and installs on the next restart; [byItself] also when nobody is at the computer. */
  onReady(version: string, byItself: boolean): void
  /** Something the person would notice is running, so CalmOS must not restart now. */
  busy(): boolean
  /** The state shown in the menu changed. */
  onChange(): void
  /** Tells the person the outcome of a check they asked for; a click does [onClick]. */
  notice(title: string, body: string, onClick?: () => void): void
}

/** The page with what changed in [version], for the "Updated to" notice. */
export const releaseNotesUrl = (version: string) => notesUrl(FEED, version)

/** What the menu shows about updates. */
export type UpdateState = UpdateMenuState

/** Why a check from the menu cannot run on this copy, or null when it can. */
export function updatesUnavailableReason() {
  if (!app.isPackaged) return 'This is a development copy of CalmOS, so it does not update itself.'
  if (process.platform === 'linux' && !process.env.APPIMAGE) return 'This copy came from a package, so updates come from your package manager.'
  return null
}

/**
 * Checks for a new release on launch, every 30 minutes and after the computer wakes, downloads it in
 * the background, and installs it by itself the next time nobody is using the computer (idle for a
 * few minutes or the screen locked) and nothing is running, coming back quietly in the background.
 * Quitting CalmOS or Restart to update in the menu installs it straight away.
 *
 * Windows (NSIS) and Linux (AppImage) use electron-updater as is. macOS builds are not
 * signed with a Developer ID, so Squirrel.Mac would refuse them: there CalmOS downloads
 * the zip itself and swaps the app bundle on quit.
 */
export function startUpdates(hooks: UpdateHooks) {
  if (!app.isPackaged) return null
  const mac = process.platform === 'darwin'
  if (process.platform === 'linux' && !process.env.APPIMAGE) {
    log('not an AppImage: updates come from the package manager')
    return null
  }
  const bundle = mac ? dirname(dirname(dirname(process.execPath))) : ''
  const replaceable = !mac || canReplace(bundle)
  log(`CalmOS ${app.getVersion()} on ${process.platform} ${process.arch}${mac ? ` at ${bundle}` : ''}`)

  autoUpdater.logger = logger
  autoUpdater.setFeedURL({ provider: 'generic', url: FEED })
  autoUpdater.autoDownload = !mac
  const stage = join(app.getPath('userData'), 'update')
  let staged: { version: string; app: string } | null = null
  let ready: string | null = null
  let installing = false
  let state: UpdateState = { kind: 'idle' }
  const setState = (next: UpdateState) => {
    state = next
    hooks.onChange()
  }
  // Read through a call: listeners change the state while a check is awaited.
  const current = (): UpdateState => state
  /** How the last check went, for Settings > About: reached the server or not; null before the first. */
  let checked: 'ok' | 'failed' | null = null
  const setChecked = (next: 'ok' | 'failed') => {
    if (checked === next) return
    checked = next
    hooks.onChange()
  }
  /** A check from the menu is waiting for its download, so its outcome is told. */
  let asked = false
  // A version that already failed to install by itself is left for the person, so CalmOS never
  // restarts over and over while they are away.
  const failed = new Set<string>()
  if (lastQuiet?.version && newerThan(lastQuiet.version, app.getVersion())) {
    log(`error ${lastQuiet.version} was installed while idle but ${app.getVersion()} is still running`)
    failed.add(lastQuiet.version)
  }

  const markReady = (version: string) => {
    ready = version
    asked = false
    log(`${version} is ready to install`)
    setState({ kind: 'ready', version })
    hooks.onReady(version, !failed.has(version))
  }
  const downloadFailed = (version: string, message: string) => {
    log(`error ${version} did not download: ${message}`)
    setState(ready ? { kind: 'ready', version: ready } : { kind: 'idle' })
    if (asked) hooks.notice(`CalmOS ${version} did not download`, message)
    asked = false
  }

  if (mac) {
    const unfinished = unfinishedSwap(stage)
    if (unfinished) failed.add(unfinished)
    rmSync(stage, { recursive: true, force: true })
    let offeredMove = false
    let downloading: string | null = null
    autoUpdater.on('update-available', (info) => {
      log(`${info.version} is available`)
      if (!replaceable) {
        if (!offeredMove) offerMove(info.version)
        offeredMove = true
        return
      }
      if (staged?.version === info.version || downloading === info.version) return
      downloading = info.version
      setState({ kind: 'downloading', version: info.version })
      void stageMac(info, stage)
        .then(
          (path) => {
            staged = { version: info.version, app: path }
            markReady(info.version)
          },
          (err: Error) => downloadFailed(info.version, err.message),
        )
        .finally(() => {
          downloading = null
        })
    })
    app.on('will-quit', () => {
      if (staged) swapBundle(bundle, staged, stage)
      staged = null
    })
  } else {
    autoUpdater.on('update-available', (info) => {
      if (ready !== info.version) setState({ kind: 'downloading', version: info.version })
    })
    autoUpdater.on('update-downloaded', (info) => markReady(info.version))
  }

  const restart = (quiet: boolean) => {
    if (installing) return
    installing = true
    log(`installing ${ready ?? 'update'}${quiet ? ' while the computer is idle' : ''}`)
    if (quiet) {
      try {
        writeFileSync(userFile('quiet-restart'), `${Date.now()} ${ready ?? ''}`)
      } catch {}
    }
    if (!mac) {
      // Silent, and CalmOS starts again once the installer is done.
      autoUpdater.quitAndInstall(true, true)
      return
    }
    app.relaunch()
    app.quit()
  }

  const installIfQuiet = () => {
    if (!ready || installing || failed.has(ready)) return
    if (canInstallNow({ idleSeconds: powerMonitor.getSystemIdleTime(), locked: locked(), busy: hooks.busy() })) restart(true)
  }

  let screenLocked = false
  const locked = () => {
    if (screenLocked) return true
    try {
      return powerMonitor.getSystemIdleState(1) === 'locked'
    } catch {
      return false
    }
  }
  powerMonitor.on('lock-screen', () => {
    screenLocked = true
    installIfQuiet()
  })
  powerMonitor.on('unlock-screen', () => {
    screenLocked = false
  })

  /** Windows and AppImage download inside electron-updater; only its download promise says the download failed. */
  const watchDownload = (result: UpdateCheckResult | null) => {
    const download = result?.downloadPromise
    if (!download) return
    const version = result.updateInfo.version
    download.catch((err: Error) => downloadFailed(version, err.message))
  }

  const check = () => {
    log('checking for updates')
    autoUpdater.checkForUpdates().then(
      (result) => {
        setChecked('ok')
        watchDownload(result)
      },
      (err: Error) => {
        log(`error check failed: ${err.message}`)
        setChecked('failed')
      },
    )
  }

  /** A check the person asked for from the menu; the outcome is told as a notice. */
  const checkNow = async () => {
    if (state.kind === 'checking' || state.kind === 'downloading') return
    if (state.kind === 'ready') {
      const notice = readyNotice(state.version, !failed.has(state.version))
      hooks.notice(notice.title, notice.body, () => restart(false))
      return
    }
    log('checking for updates, asked from the menu')
    setState({ kind: 'checking' })
    // Set before the check: on macOS the download starts, and can fail, before the check returns.
    asked = true
    const settle = () => {
      asked = false
      if (current().kind === 'checking') setState(ready ? { kind: 'ready', version: ready } : { kind: 'idle' })
    }
    try {
      const result = await autoUpdater.checkForUpdates()
      setChecked('ok')
      watchDownload(result)
      const version = result?.updateInfo.version
      if (!version || !newerThan(version, app.getVersion())) {
        settle()
        hooks.notice('CalmOS is up to date', `You have the newest version, ${app.getVersion()}.`)
        return
      }
      // A newer release can exist but not be offered here, e.g. it needs a newer OS.
      if (!result?.isUpdateAvailable) {
        settle()
        hooks.notice('No update available', `You have version ${app.getVersion()}, the newest this computer can get right now.`)
        return
      }
      if (mac && !replaceable) {
        settle()
        hooks.notice(`CalmOS ${version} is out`, 'Move CalmOS to the Applications folder so it can update itself.')
        return
      }
      // Already told: the download failed during the check, or this version is ready.
      if (!asked || ready === version) {
        settle()
        return
      }
      hooks.notice(`Downloading CalmOS ${version}`, `It installs when you're away from the computer, or choose Restart to update in ${restartPlace(process.platform)} once it's ready.`)
    } catch (err) {
      log(`error check failed: ${(err as Error).message}`)
      setChecked('failed')
      settle()
      hooks.notice('Could not check for updates', 'CalmOS could not reach the update server. Check your internet connection and try again.')
    }
  }
  setTimeout(check, 10_000)
  setInterval(check, CHECK_EVERY_MS)
  // A Mac that sleeps through the 30 minutes looks again when it wakes.
  powerMonitor.on('resume', () => setTimeout(check, 30_000))
  setInterval(installIfQuiet, LOOK_FOR_QUIET_MS)

  return {
    restart: () => restart(false),
    checkNow,
    get state() {
      return state
    },
    get checked() {
      return checked
    },
  }
}

/** False when the bundle can't be swapped, like a translocated or read-only copy. */
function canReplace(bundle: string) {
  if (!bundle.endsWith('.app')) return false
  try {
    accessSync(dirname(bundle), constants.W_OK)
    return true
  } catch {
    return false
  }
}

/**
 * macOS runs a copy opened straight from Downloads from a read-only place, so it can never replace
 * itself. Offers once per run to move it to Applications, which is where updates can reach it.
 */
function offerMove(version: string) {
  if (app.isInApplicationsFolder()) {
    log(`error ${version} cannot install: the Applications folder is not writable for this user`)
    return
  }
  log(`${version} cannot install from outside Applications; offering to move`)
  void dialog
    .showMessageBox({
      type: 'info',
      message: `CalmOS ${version} is out`,
      detail: 'CalmOS can only update itself from the Applications folder. Move it there now? It reopens by itself.',
      buttons: ['Move to Applications', 'Not now'],
      defaultId: 0,
      cancelId: 1,
    })
    .then(({ response }) => {
      if (response !== 0) return
      try {
        app.moveToApplicationsFolder()
      } catch (err) {
        log(`error move to Applications failed: ${(err as Error).message}`)
      }
    })
}

/** Electron's x64 build also runs on Apple Silicon through Rosetta, and can then take the arm64 build. */
function rosetta() {
  try {
    return execFileSync('/usr/sbin/sysctl', ['-n', 'sysctl.proc_translated'], { encoding: 'utf8' }).trim() === '1'
  } catch {
    return false
  }
}

/** Downloads the release zip for this Mac, checks its sha512 and unpacks it. Returns the new .app path. */
async function stageMac(info: UpdateInfo, stage: string) {
  const file = pickMacZip(info.files, process.arch, process.arch !== 'arm64' && rosetta())
  if (!file) throw new Error(`no zip for ${process.arch} in the release`)
  const res = await net.fetch(new URL(file.url, `${FEED}/`).toString())
  if (!res.ok) throw new Error(`download returned ${res.status}`)
  const bytes = Buffer.from(await res.arrayBuffer())
  if (createHash('sha512').update(bytes).digest('base64') !== file.sha512) throw new Error('checksum mismatch')

  rmSync(stage, { recursive: true, force: true })
  const unpacked = join(stage, 'new')
  mkdirSync(unpacked, { recursive: true })
  const zip = join(stage, 'update.zip')
  await writeFile(zip, bytes)
  await promisify(execFile)('/usr/bin/ditto', ['-x', '-k', zip, unpacked])
  rmSync(zip)
  const next = join(unpacked, `${app.getName()}.app`)
  // The zip came over the network, not from a browser, but a stray quarantine flag would stop it opening.
  await promisify(execFile)('/usr/bin/xattr', ['-dr', 'com.apple.quarantine', next]).catch(() => {})
  return next
}

/** Moves the running bundle aside and the new one into its place, putting the old one back if that fails. */
function swapBundle(bundle: string, staged: { version: string; app: string }, stage: string) {
  const old = join(stage, 'old.app')
  try {
    writeFileSync(join(stage, 'installing'), staged.version)
  } catch {}
  try {
    renameSync(bundle, old)
  } catch (err) {
    log(`error ${staged.version} did not install: moving the old app aside failed: ${(err as Error).message}`)
    return
  }
  try {
    renameSync(staged.app, bundle)
    log(`installed ${staged.version}`)
  } catch (err) {
    log(`error ${staged.version} did not install: ${(err as Error).message}`)
    renameSync(old, bundle)
  }
}

/** The version that was due to install on the last quit but did not, read before the stage folder is cleared. */
function unfinishedSwap(stage: string) {
  try {
    const version = readFileSync(join(stage, 'installing'), 'utf8').trim()
    if (!version || !newerThan(version, app.getVersion())) return null
    log(`error ${version} was due to install but ${app.getVersion()} is still running`)
    return version
  } catch {
    return null
  }
}
