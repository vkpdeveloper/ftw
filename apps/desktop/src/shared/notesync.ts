import type { SyncItem, SyncKind } from './protocol'

/**
 * What this computer already has of a phone's notes, `{id: rev}`, for
 * `sync.list`'s `known`. Null when nothing is worth naming (an older phone
 * sends no `rev`), so the request stays as it always was.
 */
export function knownNotes(cached: readonly SyncItem[] | undefined): Record<string, string> | null {
  const known: Record<string, string> = {}
  let any = false
  for (const item of cached ?? []) {
    if (typeof item.rev === 'string' && item.rev && typeof item.text === 'string') {
      known[item.id] = item.rev
      any = true
    }
  }
  return any ? known : null
}

/**
 * The phone's list with the words of the notes it left out (unchanged since
 * [cached]) put back. The list is still the whole list, so a note missing
 * from it is gone, and a phone that ignores `known` replaces the cache as
 * before. Null when a note came without words this computer doesn't have.
 */
export function mergeNotes(cached: readonly SyncItem[] | undefined, incoming: readonly SyncItem[]): SyncItem[] | null {
  const byId = new Map((cached ?? []).map((item) => [item.id, item]))
  const merged: SyncItem[] = []
  for (const item of incoming) {
    if (typeof item.text === 'string') {
      merged.push(item)
      continue
    }
    const kept = byId.get(item.id)
    if (!kept || typeof kept.text !== 'string' || typeof item.rev !== 'string' || kept.rev !== item.rev) return null
    merged.push({ ...item, text: kept.text })
  }
  return merged
}

const itemsOf = (reply: Record<string, unknown> | undefined): SyncItem[] | null =>
  reply && Array.isArray(reply.items)
    ? (reply.items as unknown[]).filter((i): i is SyncItem => !!i && typeof i === 'object' && typeof (i as SyncItem).id === 'string')
    : null

/**
 * One kind's items from the phone. For notes it names what [cached] already
 * holds, so the phone sends only the words that changed, and asks for the
 * whole list again if the answer can't be put together.
 */
export async function listSync(
  request: (params: { kind: SyncKind; known?: Record<string, string> }) => Promise<Record<string, unknown> | undefined>,
  kind: SyncKind,
  cached: readonly SyncItem[] | undefined,
): Promise<SyncItem[] | null> {
  const known = kind === 'notes' ? knownNotes(cached) : null
  if (!known) return itemsOf(await request({ kind }))
  const items = itemsOf(await request({ kind, known }))
  if (!items) return null
  return mergeNotes(cached, items) ?? itemsOf(await request({ kind }))
}
