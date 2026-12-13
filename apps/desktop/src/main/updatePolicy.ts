/** How often CalmOS looks for a new version while it runs. */
export const CHECK_EVERY_MS = 30 * 60_000

/** How long the computer sits untouched before a ready update installs by itself. */
export const IDLE_BEFORE_INSTALL_S = 5 * 60

/** A quiet restart that started longer ago than this is stale and opens CalmOS as usual. */
export const QUIET_RESTART_MAX_AGE_MS = 15 * 60_000

export interface InstallMoment {
  /** Seconds since the last keyboard or mouse input. */
  idleSeconds: number
  /** The screen is locked. */
  locked: boolean
  /** Something the person would notice is running: a transfer, the phone screen, a call or the camera. */
  busy: boolean
}

/** A ready update installs by itself only while nobody is using the computer and nothing would be cut off. */
export function canInstallNow({ idleSeconds, locked, busy }: InstallMoment) {
  if (busy) return false
  return locked || idleSeconds >= IDLE_BEFORE_INSTALL_S
}

/** True when CalmOS was restarted by its own update a moment ago, so it comes back hidden. */
export function isQuietRestart(markedAt: number | null, now: number) {
  if (markedAt == null || !Number.isFinite(markedAt)) return false
  const age = now - markedAt
  return age >= 0 && age <= QUIET_RESTART_MAX_AGE_MS
}

export interface FeedFile {
  url: string
}

/**
 * The macOS zip to install on this Mac. Releases only carry an Apple Silicon build today, so an Intel
 * copy of CalmOS gets nothing rather than an app it cannot open. An Intel build of CalmOS running
 * under Rosetta on Apple Silicon takes the Apple Silicon zip.
 */
export function pickMacZip<T extends FeedFile>(files: T[], arch: string, translated: boolean): T | undefined {
  const zips = files.filter((f) => f.url.endsWith('.zip'))
  const isArm = (f: FeedFile) => /arm64/i.test(f.url)
  const isUniversal = (f: FeedFile) => /universal/i.test(f.url)
  const appleSilicon = arch === 'arm64' || translated
  if (appleSilicon) return zips.find(isArm) ?? zips.find(isUniversal) ?? zips.find((f) => !isArm(f))
  return zips.find((f) => !isArm(f))
}

/** True when the version on the feed is newer than this one, so a staged update was not installed. */
export function newerThan(next: string, current: string) {
  const parse = (v: string) => v.split('-')[0].split('.').map((n) => Number.parseInt(n, 10) || 0)
  const a = parse(next)
  const b = parse(current)
  for (let i = 0; i < Math.max(a.length, b.length); i++) {
    const d = (a[i] ?? 0) - (b[i] ?? 0)
    if (d !== 0) return d > 0
  }
  return false
}

/**
 * The one notice for a downloaded update, from the background download and from Check for updates alike.
 * [byItself]: it installs the next time nobody is using the computer (canInstallNow); false for a version
 * that already failed to, which waits for a restart.
 */
export function readyNotice(version: string, byItself: boolean) {
  return {
    title: `CalmOS ${version} is ready`,
    body: byItself ? "It installs when you're away from the computer, or click to restart now." : 'Click to restart now and install it.',
  }
}

/**
 * The version to show "Updated to" for once, or null. [seen] is the version that last ran here: none on
 * a first install, which has nothing to compare with.
 */
export function updatedTo(seen: string | null, current: string): string | null {
  if (!seen) return null
  return newerThan(current, seen) ? current : null
}

/** The page with what changed in a desktop [version], on the site that serves the update feed. */
export function notesUrl(feed: string, version: string) {
  return new URL(`/desktop/notes/${encodeURIComponent(version)}`, feed).toString()
}

export type UpdateMenuState = { kind: 'idle' } | { kind: 'checking' } | { kind: 'downloading'; version: string } | { kind: 'ready'; version: string }

/** The tray's update item: what it says and whether it can be picked. */
export function updateMenuLabel(state: UpdateMenuState | undefined, ready: string | null) {
  // A newer version downloading takes the item over from one already ready.
  if (state?.kind === 'checking') return { label: 'Checking for updates…', enabled: false, action: null }
  if (state?.kind === 'downloading') return { label: `Downloading CalmOS ${state.version}…`, enabled: false, action: null }
  if (ready) return { label: `Restart to update to ${ready}`, enabled: true, action: 'restart' as const }
  return { label: 'Check for updates', enabled: true, action: 'check' as const }
}
