import type { PhoneEntry, RequestParams, RequestResult } from './protocol'

type MoveAsk = <K extends 'files.move' | 'files.replace'>(t: K, params: RequestParams<K>) => Promise<RequestResult<K>>

/** How a move went. [failed] stayed where they were; [kept] moved, but next to the one they were to replace. */
export interface Moved {
  entries: PhoneEntry[]
  failed: number
  kept: number
  /** Where each of them was and is, as far as the phone's answer tells. */
  went: { from: string; to: string }[]
}

/**
 * [entries] into the phone folder [to]. One of [replace] moves in under a free
 * name first and takes the old one's place after, so the old one goes to the
 * Trash only once the new one is there. Throws when nothing moved.
 */
export async function moveInto(ask: MoveAsk, entries: readonly PhoneEntry[], to: string, replace: readonly PhoneEntry[] = []): Promise<Moved> {
  const out: Moved = { entries: [], failed: 0, kept: 0, went: [] }
  let error: unknown
  const move = async (list: readonly PhoneEntry[]) => {
    try {
      const moved = await ask('files.move', { paths: list.map((e) => e.path), to })
      out.failed += moved.failed
      return moved.entries
    } catch (e) {
      error = e
      out.failed += list.length
      return []
    }
  }
  const add = (from: PhoneEntry, now: PhoneEntry) => {
    out.entries.push(now)
    out.went.push({ from: from.path, to: now.path })
  }
  for (const entry of replace) {
    const [moved] = await move([entry])
    if (!moved) continue
    // What had the name can be gone by now, and then it moved in under it.
    if (moved.name === entry.name) {
      add(entry, moved)
      continue
    }
    try {
      add(entry, (await ask('files.replace', { path: moved.path, name: entry.name })).entry)
    } catch {
      add(entry, moved)
      out.kept++
    }
  }
  const rest = entries.filter((e) => !replace.includes(e))
  if (rest.length) {
    const moved = await move(rest)
    // They come back in the order they were asked for, without those that stayed.
    if (moved.length === rest.length) rest.forEach((entry, i) => add(entry, moved[i]))
    else out.entries.push(...moved)
  }
  if (!out.entries.length && error) throw error
  return out
}
