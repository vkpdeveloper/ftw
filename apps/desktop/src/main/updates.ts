import { app, dialog, net, powerMonitor } from 'electron'
import { autoUpdater, type UpdateInfo } from 'electron-updater'
import { execFile, execFileSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import { accessSync, appendFileSync, constants, mkdirSync, readFileSync, renameSync, rmSync, statSync, writeFileSync } from 'node:fs'
import { writeFile } from 'node:fs/promises'
import { dirname, join } from 'node:path'
import { promisify } from 'node:util'
import { CHECK_EVERY_MS, canInstallNow, isQuietRestart, newerThan, pickMacZip } from './updatePolicy'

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
  /** A new version is downloaded and installs on the next restart. */
  onReady(version: string): void
  /** Something the person would notice is running, so CalmOS must not restart now. */
  busy(): boolean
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
  // A version that already failed to install by itself is left for the person, so CalmOS never
  // restarts over and over while they are away.
  const failed = new Set<string>()
  if (lastQuiet?.version && newerThan(lastQuiet.version, app.getVersion())) {
    log(`error ${lastQuiet.version} was installed while idle but ${app.getVersion()} is still running`)
    failed.add(lastQuiet.version)
  }

  const markReady = (version: string) => {
    ready = version
    log(`${version} is ready to install`)
    hooks.onReady(version)
  }

  if (mac) {
    const unfinished = unfinishedSwap(stage)
    if (unfinished) failed.add(unfinished)
    rmSync(stage, { recursive: true, force: true })
    let offeredMove = false
    autoUpdater.on('update-available', (info) => {
      log(`${info.version} is available`)
      if (!replaceable) {
        if (!offeredMove) offerMove(info.version)
        offeredMove = true
        return
      }
      if (staged?.version === info.version) return
      void stageMac(info, stage).then(
        (path) => {
          staged = { version: info.version, app: path }
          markReady(info.version)
        },
        (err: Error) => log(`error ${info.version} did not download: ${err.message}`),
      )
    })
    app.on('will-quit', () => {
      if (staged) swapBundle(bundle, staged, stage)
      staged = null
    })
  } else {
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

  const check = () => {
    log('checking for updates')
    void autoUpdater.checkForUpdates().catch((err: Error) => log(`error check failed: ${err.message}`))
  }
  setTimeout(check, 10_000)
  setInterval(check, CHECK_EVERY_MS)
  // A Mac that sleeps through the 30 minutes looks again when it wakes.
  powerMonitor.on('resume', () => setTimeout(check, 30_000))
  setInterval(installIfQuiet, LOOK_FOR_QUIET_MS)

  return {
    restart: () => restart(false),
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
