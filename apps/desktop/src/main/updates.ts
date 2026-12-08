import { app, net } from 'electron'
import { autoUpdater, type UpdateInfo } from 'electron-updater'
import { execFile } from 'node:child_process'
import { createHash } from 'node:crypto'
import { accessSync, constants, mkdirSync, renameSync, rmSync } from 'node:fs'
import { writeFile } from 'node:fs/promises'
import { dirname, join } from 'node:path'
import { promisify } from 'node:util'

/**
 * Release files from the private repo, served by the site (server/src/index.ts).
 * electron-builder.yml names the same URL so builds write latest*.yml for it.
 */
const FEED = process.env.CALMOS_UPDATE_FEED ?? 'https://ftw.ordinity.com/desktop/update'
const CHECK_EVERY_MS = 4 * 60 * 60_000

/**
 * Checks for a new release on launch and every 4 hours, downloads it in the background,
 * and installs it when CalmOS quits. `onReady` gets the version once it is ready to install.
 *
 * Windows (NSIS) and Linux (AppImage) use electron-updater as is. macOS builds are not
 * signed with a Developer ID, so Squirrel.Mac would refuse them: there CalmOS downloads
 * the zip itself and swaps the app bundle on quit.
 */
export function startUpdates(onReady: (version: string) => void) {
  if (!app.isPackaged) return null
  const mac = process.platform === 'darwin'
  if (process.platform === 'linux' && !process.env.APPIMAGE) return null
  const bundle = mac ? dirname(dirname(dirname(process.execPath))) : ''
  if (mac && !canReplace(bundle)) return null

  autoUpdater.setFeedURL({ provider: 'generic', url: FEED })
  autoUpdater.autoDownload = !mac
  const stage = join(app.getPath('userData'), 'update')
  let staged: { version: string; app: string } | null = null

  if (mac) {
    rmSync(stage, { recursive: true, force: true })
    autoUpdater.on('update-available', (info) => {
      if (staged?.version === info.version) return
      void stageMac(info, stage).then(
        (path) => {
          staged = { version: info.version, app: path }
          onReady(info.version)
        },
        (err: Error) => console.error(`Update ${info.version} failed: ${err.message}`),
      )
    })
    app.on('will-quit', () => {
      if (staged) swapBundle(bundle, staged.app, stage)
      staged = null
    })
  } else {
    autoUpdater.on('update-downloaded', (info) => onReady(info.version))
  }

  const check = () => void autoUpdater.checkForUpdates().catch(() => {})
  setTimeout(check, 10_000)
  setInterval(check, CHECK_EVERY_MS)

  return {
    restart() {
      if (!mac) return autoUpdater.quitAndInstall()
      app.relaunch()
      app.quit()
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

/** Downloads the release zip, checks its sha512 and unpacks it. Returns the new .app path. */
async function stageMac(info: UpdateInfo, stage: string) {
  const file = info.files.find((f) => f.url.endsWith('.zip'))
  if (!file) throw new Error('no zip in the release')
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
  return join(unpacked, `${app.getName()}.app`)
}

/** Moves the running bundle aside and the new one into its place, putting the old one back if that fails. */
function swapBundle(bundle: string, next: string, stage: string) {
  const old = join(stage, 'old.app')
  try {
    renameSync(bundle, old)
  } catch {
    return
  }
  try {
    renameSync(next, bundle)
  } catch {
    renameSync(old, bundle)
  }
}
