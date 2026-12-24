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
  let same = keys.length === Object.keys(a).length && (!Array.isArray(next) || (prev as unknown[]).length === (next as unknown[]).length)
  let out: Record<string, unknown> | null = null
  for (let i = 0; i < keys.length; i++) {
    const key = keys[i]
    const value = share(a[key], b[key])
    if (value !== a[key]) same = false
    if (!same && !out) {
      out = Array.isArray(next) ? (new Array((next as unknown[]).length) as unknown as Record<string, unknown>) : {}
      for (let j = 0; j < i; j++) out[keys[j]] = a[keys[j]]
    }
    if (out) out[key] = value
  }
  return same ? prev : ((out ?? next) as T)
}
