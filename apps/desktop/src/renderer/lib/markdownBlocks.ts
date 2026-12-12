// Only where a blank line ends every open block for sure: the next line starts at
// the margin and cannot continue a list, and no fence is open. A definition or a
// raw HTML block anywhere can reach across blank lines, so then nothing is split.
const NEEDS_WHOLE = /\[[^\]\n]*\]:|^[ >]*</m
const FENCE = /^ {0,3}(`{3,}|~{3,})/
const LIST_ITEM = /^([*+-]|\d{1,9}[.)])(\s|$)/

/**
 * Markdown split into parts that parse alone exactly as they do together, so an
 * answer still streaming in parses only its last part again. Joined, the parts
 * are the text.
 */
export function markdownBlocks(text: string): string[] {
  if (NEEDS_WHOLE.test(text)) return [text]
  const lines = text.split('\n')
  const parts: string[] = []
  let start = 0
  let fence: string | null = null
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i]
    if (fence) {
      const close = line.match(FENCE)?.[1]
      if (close && close[0] === fence[0] && close.length >= fence.length && line.trim() === close) fence = null
      continue
    }
    const open = line.match(FENCE)?.[1]
    if (open) {
      fence = open
      continue
    }
    const next = lines[i + 1]
    if (line.trim() === '' && i > start && next !== undefined && /^\S/.test(next) && !LIST_ITEM.test(next)) {
      parts.push(`${lines.slice(start, i + 1).join('\n')}\n`)
      start = i + 1
    }
  }
  parts.push(lines.slice(start).join('\n'))
  return parts
}
