// A file on its way to a folder that already has its name: what the page asks
// (Replace, Keep both or Skip) and what each answer means for the files.

export type ClashPick = 'replace' | 'keep' | 'skip'

/** What the question shows of a file or folder. A folder's size is not known, and 0. */
export interface Named {
  name: string
  dir: boolean
  size: number
  modified: number
}

/** [coming] has the name of [there]. */
export interface Clash<T extends Named = Named> {
  coming: T
  there: Named
}

/** One name on a Mac, on Windows and in the phone's shared storage, whatever its case and however its accents are written. */
const same = (name: string) => name.normalize('NFC').toLowerCase()

/** The names of [coming] that [there] already has, each once: two files that come with one name get one answer. */
export function clashesOf<T extends Named>(coming: readonly T[], there: readonly Named[]): Clash<T>[] {
  const taken = new Map(there.map((x) => [same(x.name), x]))
  const out: Clash<T>[] = []
  for (const x of coming) {
    const old = taken.get(same(x.name))
    if (!old) continue
    taken.delete(same(x.name))
    out.push({ coming: x, there: old })
  }
  return out
}

/**
 * [coming] once every clash has its answer: what still goes, and which of
 * those take the old one's place. Skip leaves out all that come with that
 * name. Only the first of a name replaces; another one would replace the first.
 */
export function settle<T extends Named>(coming: readonly T[], clashes: readonly Clash<T>[], picks: readonly ClashPick[]): { go: T[]; replace: T[] } {
  const answers = new Map(clashes.map((c, i) => [same(c.coming.name), picks[i] ?? 'keep']))
  const go = coming.filter((x) => answers.get(same(x.name)) !== 'skip')
  const firsts = new Set<Named>(clashes.map((c) => c.coming))
  return { go, replace: go.filter((x) => firsts.has(x) && answers.get(same(x.name)) === 'replace') }
}
