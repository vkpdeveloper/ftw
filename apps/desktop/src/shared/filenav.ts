// Where Phone files is and has been, kept pure so the page and tests agree.
import type { PhoneEntry, StorageRoot } from './protocol'

/** A folder, or one of the page's own places. [usage] is what takes the space in a folder. */
export type Place = { kind: 'folder' | 'usage'; path: string } | { kind: 'recent' | 'trash' }

export interface Nav {
  at: Place
  back: Place[]
  forward: Place[]
}

/** Steps kept each way. */
const MAX_STEPS = 50

export const placeKey = (place: Place) => ('path' in place ? `${place.kind}:${place.path}` : place.kind)
export const startNav = (at: Place): Nav => ({ at, back: [], forward: [] })

/** To [to]; what was ahead is gone, as in a browser. Going where it is already changes nothing. */
export function goTo(nav: Nav, to: Place): Nav {
  if (placeKey(to) === placeKey(nav.at)) return nav
  return { at: to, back: [...nav.back, nav.at].slice(-MAX_STEPS), forward: [] }
}

export function goBack(nav: Nav): Nav {
  const at = nav.back[nav.back.length - 1]
  return at ? { at, back: nav.back.slice(0, -1), forward: [nav.at, ...nav.forward] } : nav
}

export function goForward(nav: Nav): Nav {
  const at = nav.forward[0]
  return at ? { at, back: [...nav.back, nav.at], forward: nav.forward.slice(1) } : nav
}

export const parentOf = (path: string) => path.slice(0, Math.max(0, path.lastIndexOf('/')))
const inside = (path: string, folder: string) => path === folder || path.startsWith(`${folder}/`)

export const rootOf = (roots: readonly StorageRoot[], path: string) => roots.find((r) => inside(path, r.path)) ?? roots[0]

export interface Crumb {
  name: string
  path: string
}

/** The storage's name, then each folder down to [path]. */
export function crumbsOf(roots: readonly StorageRoot[], path: string): Crumb[] {
  const root = rootOf(roots, path)
  if (!root) return [{ name: path.slice(path.lastIndexOf('/') + 1), path }]
  const out = [{ name: root.name, path: root.path }]
  if (path.length > root.path.length) for (const part of path.slice(root.path.length + 1).split('/')) out.push({ name: part, path: `${out[out.length - 1].path}/${part}` })
  return out
}

/** A folder as people read it: "Download", or the storage's name at its top. */
export const folderLabel = (roots: readonly StorageRoot[], path: string) => crumbsOf(roots, path).at(-1)!.name

/** Where a file sits, for a row away from its own folder: "Download / Trips", the storage's name only at its top or on a card. */
export function whereLabel(roots: readonly StorageRoot[], path: string): string {
  const crumbs = crumbsOf(roots, parentOf(path))
  const names = crumbs.length > 1 && crumbs[0].path === roots[0]?.path ? crumbs.slice(1) : crumbs
  return names.map((c) => c.name).join(' / ')
}

/**
 * Whether [entries] may move into the folder [to]: not into themselves or
 * something inside them, and at least one is somewhere else now.
 */
export function canMoveTo(entries: readonly Pick<PhoneEntry, 'path' | 'dir'>[], to: string): boolean {
  if (!entries.length || entries.some((e) => (e.dir ? inside(to, e.path) : to === e.path))) return false
  return entries.some((e) => parentOf(e.path) !== to)
}
