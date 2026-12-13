import type { UpdateStatus } from './bridge'

/** Where Restart to update is, in a person's words: the menu bar on a Mac, the tray elsewhere. */
export function restartPlace(platform: string): string {
  return platform === 'darwin' ? 'the CalmOS menu bar icon' : 'the CalmOS tray icon'
}

/** The state of updates as the menus see it (main/updatePolicy.ts UpdateMenuState), with the last check's outcome. */
export type UpdateRun = { kind: 'idle' } | { kind: 'checking' } | { kind: 'downloading'; version: string } | { kind: 'ready'; version: string }

/**
 * Settings > About's update state. [off] is why this copy does not update
 * itself, or null when it does. A ready version wins over an idle state, as
 * the tray's item does; a newer one downloading takes over from it.
 */
export function updateStatus(run: UpdateRun | undefined, ready: string | null, off: string | null, checked: 'ok' | 'failed' | null): UpdateStatus {
  if (off) return { kind: 'off', reason: off }
  if (run?.kind === 'checking' || run?.kind === 'downloading') return run
  if (ready) return { kind: 'ready', version: ready }
  if (run?.kind === 'ready') return run
  return { kind: 'idle', checked }
}

/** The Version row in Settings > About: "Version 0.1.57 · Up to date", a line under it, and its button. */
export function aboutVersion(version: string, status: UpdateStatus): { title: string; sub?: string; button: { label: string; enabled: boolean } | null } {
  const v = `Version ${version}`
  switch (status.kind) {
    case 'off':
      return { title: v, sub: status.reason, button: null }
    case 'checking':
      return { title: `${v} · Checking…`, button: { label: 'Check', enabled: false } }
    case 'downloading':
      return { title: `${v} · Downloading ${status.version}…`, sub: "It installs when you're away from the computer.", button: { label: 'Check', enabled: false } }
    case 'ready':
      return { title: `${v} · ${status.version} is ready`, sub: "It installs when you're away from the computer, or restart now.", button: { label: 'Restart to update', enabled: true } }
    case 'idle':
      if (status.checked === 'ok') return { title: `${v} · Up to date`, button: { label: 'Check', enabled: true } }
      if (status.checked === 'failed') return { title: `${v} · Could not check`, sub: 'Check your internet connection and try again.', button: { label: 'Check', enabled: true } }
      return { title: v, button: { label: 'Check', enabled: true } }
  }
}
