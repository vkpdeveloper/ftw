// CalmOS's own block in TOML (Codex) and YAML (Goose) settings files, added, replaced or taken out as text.
// No parser: only our block's lines change, every other line stays byte for byte. Anything we can't edit safely throws.

export class BlockError extends Error {}

const eolOf = (text: string) => (text.includes('\r\n') ? '\r\n' : '\n')
const linesOf = (text: string) => text.replace(/\r\n/g, '\n').split('\n')

// ---- TOML ----------------------------------------------------------------

const TOML_HEADER = /^\s*\[(?!\[)\s*([^\]]*?)\s*\]\s*(#.*)?$/
const tomlKey = (raw: string) => raw.replace(/^"(.*)"$/, '$1').replace(/^'(.*)'$/, '$1')

/** The dotted name of a table header line, quotes dropped: [mcp_servers."calmos"] is mcp_servers.calmos. Null for other lines. */
function tomlTable(line: string): string[] | null {
  const match = TOML_HEADER.exec(line)
  if (!match) return null
  return match[1].split('.').map((part) => tomlKey(part.trim()))
}

const isArrayTableLine = (line: string) => /^\s*\[\[/.test(line)
const isHeaderLine = (line: string) => tomlTable(line) !== null || isArrayTableLine(line)

/** Where [mcp_servers.<name>] and its own sub tables are, as line ranges. */
function tomlRanges(lines: string[], name: string): Array<[number, number]> {
  const ranges: Array<[number, number]> = []
  // The empty piece after a final line break stays, so the file keeps ending with one.
  const limit = lines.length > 0 && lines[lines.length - 1] === '' ? lines.length - 1 : lines.length
  for (let i = 0; i < limit; i++) {
    const table = tomlTable(lines[i])
    if (!table || table.length < 2 || table[0] !== 'mcp_servers' || table[1] !== name) continue
    let end = i + 1
    while (end < limit && !isHeaderLine(lines[end])) end++
    ranges.push([i, end])
    i = end - 1
  }
  return ranges
}

/** Ways to define the server that a line edit can't take apart: dotted keys, inline tables. */
function tomlUnsafe(lines: string[], name: string): boolean {
  const quoted = `(?:${name}|"${name}"|'${name}')`
  let table: string[] = []
  for (const line of lines) {
    const header = tomlTable(line)
    if (header) {
      table = header
      continue
    }
    if (isArrayTableLine(line)) {
      table = ['[[array]]']
      continue
    }
    if (table.length === 0 && new RegExp(`^\\s*mcp_servers\\s*(=|\\.\\s*${quoted}\\s*[.=])`).test(line)) return true
    if (table.length === 1 && table[0] === 'mcp_servers' && new RegExp(`^\\s*${quoted}\\s*[.=]`).test(line)) return true
  }
  return false
}

export function tomlHas(text: string, name: string): boolean {
  const lines = linesOf(text)
  return tomlRanges(lines, name).length > 0 || tomlUnsafe(lines, name)
}

/** The text without [mcp_servers.<name>] (and its sub tables). Throws when it is defined in a way a line edit can't take out. */
export function tomlRemove(text: string, name: string): string {
  const eol = eolOf(text)
  const lines = linesOf(text)
  if (tomlUnsafe(lines, name)) throw new BlockError(`mcp_servers.${name} is written in a form CalmOS doesn't edit`)
  const ranges = tomlRanges(lines, name)
  if (ranges.length === 0) return text
  const keep: string[] = []
  let at = 0
  for (const [start, end] of ranges) {
    keep.push(...lines.slice(at, start))
    at = end
    // Where the block was, two blank lines meet: keep one.
    const next = lines[at]
    if (next !== undefined && next.trim() === '' && (keep.length === 0 || keep[keep.length - 1].trim() === '')) at++
  }
  keep.push(...lines.slice(at))
  return keep.join(eol)
}

/** The text with [block] as the only [mcp_servers.<name>], at the end of the file. */
export function tomlUpsert(text: string, name: string, block: string): string {
  const eol = eolOf(text)
  let body = tomlRemove(text, name).replace(/\s+$/, '')
  if (body.length > 0) body += eol + eol
  return body + block.replace(/\n/g, eol).replace(/\s+$/, '') + eol
}

// ---- YAML ----------------------------------------------------------------

const indentOf = (line: string) => /^ */.exec(line)?.[0].length ?? 0
const isQuiet = (line: string) => line.trim() === '' || line.trim().startsWith('#')

interface YamlParent {
  line: number
  /** Last line of the parent's block, exclusive. */
  end: number
  /** The children's indent, null when it has none yet. */
  childIndent: number | null
}

function yamlParent(lines: string[], parent: string): YamlParent | null {
  const head = new RegExp(`^${parent}\\s*:(.*)$`)
  for (let i = 0; i < lines.length; i++) {
    const match = head.exec(lines[i])
    if (!match) continue
    const after = match[1].replace(/\s+#.*$/, '').trim()
    if (after === '{}' || after === '~' || after === 'null') {
      lines[i] = `${parent}:`
    } else if (after !== '') throw new BlockError(`${parent} is written in a form CalmOS doesn't edit`)
    let end = i + 1
    let childIndent: number | null = null
    while (end < lines.length && (isQuiet(lines[end]) || indentOf(lines[end]) > 0)) {
      if (!isQuiet(lines[end])) {
        if (lines[end].includes('\t') && /^\s*\t/.test(lines[end])) throw new BlockError('Tabs in YAML indentation')
        if (childIndent === null) childIndent = indentOf(lines[end])
        if (lines[end].trimStart().startsWith('- ') && indentOf(lines[end]) === childIndent) throw new BlockError(`${parent} is a list, not a map`)
      }
      end++
    }
    // Trailing blank lines and comments after the block belong to whatever follows.
    while (end > i + 1 && isQuiet(lines[end - 1])) end--
    return { line: i, end, childIndent }
  }
  return null
}

function yamlChild(lines: string[], parent: YamlParent, child: string): [number, number] | null {
  if (parent.childIndent === null) return null
  const pad = ' '.repeat(parent.childIndent)
  const head = new RegExp(`^${pad}(?:${child}|"${child}"|'${child}')\\s*:`)
  for (let i = parent.line + 1; i < parent.end; i++) {
    if (!head.test(lines[i])) continue
    let end = i + 1
    while (end < parent.end && (isQuiet(lines[end]) || indentOf(lines[end]) > parent.childIndent)) end++
    while (end > i + 1 && isQuiet(lines[end - 1])) end--
    return [i, end]
  }
  return null
}

export function yamlHas(text: string, parent: string, child: string): boolean {
  const lines = linesOf(text)
  const found = yamlParent(lines, parent)
  return found !== null && yamlChild(lines, found, child) !== null
}

/** The text without [child] under the top level [parent] map. */
export function yamlRemove(text: string, parent: string, child: string): string {
  const lines = linesOf(text)
  const found = yamlParent(lines, parent)
  const range = found ? yamlChild(lines, found, child) : null
  if (!range) return text
  lines.splice(range[0], range[1] - range[0])
  return lines.join(eolOf(text))
}

/** The text with [child] under [parent] replaced by, or set to, the lines [block] makes at the children's indent. */
export function yamlUpsert(text: string, parent: string, child: string, block: (indent: number) => string[]): string {
  const eol = eolOf(text)
  const lines = linesOf(text)
  const found = yamlParent(lines, parent)
  if (!found) {
    while (lines.length > 0 && lines[lines.length - 1].trim() === '') lines.pop()
    return [...lines, `${parent}:`, ...block(2), ''].join(eol)
  }
  const fresh = block(found.childIndent ?? 2)
  const range = yamlChild(lines, found, child)
  if (range) lines.splice(range[0], range[1] - range[0], ...fresh)
  else lines.splice(found.line + 1, 0, ...fresh)
  return lines.join(eol)
}
