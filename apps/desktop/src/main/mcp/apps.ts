// Finding the phone app an agent means, by package, by name, or by the kind of app it is.

export interface PhoneApp {
  pkg: string
  label: string
}

/** [note] says when the app found has another name than the one asked for (a notes app for "Notes"). */
export type AppMatch = { ok: true; app: PhoneApp; note?: string } | { ok: false; error: string }

/** Lower case, no accents, letters and digits only, so "Whats App" finds "WhatsApp". */
const key = (text: string) =>
  text
    .normalize('NFKD')
    .replace(/[̀-ͯ]/g, '')
    .toLowerCase()
    .replace(/[^\p{L}\p{N}]/gu, '')

const listed = (apps: readonly PhoneApp[]) => {
  const shown = apps.slice(0, 10).map((a) => `${a.label} (${a.pkg})`)
  return apps.length > 10 ? `${shown.join(', ')} and ${apps.length - 10} more` : shown.join(', ')
}

/** The apps from apps.list, checked, sorted by name. */
export function parseApps(raw: unknown): PhoneApp[] {
  if (!Array.isArray(raw)) return []
  const apps: PhoneApp[] = []
  for (const item of raw) {
    if (typeof item !== 'object' || item === null) continue
    const { pkg, label } = item as Record<string, unknown>
    if (typeof pkg !== 'string' || !pkg) continue
    apps.push({ pkg, label: typeof label === 'string' && label.trim() ? label.trim() : pkg })
  }
  return apps.sort((a, b) => a.label.localeCompare(b.label, undefined, { sensitivity: 'base' }) || a.pkg.localeCompare(b.pkg))
}

export const PKG = {
  maps: 'com.google.android.apps.maps',
  chrome: 'com.android.chrome',
  youtube: 'com.google.android.youtube',
  play: 'com.android.vending',
} as const

/** A kind of app: the words for it, known packages best first, and parts of a package name that give one away. */
interface Kind {
  words: string[]
  name: string
  pkgs: string[]
  hints: string[]
}

export const KINDS: Kind[] = [
  {
    words: ['notes', 'note', 'notepad', 'memo', 'memos', 'notesapp'],
    name: 'notes app',
    pkgs: ['com.google.android.keep', 'com.oneplus.note', 'com.coloros.note', 'com.samsung.android.app.notes', 'com.miui.notes', 'com.socialnmobile.dr.colornote', 'notion.id', 'com.notion.id', 'md.obsidian', 'com.microsoft.office.onenote', 'com.evernote', 'com.automattic.simplenote'],
    hints: ['note'],
  },
  {
    words: ['browser', 'webbrowser', 'internet', 'web'],
    name: 'browser',
    pkgs: [PKG.chrome, 'org.mozilla.firefox', 'com.microsoft.emmx', 'com.brave.browser', 'com.opera.browser', 'com.sec.android.app.sbrowser', 'com.duckduckgo.mobile.android', 'com.heytap.browser', 'com.mi.globalbrowser'],
    hints: ['browser'],
  },
  { words: ['maps', 'map', 'navigation'], name: 'maps app', pkgs: [PKG.maps, 'com.google.android.apps.mapslite', 'com.waze', 'net.osmand'], hints: ['maps'] },
  {
    words: ['clock', 'alarm', 'alarms', 'timer', 'stopwatch'],
    name: 'clock app',
    pkgs: ['com.google.android.deskclock', 'com.oneplus.deskclock', 'com.coloros.alarmclock', 'com.sec.android.app.clockpackage', 'com.android.deskclock', 'com.android.BBKClock'],
    hints: ['deskclock', 'alarmclock', 'clock'],
  },
  {
    words: ['calculator', 'calc'],
    name: 'calculator',
    pkgs: ['com.google.android.calculator', 'com.oneplus.calculator', 'com.coloros.calculator', 'com.sec.android.app.popupcalculator', 'com.miui.calculator', 'com.android.calculator2'],
    hints: ['calculator', 'calc'],
  },
  { words: ['camera'], name: 'camera', pkgs: ['com.google.android.GoogleCamera', 'com.oneplus.camera', 'com.oplus.camera', 'com.sec.android.app.camera', 'com.android.camera', 'com.android.camera2'], hints: ['camera'] },
  {
    words: ['gallery', 'photos', 'photo', 'pictures'],
    name: 'gallery',
    pkgs: ['com.google.android.apps.photos', 'com.oneplus.gallery', 'com.coloros.gallery3d', 'com.sec.android.gallery3d', 'com.miui.gallery', 'com.android.gallery3d'],
    hints: ['gallery', 'photos'],
  },
  { words: ['messages', 'messaging', 'sms', 'texts'], name: 'messages app', pkgs: ['com.google.android.apps.messaging', 'com.samsung.android.messaging', 'com.oneplus.mms', 'com.android.mms'], hints: ['messaging', 'mms'] },
  { words: ['phone', 'dialer', 'dialler', 'calls'], name: 'phone app', pkgs: ['com.google.android.dialer', 'com.samsung.android.dialer', 'com.oneplus.dialer', 'com.android.dialer'], hints: ['dialer'] },
  { words: ['contacts', 'people'], name: 'contacts app', pkgs: ['com.google.android.contacts', 'com.samsung.android.app.contacts', 'com.android.contacts'], hints: ['contacts'] },
  { words: ['calendar'], name: 'calendar', pkgs: ['com.google.android.calendar', 'com.samsung.android.calendar', 'com.coloros.calendar', 'com.android.calendar'], hints: ['calendar'] },
  { words: ['email', 'mail', 'inbox'], name: 'email app', pkgs: ['com.google.android.gm', 'com.microsoft.office.outlook', 'com.samsung.android.email.provider', 'com.android.email'], hints: ['email', 'mail'] },
  { words: ['music', 'musicplayer'], name: 'music app', pkgs: ['com.google.android.apps.youtube.music', 'com.spotify.music', 'com.apple.android.music', 'com.sec.android.app.music', 'com.miui.player'], hints: ['music'] },
  {
    words: ['files', 'filemanager', 'myfiles', 'fileexplorer'],
    name: 'file manager',
    pkgs: ['com.google.android.apps.nbu.files', 'com.oneplus.filemanager', 'com.coloros.filemanager', 'com.sec.android.app.myfiles', 'com.mi.android.globalFileexplorer', 'com.google.android.documentsui', 'com.android.documentsui'],
    hints: ['filemanager', 'files'],
  },
  { words: ['store', 'appstore', 'apps'], name: 'app store', pkgs: [PKG.play, 'com.sec.android.app.samsungapps', 'com.heytap.market'], hints: ['vending', 'market'] },
]

/** Names that mean one app, though it may be listed under another name ("Google Maps" is "Maps" on most phones). */
const ALIASES: Record<string, string[]> = {
  maps: [PKG.maps],
  googlemaps: [PKG.maps],
  chrome: [PKG.chrome],
  googlechrome: [PKG.chrome],
  youtube: [PKG.youtube],
  yt: [PKG.youtube],
  youtubemusic: ['com.google.android.apps.youtube.music'],
  gmail: ['com.google.android.gm'],
  playstore: [PKG.play],
  googleplay: [PKG.play],
  googleplaystore: [PKG.play],
  play: [PKG.play],
  keep: ['com.google.android.keep'],
  googlekeep: ['com.google.android.keep'],
  keepnotes: ['com.google.android.keep'],
  drive: ['com.google.android.apps.docs'],
  googledrive: ['com.google.android.apps.docs'],
  photos: ['com.google.android.apps.photos'],
  googlephotos: ['com.google.android.apps.photos'],
  calendar: ['com.google.android.calendar'],
  googlecalendar: ['com.google.android.calendar'],
  messages: ['com.google.android.apps.messaging'],
  googlemessages: ['com.google.android.apps.messaging'],
  translate: ['com.google.android.apps.translate'],
  googletranslate: ['com.google.android.apps.translate'],
  settings: ['com.android.settings'],
  whatsapp: ['com.whatsapp'],
  spotify: ['com.spotify.music'],
}

/** The installed app of a kind: a known package first, then one whose package gives it away. */
export function appOfKind(apps: readonly PhoneApp[], kind: Kind): PhoneApp | undefined {
  for (const pkg of kind.pkgs) {
    const found = apps.find((a) => a.pkg === pkg)
    if (found) return found
  }
  for (const hint of kind.hints) {
    const found = apps.find((a) => a.pkg.toLowerCase().split('.').some((part) => part.includes(hint)))
    if (found) return found
  }
  return undefined
}

export const kindNamed = (name: string) => KINDS.find((k) => k.name === name)!

/** Whether [pkg] is an app of the kind named [name]: a known package, or one whose package gives it away. */
export function isKind(pkg: string, name: string): boolean {
  const kind = kindNamed(name)
  // The hint ends a part of the name (popupcalculator, calculator2), not just inside it: com.example.calcjournal is no calculator.
  return kind.pkgs.includes(pkg) || pkg.toLowerCase().split('.').some((part) => kind.hints.some((hint) => part.replace(/\d+$/, '').endsWith(hint)))
}

/** The query with "Google " before it and " app" after it taken off. */
const stripped = (query: string) => query.replace(/^\s*google\s+/i, '').replace(/\s+app\s*$/i, '').trim()

function distance(a: string, b: string): number {
  const row = Array.from({ length: b.length + 1 }, (_, j) => j)
  for (let i = 1; i <= a.length; i++) {
    let diag = row[0]
    row[0] = i
    for (let j = 1; j <= b.length; j++) {
      const up = row[j]
      row[j] = Math.min(row[j] + 1, row[j - 1] + 1, diag + (a[i - 1] === b[j - 1] ? 0 : 1))
      diag = up
    }
  }
  return row[b.length]
}

/** Up to three apps whose names come closest to [raw], by shared words and spelling. */
export function closestApps(apps: readonly PhoneApp[], raw: string): PhoneApp[] {
  const want = key(raw)
  const words = raw.toLowerCase().split(/[^\p{L}\p{N}]+/u).filter((w) => w.length >= 3)
  return apps
    .map((app) => {
      const label = key(app.label)
      const shared = words.some((w) => label.includes(key(w)) || key(app.pkg).includes(key(w)))
      const score = distance(want, label) / Math.max(want.length, label.length, 1) - (shared ? 0.5 : 0)
      return { app, score }
    })
    .filter((s) => s.score <= 0.5)
    .sort((a, b) => a.score - b.score)
    .slice(0, 3)
    .map((s) => s.app)
}

/**
 * The app [query] names: its package exactly, else its name exactly, then a
 * known name for it ("Google Maps", "Play Store"), then the same for the name
 * without "Google " or " app", then names that start
 * with it, then names that hold it, then the phone's app of that kind
 * ("notes", "browser"). Several at one level is an error listing them, so
 * the agent picks by package; none lists the closest names.
 */
export function resolveApp(apps: readonly PhoneApp[], query: string): AppMatch {
  const raw = query.trim()
  if (!key(raw)) return { ok: false, error: 'Say which app: its name, such as "Settings", or its package name.' }
  const byPkg = apps.find((a) => a.pkg.toLowerCase() === raw.toLowerCase())
  if (byPkg) return { ok: true, app: byPkg }
  const wants = [...new Set([key(raw), key(stripped(raw))].filter(Boolean))]
  const several = (found: readonly PhoneApp[]): AppMatch => ({ ok: false, error: `Several apps match "${raw}": ${listed(found)}. Call open_app again with the package name of the one you mean.` })
  // The name as given, exactly or as a known name, before the name without "Google " or " app".
  for (const want of wants) {
    const found = apps.filter((a) => key(a.label) === want)
    if (found.length === 1) return { ok: true, app: found[0] }
    if (found.length > 1) return several(found)
    for (const pkg of aliasesOf(want)) {
      const known = apps.find((a) => a.pkg === pkg)
      if (known) return { ok: true, app: known }
    }
  }
  for (const level of [(a: PhoneApp, want: string) => key(a.label).startsWith(want), (a: PhoneApp, want: string) => key(a.label).includes(want) || key(a.pkg).includes(want)]) {
    for (const want of wants) {
      const found = apps.filter((a) => level(a, want))
      if (found.length === 1) return { ok: true, app: found[0] }
      if (found.length > 1) return several(found)
    }
  }
  for (const want of wants) {
    const kind = KINDS.find((k) => k.words.includes(want))
    const app = kind && appOfKind(apps, kind)
    if (app) return { ok: true, app, note: `No app is called "${raw}"; opened ${app.label} (${app.pkg}), the phone's ${kind.name}` }
  }
  const close = closestApps(apps, raw)
  return { ok: false, error: `No app on the phone matches "${raw}".${close.length ? ` Closest: ${listed(close)}.` : ''} Call list_apps to see what is installed.` }
}

/** A package for [query] without the app list: a package name as given, else a well-known app's. */
export function knownPackage(query: string): string | undefined {
  const raw = query.trim()
  if (/^[a-z][\w]*(\.[\w]+)+$/i.test(raw)) return raw
  return aliasesOf(key(raw))[0] ?? aliasesOf(key(stripped(raw)))[0]
}

/** The packages known by the name [want]; none for a name the table lacks, "constructor" too. */
function aliasesOf(want: string): readonly string[] {
  return Object.prototype.hasOwnProperty.call(ALIASES, want) ? ALIASES[want] : []
}
