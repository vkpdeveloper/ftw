/**
 * [next] with every part that equals [prev]'s swapped for prev's, so parts
 * that did not change keep their identity: memoized work and selectors stay
 * put, and a snapshot with no change at all comes back as [prev].
 */
export function share<T>(prev: T, next: T): T {
  if (Object.is(prev, next)) return prev
  if (typeof prev !== 'object' || typeof next !== 'object' || !prev || !next || Array.isArray(prev) !== Array.isArray(next)) return next
  const a = prev as Record<string, unknown>
  const b = next as Record<string, unknown>
  const keys = Object.keys(b)
  let same = keys.length === Object.keys(a).length
  const out: Record<string, unknown> = Array.isArray(next) ? ([] as unknown as Record<string, unknown>) : {}
  for (const key of keys) {
    out[key] = share(a[key], b[key])
    if (out[key] !== a[key]) same = false
  }
  return same ? prev : (out as T)
}
