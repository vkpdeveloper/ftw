// The phone's agent.screen answer as text an agent reads well. Pure: no Electron, no I/O.

/** One element from agent.screen (spec: Node). */
export interface ScreenNode {
  i: number
  cls: string
  text?: string
  desc?: string
  hint?: string
  id?: string
  /** [left, top, right, bottom] in screen pixels. */
  b: [number, number, number, number]
  click?: boolean
  long?: boolean
  edit?: boolean
  scroll?: boolean
  check?: boolean
  checked?: boolean
  sel?: boolean
  focus?: boolean
  dis?: boolean
  pw?: boolean
  depth: number
  parent?: number
}

export interface AgentScreen {
  pkg: string
  app: string
  activity?: string
  w: number
  h: number
  rotation?: number
  keyboard: boolean
  nodes: ScreenNode[]
  snap: number
}

/** The phone keeps at most this many elements. */
export const MAX_NODES = 600
/** Deeper nesting than this is drawn at this depth, so long lines stay readable. */
const MAX_INDENT = 12

const str = (value: unknown, max = 300): string | undefined => {
  if (typeof value !== 'string') return undefined
  const clean = value.replace(/\s+/g, ' ').trim()
  return clean ? clean.slice(0, max) : undefined
}
const num = (value: unknown): number | undefined => (typeof value === 'number' && Number.isFinite(value) ? value : undefined)
const flag = (value: unknown): true | undefined => (value === true ? true : undefined)

/** An agent.screen answer (or an act's `screen`), checked field by field; null when it isn't one. */
export function parseScreen(raw: unknown): AgentScreen | null {
  if (typeof raw !== 'object' || raw === null) return null
  const data = raw as Record<string, unknown>
  if (!Array.isArray(data.nodes)) return null
  const nodes: ScreenNode[] = []
  for (const item of data.nodes) {
    if (typeof item !== 'object' || item === null) continue
    const n = item as Record<string, unknown>
    const i = num(n.i)
    const b = Array.isArray(n.b) && n.b.length === 4 && n.b.every((v) => typeof v === 'number' && Number.isFinite(v)) ? (n.b as [number, number, number, number]) : null
    if (i === undefined || !b) continue
    const pw = flag(n.pw)
    nodes.push({
      i,
      cls: str(n.cls, 60) ?? 'View',
      text: pw ? undefined : str(n.text),
      desc: pw ? undefined : str(n.desc),
      hint: str(n.hint),
      id: str(n.id, 120),
      b,
      click: flag(n.click),
      long: flag(n.long),
      edit: flag(n.edit),
      scroll: flag(n.scroll),
      check: flag(n.check),
      checked: typeof n.checked === 'boolean' ? n.checked : undefined,
      sel: flag(n.sel),
      focus: flag(n.focus),
      dis: flag(n.dis),
      pw,
      depth: num(n.depth) ?? 0,
      parent: num(n.parent),
    })
  }
  return {
    pkg: str(data.pkg, 200) ?? '',
    app: str(data.app, 120) ?? '',
    activity: str(data.activity, 200),
    w: num(data.w) ?? 0,
    h: num(data.h) ?? 0,
    rotation: num(data.rotation),
    keyboard: data.keyboard === true,
    nodes,
    snap: num(data.snap) ?? 0,
  }
}

/** Where a tap on the element lands: the middle of its bounds. */
export function center(node: ScreenNode): [number, number] {
  const [l, t, r, b] = node.b
  return [Math.round((l + r) / 2), Math.round((t + b) / 2)]
}

const quoted = (text: string) => JSON.stringify(text)

/** What an element says, for a short mention such as `[12] Button "Send"`. */
export function nodeLabel(node: ScreenNode): string {
  const words = node.text ?? node.desc ?? node.hint ?? (node.id ? `id=${node.id}` : undefined)
  const said = words === undefined ? '' : words.startsWith('id=') ? ` ${words}` : ` ${quoted(words.length > 60 ? `${words.slice(0, 59)}…` : words)}`
  return `[${node.i}] ${node.cls}${said}`
}

function flags(node: ScreenNode): string[] {
  const out: string[] = []
  if (node.click) out.push('click')
  if (node.long) out.push('long')
  if (node.edit) out.push('edit')
  if (node.scroll) out.push('scroll')
  if (node.check || node.checked !== undefined) out.push(node.checked ? 'checked' : 'unchecked')
  if (node.sel) out.push('selected')
  if (node.focus) out.push('focused')
  if (node.dis) out.push('disabled')
  if (node.pw) out.push('password')
  return out
}

/** One element as a line: `[12] Button "Send" id=send_btn @540,2210 click`. */
export function nodeLine(node: ScreenNode, hideId = false): string {
  const parts = [`[${node.i}]`, node.cls]
  if (node.text) parts.push(quoted(node.text))
  if (node.desc && node.desc !== node.text) parts.push(`desc=${quoted(node.desc)}`)
  if (node.hint && node.hint !== node.text) parts.push(`hint=${quoted(node.hint)}`)
  if (node.id && !hideId) parts.push(`id=${node.id}`)
  const [x, y] = center(node)
  parts.push(`@${x},${y}`)
  if (node.scroll) parts.push(`box=${node.b.join(',')}`)
  parts.push(...flags(node))
  return parts.join(' ')
}

/** How deep each element sits among the elements listed, from their `parent` links. */
function levels(nodes: readonly ScreenNode[]): Map<number, number> {
  const byIndex = new Map(nodes.map((n) => [n.i, n]))
  const level = new Map<number, number>()
  const levelOf = (node: ScreenNode, seen: Set<number>): number => {
    const known = level.get(node.i)
    if (known !== undefined) return known
    const parent = node.parent === undefined ? undefined : byIndex.get(node.parent)
    seen.add(node.i)
    const depth = parent && !seen.has(parent.i) ? levelOf(parent, seen) + 1 : 0
    level.set(node.i, depth)
    return depth
  }
  for (const node of nodes) levelOf(node, new Set())
  return level
}

/** The header line: app, size, keyboard. */
export function screenHeader(screen: AgentScreen): string {
  const app = screen.app && screen.pkg ? `${screen.app} (${screen.pkg})` : screen.app || screen.pkg || 'unknown'
  const parts = [`App: ${app}`]
  if (screen.w && screen.h) parts.push(`${screen.w}×${screen.h}${screen.w > screen.h ? ' landscape' : ''}`)
  if (screen.keyboard) parts.push('keyboard open')
  parts.push(`${screen.nodes.length} element${screen.nodes.length === 1 ? '' : 's'}`)
  return parts.join(' · ')
}

/** Whether the list says too little to work from, as on games, maps, pictures and canvases. */
export function thinScreen(screen: AgentScreen): boolean {
  return screen.nodes.filter((n) => n.text || n.desc).length < 3
}

/** Ids worn by more than one element (every row of a list, say): they pick out nothing, so lines leave them out. */
function sharedIds(nodes: readonly ScreenNode[]): Set<string> {
  const seen = new Set<string>()
  const shared = new Set<string>()
  for (const node of nodes) {
    if (!node.id) continue
    if (seen.has(node.id)) shared.add(node.id)
    seen.add(node.id)
  }
  return shared
}

/** Each element's line, without indentation, by element number. */
export function screenLines(screen: AgentScreen): Map<number, string> {
  const shared = sharedIds(screen.nodes)
  return new Map(screen.nodes.map((node) => [node.i, nodeLine(node, !!node.id && shared.has(node.id))]))
}

/** The whole screen as text: a header, then one indented line per element. */
export function renderScreen(screen: AgentScreen): string {
  const lines = [screenHeader(screen)]
  if (screen.activity) lines.push(`Window: ${quoted(screen.activity)}`)
  const level = levels(screen.nodes)
  const text = screenLines(screen)
  for (const node of screen.nodes) lines.push(`${'  '.repeat(Math.min(level.get(node.i) ?? 0, MAX_INDENT))}${text.get(node.i)}`)
  if (!screen.nodes.length) lines.push('(nothing readable on screen)')
  if (screen.nodes.length >= MAX_NODES) lines.push(`(only the first ${MAX_NODES} elements are listed)`)
  if (thinScreen(screen)) lines.push('Little is readable here. If this is a game, map, picture, video or canvas, call screenshot and tap by coordinates.')
  return lines.join('\n')
}

const fold = (text: string) => text.normalize('NFKD').replace(/[̀-ͯ]/g, '').toLowerCase()

/**
 * Elements whose text, description, hint or id holds [query], case and accents
 * ignored: exact matches first, then ones that take a tap, then in reading order.
 */
export function findNodes(nodes: readonly ScreenNode[], query: string): ScreenNode[] {
  const want = fold(query.trim())
  if (!want) return []
  const fields = (n: ScreenNode) => [n.text, n.desc, n.hint, n.id].filter((v): v is string => !!v).map(fold)
  const rank = (n: ScreenNode) => (fields(n).some((f) => f === want) ? 0 : 2) + (n.click || n.long || n.edit ? 0 : 1)
  return nodes
    .map((node, order) => ({ node, order }))
    .filter(({ node }) => fields(node).some((f) => f.includes(want)))
    .sort((a, b) => rank(a.node) - rank(b.node) || a.order - b.order)
    .map(({ node }) => node)
}

/** Whether any element shows [query], for wait's until_text. */
export const screenHas = (screen: AgentScreen, query: string) => findNodes(screen.nodes, query).length > 0

/** A change list is sent in place of the whole screen while it stays under this share of the elements. */
const DIFF_SHARE = 0.4

/**
 * The screen after an action, told as what changed since [before] (the lines of the screen the agent last got)
 * when it is the same app and only a few elements changed; null when the whole screen should be sent.
 * Elements that keep their number and line are left out, so the agent's earlier view stays right for them.
 */
export function renderChanges(before: { pkg: string; lines: Map<number, string> } | undefined, screen: AgentScreen): string | null {
  if (!before || before.pkg !== screen.pkg || !screen.nodes.length) return null
  const now = screenLines(screen)
  const changed: string[] = []
  for (const [i, line] of now) if (before.lines.get(i) !== line) changed.push(`~ ${line}`)
  const gone = [...before.lines.keys()].filter((i) => !now.has(i))
  const count = changed.length + gone.length
  if (count > Math.max(3, Math.floor(screen.nodes.length * DIFF_SHARE))) return null
  const lines = [screenHeader(screen)]
  if (!count) {
    lines.push('Nothing on screen changed.')
    return lines.join('\n')
  }
  lines.push(`Changes only (${count} of ${screen.nodes.length}); every other element keeps its number and line:`)
  lines.push(...changed)
  if (gone.length) lines.push(`- gone: ${gone.map((i) => `[${i}]`).join(' ')}`)
  return lines.join('\n')
}
