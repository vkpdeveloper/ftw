// The folders in Phone files' sidebar, per phone. The four every phone has are
// only what it starts with: they can be taken off like any other.

const START = ['Download', 'DCIM', 'Documents', 'Pictures']

export const startPins = (home: string) => START.map((name) => `${home}/${name}`)

/** What was kept, or the four to start with when nothing readable was. */
export function readPins(kept: string | null, home: string): string[] {
  if (kept === null) return startPins(home)
  try {
    const list: unknown = JSON.parse(kept)
    if (Array.isArray(list)) return [...new Set(list.filter((x): x is string => typeof x === 'string' && x.startsWith('/')))]
  } catch {
    // Not ours: the start again.
  }
  return startPins(home)
}

export const togglePin = (pins: readonly string[], path: string) => (pins.includes(path) ? pins.filter((p) => p !== path) : [...pins, path])

/** A folder that got a new path takes its pin, and those of folders inside it, along. The same list when none is touched. */
export function movePins(pins: string[], from: string, to: string): string[] {
  if (!pins.some((p) => p === from || p.startsWith(`${from}/`))) return pins
  return [...new Set(pins.map((p) => (p === from || p.startsWith(`${from}/`) ? to + p.slice(from.length) : p)))]
}

/** What each pin is called: its own name, with the folder it is in when another pin has that name too. */
export function pinLabels(pins: readonly string[]): { path: string; name: string; inside?: string }[] {
  const parts = pins.map((path) => path.split('/').filter(Boolean))
  const names = parts.map((p) => p[p.length - 1] ?? '')
  return pins.map((path, i) => ({ path, name: names[i], ...(names.filter((n) => n === names[i]).length > 1 ? { inside: parts[i][parts[i].length - 2] } : {}) }))
}
