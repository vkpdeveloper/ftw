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
  /** A range's [min, max, current], for sliders, wheels and progress. */
  rng?: [number, number, number]
  /** A number wheel or picker: set_value sets it in one call. */
  pick?: boolean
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
const MAX_INDENT = 8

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
    const rng = Array.isArray(n.rng) && n.rng.length === 3 && n.rng.every((v) => typeof v === 'number' && Number.isFinite(v)) ? (n.rng as [number, number, number]) : undefined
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
      rng,
      pick: flag(n.pick),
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

const quoted = (text: string) => JSON.stringify(text)

/** What an element says, for a short mention such as `[12] Button "Send"`; [fallback] stands in when it says nothing itself (a row's first words). */
export function nodeLabel(node: ScreenNode, fallback?: string): string {
  const words = node.text ?? node.desc ?? node.hint ?? fallback ?? (node.id ? `id=${node.id}` : undefined)
  const said = words === undefined ? '' : words.startsWith('id=') ? ` ${words}` : ` ${quoted(words.length > 60 ? `${words.slice(0, 59)}…` : words)}`
  return `[${node.i}] ${node.cls}${said}`
}

function flags(node: ScreenNode): string[] {
  const out: string[] = []
  if (node.click) out.push('click')
  if (node.long) out.push('long')
  if (node.edit) out.push('edit')
  if (node.scroll) out.push('scroll')
  if (node.check || node.checked !== undefined) out.push(node.checked ? 'on' : 'off')
  if (node.sel) out.push('selected')
  if (node.focus) out.push('focused')
  if (node.dis) out.push('disabled')
  if (node.pw) out.push('password')
  if (node.pick) out.push('picker')
  return out
}

/**
 * A range's number in the fewest digits that still read back as the phone's value: 14, 0.5, 12.3456, 0.001231.
 * The phone sends 32-bit floats, so at most 9 digits; two different values never print the same.
 */
const amount = (value: number) => {
  if (Number.isInteger(value) || !Number.isFinite(value)) return String(value)
  const exact = Math.fround(value)
  for (let digits = 1; digits <= 9; digits++) {
    const short = Number(value.toPrecision(digits))
    if (Math.fround(short) === exact) return String(short)
  }
  return String(value)
}

/** Sliders and seek bars: a swipe moves them, so their box is shown like a list's. */
const isSlider = (node: ScreenNode) => /SeekBar|Slider|RatingBar/.test(node.cls)

/** Whether the line can leave the class out: plain text, or a row whose words follow. */
const plainClass = (node: ScreenNode, merged: boolean) => node.cls === 'TextView' || (merged && /(Layout|View|ViewGroup)$/.test(node.cls))

/**
 * One element as a line: `[12] ImageButton desc="Send" click`, or a tappable
 * row with its words: `[7] "Mom" · "See you at 3" click`. An id shows only on
 * an element that says nothing else; a list or slider shows its box, for swipes.
 */
export function nodeLine(node: ScreenNode, hideId = false, words: readonly string[] = []): string {
  const parts = [`[${node.i}]`]
  if (!plainClass(node, words.length > 0)) parts.push(node.cls)
  if (node.text) parts.push(quoted(node.text))
  if (node.desc && node.desc !== node.text) parts.push(`desc=${quoted(node.desc)}`)
  if (node.hint && node.hint !== node.text) parts.push(`hint=${quoted(node.hint)}`)
  if (node.id && !hideId && !node.text && !node.desc && !node.hint && !words.length) parts.push(`id=${node.id}`)
  if (words.length) parts.push(words.map(quoted).join(' · '))
  if (node.rng) parts.push(`value=${amount(node.rng[2])} (${amount(node.rng[0])}..${amount(node.rng[1])})`)
  if (node.scroll || isSlider(node)) parts.push(`box=${node.b.join(',')}`)
  parts.push(...flags(node))
  return parts.join(' ')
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

/** Children by parent number, in reading order. */
function childrenOf(nodes: readonly ScreenNode[]): Map<number, ScreenNode[]> {
  const kids = new Map<number, ScreenNode[]>()
  for (const node of nodes) {
    if (node.parent === undefined || node.parent === node.i) continue
    const list = kids.get(node.parent)
    if (list) list.push(node)
    else kids.set(node.parent, [node])
  }
  return kids
}

/**
 * A child whose words belong on its tappable parent's line: plain text with nothing of its own to do and nothing inside,
 * whose focus or disabled state, if any, the parent's line already shows (else it keeps a line, so the state and its changes show).
 */
const mergeable = (child: ScreenNode, parent: ScreenNode, kids: Map<number, ScreenNode[]>) =>
  !child.click &&
  !child.long &&
  !child.edit &&
  !child.scroll &&
  !child.check &&
  child.checked === undefined &&
  !child.sel &&
  !child.rng &&
  !child.pick &&
  (!child.focus || !!parent.focus) &&
  (!child.dis || !!parent.dis) &&
  !isSlider(child) &&
  !!(child.text || child.desc) &&
  !kids.get(child.i)?.length

/** A merged child's words: its text, and its description too when that says more. */
function childWords(child: ScreenNode): string[] {
  if (!child.text) return [child.desc!]
  if (!child.desc || child.text.includes(child.desc)) return [child.text]
  if (child.desc.includes(child.text)) return [child.desc]
  return [child.text, child.desc]
}

/**
 * Each listed element's line, without indentation, by element number. A
 * tappable container takes its plain text children's words, and they get no
 * line of their own (their numbers still work); elements with nothing to say
 * or do are left out, unless [all].
 */
export function screenLines(screen: AgentScreen, all = false): Map<number, string> {
  const shared = sharedIds(screen.nodes)
  const kids = childrenOf(screen.nodes)
  const merged = new Set<number>()
  const lines = new Map<number, string>()
  for (const node of screen.nodes) {
    if (merged.has(node.i)) continue
    const words: string[] = []
    if (node.click) {
      for (const child of kids.get(node.i) ?? []) {
        if (!mergeable(child, node, kids)) continue
        words.push(...childWords(child))
        merged.add(child.i)
      }
    }
    const says = node.text || node.desc || node.hint || words.length
    const does = node.click || node.long || node.edit || node.scroll || node.check || node.checked !== undefined || node.rng || node.pick
    if (!says && !does && !all) continue
    lines.set(node.i, nodeLine(node, !!node.id && shared.has(node.id), words))
  }
  return lines
}

/** The first words a row shows for element [i], when it has none itself: its plain text children's. */
export function rowWords(nodes: readonly ScreenNode[], i: number): string | undefined {
  for (const node of nodes) if (node.parent === i && node.i !== i && !node.click && (node.text || node.desc)) return node.text ?? node.desc
  return undefined
}

/** How many listed elements each one sits inside, from their `parent` links. */
function levels(nodes: readonly ScreenNode[], shown: ReadonlyMap<number, string>): Map<number, number> {
  const byIndex = new Map(nodes.map((n) => [n.i, n]))
  const level = new Map<number, number>()
  const up = (node: ScreenNode) => (node.parent === undefined ? undefined : byIndex.get(node.parent))
  for (const node of nodes) {
    if (!shown.has(node.i)) continue
    let depth = 0
    const seen = new Set([node.i])
    for (let at = up(node); at && !seen.has(at.i); at = up(at)) {
      seen.add(at.i)
      if (shown.has(at.i)) depth++
    }
    level.set(node.i, depth)
  }
  return level
}

/** The whole screen as text: a header, then one indented line per element worth a line. */
export function renderScreen(screen: AgentScreen, all = false): string {
  const lines = [screenHeader(screen)]
  if (screen.activity) lines.push(`Window: ${quoted(screen.activity)}`)
  const text = screenLines(screen, all)
  const level = levels(screen.nodes, text)
  for (const [i, line] of text) lines.push(`${' '.repeat(Math.min(level.get(i) ?? 0, MAX_INDENT))}${line}`)
  if (!screen.nodes.length) lines.push('(nothing readable on screen)')
  if (screen.nodes.length >= MAX_NODES) lines.push(`(only the first ${MAX_NODES} elements are listed)`)
  if (thinScreen(screen)) lines.push('Little is readable here. If this is a game, map, picture, video or canvas, call screenshot and tap by coordinates.')
  return lines.join('\n')
}

/** Most characters [screenText] gives by default. */
export const TEXT_MAX = 3000

/**
 * The screen as its words only, in reading order: one line per element that
 * shows text (or, failing that, a description), repeats next to each other
 * dropped, no element numbers or kinds. Far smaller than [renderScreen], for
 * checking what a screen says. Passwords are never in it. At most [max]
 * characters after the header line.
 */
export function screenText(screen: AgentScreen, max = TEXT_MAX): string {
  const app = screen.app && screen.pkg ? `${screen.app} (${screen.pkg})` : screen.app || screen.pkg || 'unknown'
  const head = `App: ${app}${screen.keyboard ? ' · keyboard open' : ''} · words only`
  const lines: string[] = []
  let size = 0
  let cut = false
  for (const node of screen.nodes) {
    if (node.pw) continue
    const words = (node.text || node.desc || '').replace(/\s+/g, ' ').trim()
    if (!words || words === lines[lines.length - 1]) continue
    if (size + words.length > max) {
      cut = true
      break
    }
    lines.push(words)
    size += words.length + 1
  }
  if (!lines.length) lines.push('(no words on screen)')
  if (cut) lines.push('(more below; read_screen shows it all)')
  return [head, ...lines].join('\n')
}

/** [text] with case and accents folded away, for matching words. */
export const fold = (text: string) => text.normalize('NFKD').replace(/[̀-ͯ]/g, '').toLowerCase()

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
