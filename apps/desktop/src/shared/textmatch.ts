// Text matching shared by the notification history (main/historyindex.ts)
// and the bar's palette (shared/palette.ts). Pure, so the renderer can use it.

/**
 * Lowercase, compatibility forms folded and Latin accents dropped ("Café" is
 * "cafe"). Other scripts keep their marks, so Hindi words stay whole.
 */
export const fold = (text: string) => text.normalize('NFKD').replace(/[̀-ͯ]/g, '').toLowerCase()

const WORD = /[\p{L}\p{N}\p{M}]+/gu
export const HAS_LETTER = /\p{L}/u

/** The words of [text], folded. */
export function words(text: string): string[] {
  return fold(text).match(WORD) ?? []
}

/**
 * Optimal string alignment distance between [a] and the start of [b], at
 * most [max]: the smallest distance to b itself (whole) and to any prefix of
 * b at least as long as a less [max] (prefix). Over [max] comes back as max + 1.
 */
export function boundedDistance(a: string, b: string, max: number): { whole: number; prefix: number; prefixLen: number } {
  const n = a.length
  const m = Math.min(b.length, n + max)
  const over = max + 1
  // Three rows: two back for transpositions.
  let prev2 = new Array<number>(m + 1).fill(0)
  let prev = new Array<number>(m + 1)
  let cur = new Array<number>(m + 1)
  for (let j = 0; j <= m; j++) prev[j] = j
  for (let i = 1; i <= n; i++) {
    cur[0] = i
    let rowMin = cur[0]
    const ai = a.charCodeAt(i - 1)
    for (let j = 1; j <= m; j++) {
      const bj = b.charCodeAt(j - 1)
      const cost = ai === bj ? 0 : 1
      let v = Math.min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
      if (i > 1 && j > 1 && ai === b.charCodeAt(j - 2) && a.charCodeAt(i - 2) === bj) v = Math.min(v, prev2[j - 2] + 1)
      cur[j] = v
      if (v < rowMin) rowMin = v
    }
    if (rowMin > max) return { whole: over, prefix: over, prefixLen: 0 }
    ;[prev2, prev, cur] = [prev, cur, prev2]
  }
  // prev is row n now.
  const whole = b.length <= n + max ? prev[b.length] : over
  let prefix = over
  let prefixLen = 0
  for (let j = Math.max(1, n - max); j <= m; j++) {
    if (prev[j] < prefix) {
      prefix = prev[j]
      prefixLen = j
    }
  }
  return { whole: Math.min(whole, over), prefix: Math.min(prefix, over), prefixLen }
}
