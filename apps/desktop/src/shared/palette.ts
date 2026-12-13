// The bar's palette: one flat index of rows (commands, phone apps, pages,
// answers, notes, chats and more), matched and ranked on every keystroke in
// the bar window itself, so typing never waits on the main process or the
// phone. Pure, so tests and the benchmark use it as the bar does.
//
// Rows come from providers. A provider lists rows that only change when the
// data behind them does (the index is built from those, off the keystroke
// path); a query provider makes rows from the typed text itself (a sum, "deep
// 50 the report"), and must stay cheap. Later rows (contacts, files, texts,
// calls) are new providers; nothing here needs to change for them.

import { fold, HAS_LETTER, words } from './textmatch'

/** What a row is; each kind weighs differently in the ranking. */
export type PaletteKind =
  | 'calc'
  | 'command'
  | 'app'
  | 'page'
  | 'answer'
  | 'contact'
  | 'call'
  | 'notification'
  | 'text'
  | 'note'
  | 'chat'
  | 'file'
  | 'photo'

/** Commands and apps first, then contacts and answers, then things found in the phone's data. */
export const KIND_WEIGHT: Record<PaletteKind, number> = {
  calc: 1,
  command: 1,
  app: 1,
  page: 0.95,
  answer: 0.9,
  contact: 0.9,
  call: 0.7,
  notification: 0.6,
  text: 0.6,
  note: 0.6,
  chat: 0.6,
  file: 0.5,
  photo: 0.5,
}

/** How well a typed word matches a row's word, as the notification history scores it. */
export const MATCH = { exact: 1, prefix: 0.75, initials: 0.7, typo1: 0.5, typo2: 0.35, typo1Prefix: 0.4, typo2Prefix: 0.3 } as const

export interface PaletteEntry<D = unknown> {
  /**
   * Stays the same across runs ("cmd:ring", "app:com.example"), so picks and
   * pins find it again. Rows made from the typed text start with "q:" and are
   * never remembered.
   */
  id: string
  kind: PaletteKind
  title: string
  /** The second line. */
  detail?: string
  /** More words that find the row: other names, the app's name. */
  keywords?: string
  /** Needs the phone: sinks below the rest and shows "phone away" while it is away. */
  onPhone: boolean
  /** What Tab puts in the field. */
  fill?: string
  /** A query provider's own score, for rows made from the text; the index scores the rest. */
  score?: number
  /** Lifts the row above others that match as well (a starred contact); 1 when left out. */
  boost?: number
  data: D
}

export interface PaletteProvider<D> {
  id: string
  entries(): PaletteEntry<D>[]
}

export interface QueryProvider<D> {
  id: string
  /** Rows for [text]; called on every keystroke, so it must not touch disk, IPC or the network. */
  rows(text: string): PaletteEntry<D>[]
}

// ---- memory: picks, pins, hidden rows, recent runs ----------------------

/** How often a row was picked, and when last. */
export interface Pick {
  n: number
  at: number
}

/**
 * What the bar remembers, on this computer only (userData/bar.json): which
 * row was run for which typed prefix, and overall; pins, hidden rows, the
 * last runs. Never the text itself beyond the prefix a row was picked for.
 */
export interface PaletteMemory {
  picks: Record<string, Record<string, Pick>>
  all: Record<string, Pick & { hours?: number[] }>
  pins: string[]
  hidden: string[]
  recent: { id: string; at: number }[]
}

export const emptyMemory = (): PaletteMemory => ({ picks: {}, all: {}, pins: [], hidden: [], recent: [] })

/** Picks fade by half every two weeks. */
const HALF_LIFE_MS = 14 * 24 * 60 * 60_000
/** Entries not picked for this long are dropped. */
export const MEMORY_KEEP_MS = 90 * 24 * 60 * 60_000
/** Picked this many times for one prefix, a row comes first for it. */
export const PIN_PICKS = 3
const MAX_RECENT = 8
const MAX_PREFIXES = 400
const PREFIX_MAX_LEN = 32

/** The typed text as picks are kept: folded, spaces squeezed, cut short. */
export const prefixKey = (text: string) => fold(text).trim().replace(/\s+/g, ' ').slice(0, PREFIX_MAX_LEN)

export const remembered = (id: string) => !id.startsWith('q:')

export type MemoryChange =
  | { t: 'pick'; id: string; prefix: string; at: number }
  | { t: 'pin'; id: string; on: boolean }
  | { t: 'hide'; id: string }
  | { t: 'clear' }

/** The memory after [change]; [memory] is left as it was. */
export function changeMemory(memory: PaletteMemory, change: MemoryChange): PaletteMemory {
  switch (change.t) {
    case 'clear':
      return emptyMemory()
    case 'pin': {
      if (!remembered(change.id)) return memory
      const pins = memory.pins.filter((id) => id !== change.id)
      return { ...memory, pins: change.on ? [...pins, change.id].slice(-20) : pins }
    }
    case 'hide': {
      if (!remembered(change.id) || memory.hidden.includes(change.id)) return memory
      return { ...memory, hidden: [...memory.hidden, change.id].slice(-200), pins: memory.pins.filter((id) => id !== change.id) }
    }
    case 'pick': {
      const { id, at } = change
      if (!remembered(id)) return memory
      const prefix = prefixKey(change.prefix)
      const all = { ...memory.all }
      const was = all[id]
      const hours = (was?.hours ?? new Array<number>(24).fill(0)).slice()
      hours[new Date(at).getHours()]++
      all[id] = { n: (was?.n ?? 0) + 1, at, hours }
      const picks = { ...memory.picks }
      if (prefix) {
        const forPrefix = { ...picks[prefix] }
        forPrefix[id] = { n: (forPrefix[id]?.n ?? 0) + 1, at }
        picks[prefix] = forPrefix
      }
      const recent = [{ id, at }, ...memory.recent.filter((r) => r.id !== id)].slice(0, MAX_RECENT)
      return prune({ ...memory, all, picks, recent }, at)
    }
  }
}

/** Drops what was last picked more than 90 days before [now], and the oldest prefixes past the cap. */
export function prune(memory: PaletteMemory, now: number): PaletteMemory {
  const cutoff = now - MEMORY_KEEP_MS
  const all: PaletteMemory['all'] = {}
  for (const [id, pick] of Object.entries(memory.all)) if (pick.at >= cutoff) all[id] = pick
  const kept: [string, Record<string, Pick>, number][] = []
  for (const [prefix, ids] of Object.entries(memory.picks)) {
    const live: Record<string, Pick> = {}
    let newest = 0
    for (const [id, pick] of Object.entries(ids)) {
      if (pick.at < cutoff) continue
      live[id] = pick
      newest = Math.max(newest, pick.at)
    }
    if (newest) kept.push([prefix, live, newest])
  }
  kept.sort((a, b) => b[2] - a[2])
  const picks: PaletteMemory['picks'] = {}
  for (const [prefix, ids] of kept.slice(0, MAX_PREFIXES)) picks[prefix] = ids
  return { ...memory, all, picks, recent: memory.recent.filter((r) => r.at >= cutoff) }
}

/** A memory read from disk or from another process, with only the shapes it may have. */
export function cleanMemory(raw: unknown): PaletteMemory {
  const m = (raw && typeof raw === 'object' ? raw : {}) as Record<string, unknown>
  const isPick = (p: unknown): p is Pick => !!p && typeof p === 'object' && Number.isFinite((p as Pick).n) && Number.isFinite((p as Pick).at)
  const ids = (list: unknown) => (Array.isArray(list) ? list.filter((id): id is string => typeof id === 'string' && remembered(id)) : [])
  const all: PaletteMemory['all'] = {}
  if (m.all && typeof m.all === 'object') {
    for (const [id, p] of Object.entries(m.all as Record<string, unknown>)) {
      if (!isPick(p) || !remembered(id)) continue
      const hours = (p as { hours?: unknown }).hours
      all[id] = { n: p.n, at: p.at, ...(Array.isArray(hours) && hours.length === 24 && hours.every(Number.isFinite) ? { hours: hours as number[] } : {}) }
    }
  }
  const picks: PaletteMemory['picks'] = {}
  if (m.picks && typeof m.picks === 'object') {
    for (const [prefix, list] of Object.entries(m.picks as Record<string, unknown>)) {
      if (!list || typeof list !== 'object') continue
      const kept: Record<string, Pick> = {}
      for (const [id, p] of Object.entries(list as Record<string, unknown>)) if (isPick(p) && remembered(id)) kept[id] = { n: p.n, at: p.at }
      picks[prefix] = kept
    }
  }
  const recent = Array.isArray(m.recent)
    ? m.recent.filter((r): r is { id: string; at: number } => !!r && typeof r.id === 'string' && remembered(r.id) && Number.isFinite(r.at)).slice(0, MAX_RECENT)
    : []
  return { all, picks, pins: ids(m.pins), hidden: ids(m.hidden), recent }
}

const decayed = (pick: Pick | undefined, now: number) => (pick ? pick.n * 0.5 ** (Math.max(0, now - pick.at) / HALF_LIFE_MS) : 0)

/** The recency factor: 1 for a row never picked, more for one picked often and lately, overall and for this prefix. */
export function recency(memory: PaletteMemory, id: string, prefix: string, now: number): number {
  const overall = decayed(memory.all[id], now)
  const here = decayed(memory.picks[prefix]?.[id], now)
  return 1 + 0.25 * Math.log2(1 + overall) + 0.6 * Math.log2(1 + here)
}

/** The row picked [PIN_PICKS] times or more for exactly this prefix, the most picked one if several. */
export function pinnedFor(memory: PaletteMemory, prefix: string, now: number): string | null {
  const list = memory.picks[prefix]
  if (!list) return null
  let best: string | null = null
  let bestScore = 0
  for (const [id, pick] of Object.entries(list)) {
    if (pick.n < PIN_PICKS) continue
    const score = decayed(pick, now)
    if (score > bestScore) {
      best = id
      bestScore = score
    }
  }
  return best
}

// ---- the index ---------------------------------------------------------

/** Words longer than this take no part in typo matching. */
const MAX_FUZZY_LEN = 24
/** Typed words cached with their scores over the word list; a keystroke usually repeats all but the last. */
const TERM_CACHE = 24

export interface RankContext {
  /** The phone is connected now; rows that need it sink while it is not. */
  phoneHere: boolean
  memory: PaletteMemory
  now: number
  limit?: number
}

export interface Ranked<D> {
  entry: PaletteEntry<D>
  score: number
  /** Matched only with a typo forgiven. */
  close: boolean
}

/** A row that needs the phone, while it is away, keeps its order among those but comes after every other row. */
const AWAY_SINK = 1e-3

/**
 * The index: every row's words as numbers into one word list, so a typed
 * word is scored once against each distinct word and a row's match is a few
 * array reads.
 */
export class PaletteIndex<D> {
  private entries: PaletteEntry<D>[] = []
  private vocab: string[] = []
  private wordIds = new Map<string, number>()
  /** Each row's words: rowWords[rowStart[i] .. rowStart[i + 1]). */
  private rowWords = new Int32Array(0)
  private rowStart = new Int32Array(1)
  private initials: string[] = []
  private titles: string[] = []
  private terms = new Map<string, Float32Array>()
  // Scratch rows for the typo distance, grown as needed.
  private d0 = new Int32Array(64)
  private d1 = new Int32Array(64)
  private d2 = new Int32Array(64)

  get size() {
    return this.entries.length
  }

  all(): readonly PaletteEntry<D>[] {
    return this.entries
  }

  /** Starts over with [entries]; a row's place in the list breaks ties. */
  build(entries: PaletteEntry<D>[]) {
    this.entries = entries
    this.vocab = []
    this.wordIds.clear()
    this.terms.clear()
    this.initials = new Array(entries.length)
    this.titles = new Array(entries.length)
    const flat: number[] = []
    const start = new Int32Array(entries.length + 1)
    for (let i = 0; i < entries.length; i++) {
      start[i] = flat.length
      const entry = entries[i]
      const titleWords = splitWords(entry.title)
      const seen = new Set<number>()
      for (const word of [...titleWords, ...(entry.keywords ? splitWords(entry.keywords) : [])]) {
        let id = this.wordIds.get(word)
        if (id === undefined) {
          id = this.vocab.length
          this.vocab.push(word)
          this.wordIds.set(word, id)
        }
        if (seen.has(id)) continue
        seen.add(id)
        flat.push(id)
      }
      this.initials[i] = titleWords.length > 1 ? titleWords.map((w) => w[0]).join('') : ''
      this.titles[i] = fold(entry.title)
    }
    start[entries.length] = flat.length
    this.rowWords = Int32Array.from(flat)
    this.rowStart = start
  }

  /** The best rows for [text], best first. Rows in [ctx.memory.hidden] never show. */
  search(text: string, ctx: RankContext): Ranked<D>[] {
    const terms = [...new Set(words(text))].slice(0, 8)
    const limit = ctx.limit ?? 30
    if (!terms.length || !this.entries.length) return []
    const scores = terms.map((term) => this.termScores(term))
    const whole = fold(text).trim().replace(/\s+/g, '')
    const phrase = fold(text).trim().replace(/\s+/g, ' ')
    const prefix = prefixKey(text)
    const pinned = pinnedFor(ctx.memory, prefix, ctx.now)
    const hidden = ctx.memory.hidden.length ? new Set(ctx.memory.hidden) : null
    const top: Ranked<D>[] = []
    for (let i = 0; i < this.entries.length; i++) {
      let worst = Infinity
      let sum = 0
      for (const termScore of scores) {
        let best = 0
        for (let k = this.rowStart[i]; k < this.rowStart[i + 1]; k++) {
          const q = termScore[this.rowWords[k]]
          if (q > best) best = q
        }
        if (best === 0) {
          worst = 0
          break
        }
        if (best < worst) worst = best
        sum += best
      }
      // "dnd" for Do not disturb: the first letters of the title's words.
      if (worst === 0 && terms.length === 1 && whole.length >= 2 && this.initials[i] === whole) {
        worst = MATCH.initials
        sum = worst
      }
      if (worst === 0) continue
      const entry = this.entries[i]
      if (hidden?.has(entry.id)) continue
      // A small lift for the typed words being the start of the title, and for the other words' matches.
      let match = worst + 0.02 * (sum / scores.length - worst)
      if (this.titles[i].startsWith(phrase)) match += 0.03
      let score = match * KIND_WEIGHT[entry.kind] * recency(ctx.memory, entry.id, prefix, ctx.now) * (entry.boost ?? 1)
      if (entry.id === pinned) score += 100
      if (entry.onPhone && !ctx.phoneHere) score *= AWAY_SINK
      insertTop(top, { entry, score, close: worst <= MATCH.typo1 }, limit)
    }
    return top
  }

  /** The best match of [term] against every word in the list; 0 for none. */
  private termScores(term: string): Float32Array {
    const cached = this.terms.get(term)
    if (cached) {
      // Most recent last.
      this.terms.delete(term)
      this.terms.set(term, cached)
      return cached
    }
    const out = new Float32Array(this.vocab.length)
    const n = term.length
    const fuzzy = HAS_LETTER.test(term) && n >= 3 && n <= MAX_FUZZY_LEN
    const maxTypos = n >= 6 ? 2 : 1
    const short = n >= 2 && n <= 3 && HAS_LETTER.test(term)
    const first = term.charCodeAt(0)
    for (let w = 0; w < this.vocab.length; w++) {
      const word = this.vocab[w]
      if (word === term) {
        out[w] = MATCH.exact
        continue
      }
      if (word.length > n && word.startsWith(term)) {
        out[w] = MATCH.prefix
        continue
      }
      // "ig" for Instagram, "yt" for YouTube: the letters in order from the word's first.
      if (short && word.length > n && word.charCodeAt(0) === first && subsequence(term, word)) {
        out[w] = MATCH.initials
        continue
      }
      if (!fuzzy || word.length > MAX_FUZZY_LEN || word.length < n - maxTypos) continue
      const q = this.typo(term, word, maxTypos)
      if (q) out[w] = q
    }
    this.terms.set(term, out)
    if (this.terms.size > TERM_CACHE) this.terms.delete(this.terms.keys().next().value!)
    return out
  }

  /** The typo score of [a] against [b] whole or as its start; 0 for too far. Optimal string alignment, in scratch rows. */
  private typo(a: string, b: string, max: number): number {
    const n = a.length
    const m = Math.min(b.length, n + max)
    if (this.d0.length <= m) {
      this.d0 = new Int32Array(m * 2)
      this.d1 = new Int32Array(m * 2)
      this.d2 = new Int32Array(m * 2)
    }
    let prev2 = this.d0
    let prev = this.d1
    let cur = this.d2
    for (let j = 0; j <= m; j++) prev[j] = j
    for (let i = 1; i <= n; i++) {
      cur[0] = i
      let rowMin = i
      const ai = a.charCodeAt(i - 1)
      for (let j = 1; j <= m; j++) {
        const bj = b.charCodeAt(j - 1)
        let v = prev[j - 1] + (ai === bj ? 0 : 1)
        if (prev[j] + 1 < v) v = prev[j] + 1
        if (cur[j - 1] + 1 < v) v = cur[j - 1] + 1
        if (i > 1 && j > 1 && ai === b.charCodeAt(j - 2) && a.charCodeAt(i - 2) === bj && prev2[j - 2] + 1 < v) v = prev2[j - 2] + 1
        cur[j] = v
        if (v < rowMin) rowMin = v
      }
      if (rowMin > max) return 0
      const t = prev2
      prev2 = prev
      prev = cur
      cur = t
    }
    const whole = b.length <= n + max ? prev[b.length] : max + 1
    if (whole === 1) return MATCH.typo1
    if (whole === 2 && max >= 2) return MATCH.typo2
    let prefix = max + 1
    for (let j = Math.max(1, n - max); j <= m; j++) if (prev[j] < prefix) prefix = prev[j]
    if (prefix === 1) return MATCH.typo1Prefix
    if (prefix === 2 && max >= 2) return MATCH.typo2Prefix
    return 0
  }
}

/** A title's words, with "WhatsApp" also as "whats" and "app", so its initials and parts match. */
function splitWords(text: string): string[] {
  const out = words(text)
  const camel = text.match(/[A-Z][a-z]+/g)
  if (camel && camel.length > 1) for (const part of camel) out.push(fold(part))
  return out
}

/** Whether every letter of [a] comes in [b], in order. */
function subsequence(a: string, b: string): boolean {
  let i = 0
  for (let j = 0; j < b.length && i < a.length; j++) if (b.charCodeAt(j) === a.charCodeAt(i)) i++
  return i === a.length
}

/** Keeps [top] as the best [limit] rows, best first; equal scores keep the order they came in. */
function insertTop<D>(top: Ranked<D>[], item: Ranked<D>, limit: number) {
  if (top.length >= limit && item.score <= top[top.length - 1].score) return
  let at = top.length
  while (at > 0 && top[at - 1].score < item.score) at--
  top.splice(at, 0, item)
  if (top.length > limit) top.pop()
}

// ---- the palette: providers, the index and the rows of one query -------

/**
 * The providers and the index built from them. [rebuild] runs when the data
 * changes (off the keystroke path); [query] runs on every keystroke.
 */
export class Palette<D> {
  readonly index = new PaletteIndex<D>()
  private byId = new Map<string, PaletteEntry<D>>()

  constructor(
    private providers: PaletteProvider<D>[],
    private queryProviders: QueryProvider<D>[] = [],
  ) {}

  rebuild() {
    const entries: PaletteEntry<D>[] = []
    const seen = new Set<string>()
    for (const provider of this.providers) {
      for (const entry of provider.entries()) {
        if (seen.has(entry.id)) continue
        seen.add(entry.id)
        entries.push(entry)
      }
    }
    this.index.build(entries)
    this.byId = new Map(entries.map((e) => [e.id, e]))
  }

  /** A row by its id, from the last build. */
  find(id: string): PaletteEntry<D> | undefined {
    return this.byId.get(id)
  }

  /**
   * The rows for [text], best first: rows made from the text that score
   * themselves, merged with the index's by score.
   */
  query(text: string, ctx: RankContext): Ranked<D>[] {
    const limit = ctx.limit ?? 30
    const found = this.index.search(text, { ...ctx, limit })
    const made: Ranked<D>[] = []
    for (const provider of this.queryProviders) {
      for (const entry of provider.rows(text)) {
        let score = entry.score ?? 0.5
        if (entry.onPhone && !ctx.phoneHere) score *= AWAY_SINK
        made.push({ entry, score, close: false })
      }
    }
    if (!made.length) return found
    const out = found.slice()
    for (const item of made) insertTop(out, item, limit)
    return out
  }
}
