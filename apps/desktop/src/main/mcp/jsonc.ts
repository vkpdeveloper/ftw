// Small edits to JSON and JSON-with-comments settings files that keep everything else as it was: comments, order, spacing.
// Parses into a tree of offsets, then splices text. Pure, so tests run it on any input.

export type JsonNode =
  | { kind: 'object'; start: number; end: number; props: JsonProp[] }
  | { kind: 'array'; start: number; end: number; items: JsonNode[] }
  | { kind: 'value'; start: number; end: number; value: unknown }

export interface JsonProp {
  key: string
  /** Where the key's opening quote is. */
  start: number
  value: JsonNode
  /** Where the comma after the value is, when one follows. */
  comma: number | null
}

export class JsoncError extends Error {}

/** Parses JSON with // and /* comments and trailing commas. Throws JsoncError on anything else. Null for an empty file. */
export function parseJsonc(text: string): JsonNode | null {
  let i = text.charCodeAt(0) === 0xfeff ? 1 : 0
  const fail = (what: string): never => {
    throw new JsoncError(`${what} at ${i}`)
  }
  const skip = () => {
    for (;;) {
      const c = text[i]
      if (c === ' ' || c === '\t' || c === '\n' || c === '\r') i++
      else if (c === '/' && text[i + 1] === '/') {
        while (i < text.length && text[i] !== '\n') i++
      } else if (c === '/' && text[i + 1] === '*') {
        const close = text.indexOf('*/', i + 2)
        if (close < 0) fail('Unclosed comment')
        i = close + 2
      } else return
    }
  }
  const string = (): string => {
    const start = i
    i++
    while (i < text.length) {
      const c = text[i]
      if (c === '\\') i += 2
      else if (c === '"') {
        i++
        try {
          return JSON.parse(text.slice(start, i)) as string
        } catch {
          return fail('Bad string')
        }
      } else if (c === '\n') fail('Line break in string')
      else i++
    }
    return fail('Unclosed string')
  }
  const value = (depth: number): JsonNode => {
    if (depth > 200) fail('Too deep')
    skip()
    const start = i
    const c = text[i]
    if (c === '{') {
      i++
      const props: JsonProp[] = []
      for (;;) {
        skip()
        if (text[i] === '}') {
          i++
          return { kind: 'object', start, end: i, props }
        }
        if (text[i] !== '"') fail('Expected a key')
        const keyStart = i
        const key = string()
        skip()
        if (text[i] !== ':') fail('Expected :')
        i++
        const node = value(depth + 1)
        skip()
        let comma: number | null = null
        if (text[i] === ',') {
          comma = i
          i++
        } else if (text[i] !== '}') fail('Expected , or }')
        props.push({ key, start: keyStart, value: node, comma })
      }
    }
    if (c === '[') {
      i++
      const items: JsonNode[] = []
      for (;;) {
        skip()
        if (text[i] === ']') {
          i++
          return { kind: 'array', start, end: i, items }
        }
        items.push(value(depth + 1))
        skip()
        if (text[i] === ',') i++
        else if (text[i] !== ']') fail('Expected , or ]')
      }
    }
    if (c === '"') {
      const parsed = string()
      return { kind: 'value', start, end: i, value: parsed }
    }
    const word = /^(?:true|false|null|-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?)/.exec(text.slice(i, i + 400))
    if (!word) return fail('Unexpected character')
    i += word[0].length
    return { kind: 'value', start, end: i, value: JSON.parse(word[0]) as unknown }
  }
  skip()
  if (i >= text.length) return null
  const root = value(0)
  skip()
  if (i < text.length) fail('Text after the end')
  return root
}

/** The plain value of a node, comments dropped. */
export function nodeValue(node: JsonNode): unknown {
  if (node.kind === 'value') return node.value
  if (node.kind === 'array') return node.items.map(nodeValue)
  const out: Record<string, unknown> = {}
  for (const prop of node.props) out[prop.key] = nodeValue(prop.value)
  return out
}

/** The last property with this key, as JSON parsers keep the last one. */
const propOf = (node: JsonNode, key: string): JsonProp | undefined => (node.kind === 'object' ? node.props.filter((p) => p.key === key).pop() : undefined)

export function getAt(text: string, path: readonly string[]): unknown {
  let node = parseJsonc(text)
  for (const key of path) {
    if (!node) return undefined
    node = propOf(node, key)?.value ?? null
  }
  return node ? nodeValue(node) : undefined
}

export function hasAt(text: string, path: readonly string[]): boolean {
  return getAt(text, path) !== undefined
}

/** The file's indent: the first indented line's spaces or tab, else two spaces. */
function indentUnit(text: string): string {
  const match = /\n([ \t]+)["}\]]/.exec(text)
  if (!match) return '  '
  return match[1].startsWith('\t') ? '\t' : match[1]
}

/** The whitespace before [offset] on its line, when only whitespace is there. */
function lineIndent(text: string, offset: number): string | null {
  const lineStart = text.lastIndexOf('\n', offset - 1) + 1
  const before = text.slice(lineStart, offset)
  return /^[ \t]*$/.test(before) ? before : null
}

const newline = (text: string) => (text.includes('\r\n') ? '\r\n' : '\n')

/** JSON text of [value], its later lines indented by [base]. */
function render(value: unknown, unit: string, base: string, eol: string): string {
  return JSON.stringify(value, null, unit).split('\n').join(eol + base)
}

const nest = (path: readonly string[], value: unknown): unknown => path.reduceRight<unknown>((inner, key) => ({ [key]: inner }), value)

/** Sets [path] to [value], adding the objects on the way, and leaves the rest of the text exactly as it was. */
export function setAt(text: string, path: readonly string[], value: unknown): string {
  if (path.length === 0) throw new JsoncError('Empty path')
  const root = parseJsonc(text)
  const eol = newline(text)
  const unit = indentUnit(text)
  if (!root) {
    const lead = text.charCodeAt(0) === 0xfeff ? '﻿' : ''
    return lead + render(nest(path, value), unit, '', eol) + eol
  }
  if (root.kind !== 'object') throw new JsoncError('The file is not an object')
  let node: JsonNode = root
  let depth = 0
  for (;;) {
    const key = path[depth]
    const prop = propOf(node, key)
    if (!prop) return insertProp(text, node as Extract<JsonNode, { kind: 'object' }>, key, nest(path.slice(depth + 1), value), unit, eol)
    if (depth === path.length - 1 || prop.value.kind !== 'object') {
      const replacement = depth === path.length - 1 ? value : nest(path.slice(depth + 1), value)
      const base = lineIndent(text, prop.start) ?? ''
      return text.slice(0, prop.value.start) + render(replacement, unit, base, eol) + text.slice(prop.value.end)
    }
    node = prop.value
    depth++
  }
}

function insertProp(text: string, object: Extract<JsonNode, { kind: 'object' }>, key: string, value: unknown, unit: string, eol: string): string {
  const objectIndent = lineIndent(text, object.start) ?? ''
  const last = object.props[object.props.length - 1]
  if (last) {
    const indent = lineIndent(text, last.start) ?? objectIndent + unit
    const at = last.value.end
    return text.slice(0, at) + `,${eol}${indent}${JSON.stringify(key)}: ${render(value, unit, indent, eol)}` + text.slice(at)
  }
  const indent = objectIndent + unit
  const inside = text.slice(object.start + 1, object.end - 1)
  const entry = `${eol}${indent}${JSON.stringify(key)}: ${render(value, unit, indent, eol)}`
  // An empty object loses its inner spaces; one holding only comments keeps them after the new entry.
  if (/^\s*$/.test(inside)) return text.slice(0, object.start + 1) + entry + eol + objectIndent + text.slice(object.end - 1)
  return text.slice(0, object.start + 1) + entry + text.slice(object.start + 1)
}

/** Takes [path] out, with its comma and its line, and leaves the rest as it was. The same text when it isn't there. */
export function removeAt(text: string, path: readonly string[]): string {
  if (path.length === 0) return text
  let out = text
  // Every copy of the key goes, one at a time, parsing again after each.
  for (let guard = 0; guard < 100; guard++) {
    let node = parseJsonc(out)
    for (const key of path.slice(0, -1)) node = node ? (propOf(node, key)?.value ?? null) : null
    if (!node || node.kind !== 'object') return out
    const props = node.props
    const index = props.map((p) => p.key).lastIndexOf(path[path.length - 1])
    if (index < 0) return out
    out = removeProp(out, props, index)
  }
  return out
}

function removeProp(text: string, props: JsonProp[], index: number): string {
  const prop = props[index]
  const isLast = index === props.length - 1
  const before = index > 0 ? props[index - 1] : null
  // On one line, the last one goes from the comma before it: {"a": 1, "b": 2} becomes {"a": 1}.
  if (isLast && prop.comma === null && before?.comma != null && lineIndent(text, prop.start) === null) {
    return text.slice(0, before.comma) + text.slice(prop.value.end)
  }
  let start = prop.start
  const indent = lineIndent(text, start)
  if (indent !== null) start -= indent.length
  let end = prop.comma !== null ? prop.comma + 1 : prop.value.end
  // The rest of its line goes too, when nothing but spaces is left on it.
  const rest = /^[ \t]*(\r?\n)/.exec(text.slice(end))
  if (rest && indent !== null) end += rest[0].length
  else if (indent === null) {
    const spaces = /^[ \t]*/.exec(text.slice(end))
    end += spaces ? spaces[0].length : 0
  }
  let out = text.slice(0, start) + text.slice(end)
  // The last one leaves the comma before it hanging: take it out unless the file kept a trailing comma.
  if (isLast && prop.comma === null && before && before.comma !== null) out = out.slice(0, before.comma) + out.slice(before.comma + 1)
  return out
}
