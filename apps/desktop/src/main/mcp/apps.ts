// Finding the phone app an agent means, by package or by name.

export interface PhoneApp {
  pkg: string
  label: string
}

export type AppMatch = { ok: true; app: PhoneApp } | { ok: false; error: string }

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

/**
 * The app [query] names: its package exactly, else its name exactly, then
 * names that start with it, then names that hold it. Several at the first
 * level that matches is an error listing them, so the agent picks by package.
 */
export function resolveApp(apps: readonly PhoneApp[], query: string): AppMatch {
  const raw = query.trim()
  const want = key(raw)
  if (!want) return { ok: false, error: 'Say which app: its name, such as "Settings", or its package name.' }
  const byPkg = apps.find((a) => a.pkg.toLowerCase() === raw.toLowerCase())
  if (byPkg) return { ok: true, app: byPkg }
  const levels: ((a: PhoneApp) => boolean)[] = [
    (a) => key(a.label) === want,
    (a) => key(a.label).startsWith(want),
    (a) => key(a.label).includes(want) || key(a.pkg).includes(want),
  ]
  for (const matches of levels) {
    const found = apps.filter(matches)
    if (found.length === 1) return { ok: true, app: found[0] }
    if (found.length > 1) return { ok: false, error: `Several apps match "${raw}": ${listed(found)}. Call open_app again with the package name of the one you mean.` }
  }
  return { ok: false, error: `No app on the phone matches "${raw}". Call list_apps to see what is installed.` }
}
