/** Keep on screen: 4, 6 or 10 seconds, or 0 for until dismissed. */
export const BANNER_KEEP_S = [4, 6, 10, 0] as const
export type BannerKeepS = (typeof BANNER_KEEP_S)[number]

/** Which corner of the screen banners show in, on the right. */
export const BANNER_CORNERS = ['top', 'bottom'] as const
export type BannerCorner = (typeof BANNER_CORNERS)[number]

/** Which display banners show on: the one with the pointer, or the main display. */
export const BANNER_DISPLAYS = ['pointer', 'main'] as const
export type BannerDisplay = (typeof BANNER_DISPLAYS)[number]

/** CalmOS's own notices ("Screenshot saved") are one short line and leave sooner. */
export const NOTICE_MS = 3000

/** How long a phone banner stays, in ms; null stays until it is closed. */
export function bannerLife(keepS: number): number | null {
  return keepS > 0 ? keepS * 1000 : null
}

/** A banner in the window: when its time started, and how long it has (null: until closed). */
export interface Timed {
  id: string
  at: number
  life: number | null
}

/** Which banners have had their time at [now], and when the next one runs out (null: none will). */
export function bannersDue(list: readonly Timed[], now: number): { gone: string[]; next: number | null } {
  const gone: string[] = []
  let next: number | null = null
  for (const banner of list) {
    if (banner.life === null) continue
    const ends = banner.at + banner.life
    if (ends <= now) gone.push(banner.id)
    else next = next === null ? ends : Math.min(next, ends)
  }
  return { gone, next }
}

/**
 * CalmOS's own notices come in two kinds. An answer to something just done
 * here (a screenshot saved, a code copied from the tray, a reply that failed)
 * always shows, since leaving it out would look like nothing happened. News
 * that arrives by itself (the phone is back, deep mode ended, an update is
 * ready) waits out a pause or Do not disturb here, like the phone's own.
 */
export type NoticeKind = 'answer' | 'news'

export function noticeShows(kind: NoticeKind, quiet: boolean): boolean {
  return kind === 'answer' || !quiet
}

/** Apps whose banners are stopped on this computer: package name to the app's name, for Settings. */
export type MutedApps = Record<string, string>

/** [muted] with [pkg] stopped (with its [name]) or shown again. */
export function withMuted(muted: MutedApps, pkg: string, name: string, on: boolean): MutedApps {
  const next = { ...muted }
  if (on) next[pkg] = name || pkg
  else delete next[pkg]
  return next
}

/** A stored or sent list of muted apps, kept only where both sides are strings. */
export function cleanMuted(value: unknown): MutedApps {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) return {}
  const clean: MutedApps = {}
  for (const [pkg, name] of Object.entries(value)) if (pkg && typeof name === 'string') clean[pkg] = name || pkg
  return clean
}

/** The muted apps for Settings, by name. */
export function mutedList(muted: MutedApps): { pkg: string; name: string }[] {
  return Object.entries(muted)
    .map(([pkg, name]) => ({ pkg, name: name || pkg }))
    .sort((a, b) => a.name.localeCompare(b.name))
}

/** What the banner stack says to a screen reader as a banner arrives: "Messages: Sam. See you at 3". */
export function spokenBanner(b: { title: string; body: string; phone?: { appName: string } }): string {
  const text = b.body ? `${b.title}. ${b.body}` : b.title
  return b.phone ? `${b.phone.appName}: ${text}` : text
}
