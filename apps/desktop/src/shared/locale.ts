/**
 * A locale tag that Intl takes, or undefined for the runtime's own default.
 *
 * Systems hand out tags Intl rejects: macOS gives ICU tags like "en-US@rg=inzzzz" when the
 * region differs from the language's, and POSIX gives "en_IN.UTF-8". Intl throws a RangeError
 * on those, so every system locale goes through here before it reaches an Intl constructor.
 */
export function safeLocale(tag: string | null | undefined): string | undefined {
  if (typeof tag !== 'string') return undefined
  // "@rg=inzzzz" (ICU keywords) and ".UTF-8" (POSIX codeset) come after the language itself.
  const base = tag.trim().split(/[@.]/)[0].replace(/_/g, '-')
  if (!base || base === 'C' || base === 'POSIX') return undefined
  try {
    const [canonical] = Intl.getCanonicalLocales(base)
    return canonical || undefined
  } catch {
    return undefined
  }
}
