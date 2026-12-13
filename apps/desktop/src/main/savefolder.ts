import { app } from 'electron'
import { mkdirSync, statSync } from 'node:fs'
import { resolveSaveFolder, type SaveFolder } from './savefolderPure'

/** The folder picked in Settings > This computer > Save to; '' for the default. Set by index.ts from the settings. */
let chosen = ''

export function setChosenSaveFolder(path: string) {
  chosen = typeof path === 'string' ? path : ''
}

const isDir = (path: string) => {
  try {
    return statSync(path).isDirectory()
  } catch {
    return false
  }
}

function systemPath(name: 'downloads' | 'home'): string | undefined {
  try {
    return app.getPath(name)
  } catch {
    return undefined
  }
}

/** Where things from the phone are saved now, without making the folder. */
export function saveFolderNow(): SaveFolder {
  const home = systemPath('home') ?? app.getPath('userData')
  return resolveSaveFolder(chosen, systemPath('downloads'), home, isDir)
}

/**
 * The folder to save into, made if it is not there yet. Downloads itself when
 * the CalmOS folder can't be made in it.
 */
export function saveFolder(): SaveFolder {
  const folder = saveFolderNow()
  try {
    mkdirSync(folder.dir, { recursive: true })
    return folder
  } catch {
    const downloads = systemPath('downloads') ?? app.getPath('home')
    return { dir: downloads, label: 'Downloads', chosen: false, missing: folder.missing }
  }
}
