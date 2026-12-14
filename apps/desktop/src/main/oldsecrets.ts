// Passwords and SSH keys (saved secrets, the calmos CLI, the Git helper and
// the phone's SSH key) was taken out. Installs that had it may still hold its
// sockets, its sealed secrets and its settings; these clear them on start.
// Unlock with phone and sudo with phone (main/unlock.ts) keep their own files.
import { posix } from 'node:path'

/** Settings only Passwords and SSH keys used. */
export const RETIRED_SETTINGS = ['secretsWithPhone', 'secretApprover', 'sshWithPhone'] as const

/** [settings] without the retired keys, so they leave settings.json. */
export function withoutRetiredSettings<T extends object>(settings: T): T {
  const clean = { ...settings } as Record<string, unknown>
  for (const key of RETIRED_SETTINGS) delete clean[key]
  return clean as T
}

/** The old feature's files in the app's data folder: writeJson saves through a .tmp copy, so a save cut short can leave that too. */
export const OLD_SECRET_FILES = ['secrets.json', 'secrets.json.tmp'] as const

/** The sockets the old feature listened on (macOS and Linux only, so POSIX paths): beside the app's data on macOS, in the runtime folder on Linux. */
export function oldSecretSockets(platform: NodeJS.Platform, home: string, uid: number): string[] {
  const folder = platform === 'darwin' ? posix.join(home, 'Library', 'Application Support', 'CalmOS') : posix.join('/run/user', String(uid))
  return [posix.join(folder, 'calmos-secret.sock'), posix.join(folder, 'calmos-ssh.sock')]
}
