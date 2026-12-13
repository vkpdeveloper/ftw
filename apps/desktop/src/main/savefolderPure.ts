import { basename, join } from 'node:path'

/** The folder inside Downloads that CalmOS saves to unless another one is chosen. */
export const SAVE_SUBFOLDER = 'CalmOS'

export interface SaveFolder {
  /** Where screenshots, recordings, photos, scans and files from the phone go. */
  dir: string
  /** The folder's name as notices and Settings say it: "Downloads/CalmOS", or a chosen folder's own name. */
  label: string
  /** A folder the person chose, and it is there. */
  chosen: boolean
  /** A folder was chosen but is not there now (a drive that was unplugged): the default is used meanwhile. */
  missing: boolean
}

/**
 * Where CalmOS saves things. A folder the person chose wins while it is
 * there; when it is gone the choice is kept, so it comes back with the drive,
 * and the default is used meanwhile. The default is a CalmOS folder in
 * Downloads, or in the home folder on a system with no Downloads.
 */
export function resolveSaveFolder(chosen: string, downloads: string | undefined, home: string, isDir: (path: string) => boolean): SaveFolder {
  const picked = chosen.trim()
  if (picked && isDir(picked)) return { dir: picked, label: basename(picked) || picked, chosen: true, missing: false }
  const missing = !!picked
  if (downloads && isDir(downloads)) return { dir: join(downloads, SAVE_SUBFOLDER), label: `Downloads/${SAVE_SUBFOLDER}`, chosen: false, missing }
  return { dir: join(home, SAVE_SUBFOLDER), label: `${SAVE_SUBFOLDER} in your home folder`, chosen: false, missing }
}
