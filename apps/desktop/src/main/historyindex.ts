import type { HistoryItem, HistoryMark, HistoryPage, HistoryQuery } from '../shared/history'

/** One kept notification, or one message of a conversation, as it is written to disk. */
export interface StoredEntry {
  id: string
  /** Phone id and name. */
  p: string
  pn: string
  pkg: string
  app: string
  /** Title, or the conversation's name. */
  ti: string
  /** Sender, for a message in a conversation. */
  s?: string
  tx: string
  /** Posted or sent, by the phone's clock. */
  t: number
  /** First seen here. */
  f: number
  /** A sign-in code in it was hidden. */
  c?: 1
}

/**
 * Lowercase, compatibility forms folded and Latin accents dropped ("Café" is
 * "cafe"). Other scripts keep their marks, so Hindi words stay whole.
 */
export const fold = (text: string) => text.normalize('NFKD').replace(/[̀-ͯ]/g, '').toLowerCase()

const WORD = /[\p{L}\p{N}\p{M}]+/gu
const HAS_LETTER = /\p{L}/u

/** The words of [text], folded. */
export function words(text: string): string[] {
  return fold(text).match(WORD) ?? []
}

/**
 * How well a word matches. A search ranks entries whose every word matched
 * exactly or as a prefix first, then the ones that needed a typo forgiven
 * (close matches); newest first within each, so results group by day.
 */
const EXACT = 1
const PREFIX = 0.75
const TYPO1 = 0.5
const TYPO2 = 0.35
const TYPO1_PREFIX = 0.4
const TYPO2_PREFIX = 0.3

/** Words longer than this take no part in typo matching (links, hashes). */
const MAX_FUZZY_LEN = 24
/** A new word list is sorted again once this many words came in since. */
const FRESH_MAX = 2048

interface Expansion {
  word: number
  quality: number
  /** How much of a matching word to highlight; Infinity for all of it. */
  mark: number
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

const bigrams = (word: string): string[] => {
  const padded = `\u0002${word}\u0003`
  const grams: string[] = []
  for (let i = 0; i < padded.length - 1; i++) grams.push(padded.slice(i, i + 2))
  return grams
}

/**
 * The in-memory search over the history: a word list with, for every word,
 * the entries it appears in (postings, newest last), a bigram index over the
 * words for typos, and the entries newest first for an empty search. Built
 * as entries come in; rebuilt after old ones are dropped.
 */
export class HistoryIndex {
  private docs: StoredEntry[] = []
  private time: number[] = []
  private pkgOf: number[] = []
  private phoneOf: number[] = []
  private pkgIds = new Map<string, number>()
  private phoneIds = new Map<string, number>()

  private wordIds = new Map<string, number>()
  private vocab: string[] = []
  /** For each word, the entries it is in, in the order they came. */
  private postings: number[][] = []
  private grams = new Map<string, number[]>()
  /** Word ids in word order, and the ones that came since that sort. */
  private sorted: number[] = []
  private fresh: number[] = []
  /** Entries oldest first, so a new one usually goes at the end. */
  private byTime: number[] = []
  /** Entries dropped since the last build; skipped until the next start builds without them. */
  private dead = new Uint8Array(1024)
  private deadCount = 0

  private best = new Float32Array(0)
  private total = new Float32Array(0)
  private counts = new Uint16Array(0)
  private building = false
  /** For each word, the last entry it was added for, so an entry lists each word once. */
  private lastDoc: number[] = []
  private gramAll = new Uint8Array(0)
  private gramStart = new Uint8Array(0)

  /** Entries kept, the dropped ones not counted. */
  get size() {
    return this.docs.length - this.deadCount
  }

  /** Entry numbers in use, dropped ones included: numbers run from 0 to this less one. */
  get entryCount() {
    return this.docs.length
  }

  /** Every entry still kept, in the order they came. */
  entries(): StoredEntry[] {
    return this.deadCount ? this.docs.filter((_, doc) => !this.dead[doc]) : this.docs.slice()
  }

  /** The entry numbered [doc], null once dropped. */
  entry(doc: number): StoredEntry | null {
    return this.dead[doc] ? null : (this.docs[doc] ?? null)
  }

  /** Entry numbers, newest first, from the last one while [visit] returns true. */
  newestFirst(visit: (doc: number, entry: StoredEntry) => boolean) {
    for (let i = this.byTime.length - 1; i >= 0; i--) {
      const doc = this.byTime[i]
      if (!this.dead[doc] && !visit(doc, this.docs[doc])) return
    }
  }

  /** Drops an entry from searches. */
  remove(doc: number) {
    if (doc < 0 || doc >= this.docs.length || this.dead[doc]) return
    this.dead[doc] = 1
    this.deadCount++
  }

  /** Starts over with [entries]. */
  rebuild(entries: StoredEntry[]) {
    this.reset()
    this.building = true
    for (const entry of entries) this.add(entry, false)
    this.finish()
  }

  /**
   * The same as [rebuild] a slice at a time, waiting on [pause] between them,
   * so a large history loads without holding up the rest of the app.
   */
  async rebuildInSlices(entries: StoredEntry[], pause: () => Promise<void>, slice = 5000) {
    this.reset()
    this.building = true
    for (let i = 0; i < entries.length; i += slice) {
      for (let j = i; j < Math.min(entries.length, i + slice); j++) this.add(entries[j], false)
      await pause()
    }
    this.trimPostings()
    await pause()
    this.sortByTime()
    await pause()
    this.building = false
    this.settleWords()
  }

  private finish() {
    this.trimPostings()
    this.sortByTime()
    this.building = false
    this.settleWords()
  }

  /** Lists grown one push at a time keep spare room; exact copies are smaller. */
  private trimPostings() {
    for (let i = 0; i < this.postings.length; i++) this.postings[i] = this.postings[i].slice()
  }

  private sortByTime() {
    const time = Float64Array.from(this.time)
    const order = new Uint32Array(this.docs.length)
    for (let i = 0; i < order.length; i++) order[i] = i
    // Typed arrays sort fast; equal times keep the order they came in.
    this.byTime = Array.from(order.sort((a, b) => time[a] - time[b] || a - b))
  }

  private reset() {
    this.docs = []
    this.time = []
    this.pkgOf = []
    this.phoneOf = []
    this.pkgIds.clear()
    this.phoneIds.clear()
    this.wordIds.clear()
    this.vocab = []
    this.postings = []
    this.lastDoc = []
    this.grams.clear()
    this.sorted = []
    this.fresh = []
    this.byTime = []
    this.dead = new Uint8Array(1024)
    this.deadCount = 0
  }

  /** Adds one entry; returns its number. */
  add(entry: StoredEntry, place = true): number {
    const doc = this.docs.length
    if (doc >= this.dead.length) {
      const grown = new Uint8Array(this.dead.length * 2)
      grown.set(this.dead)
      this.dead = grown
    }
    this.docs.push(entry)
    this.time.push(entry.t)
    this.pkgOf.push(this.idOf(this.pkgIds, entry.pkg))
    this.phoneOf.push(this.idOf(this.phoneIds, entry.p))
    this.take(doc, entry.app)
    this.take(doc, entry.ti)
    if (entry.s) this.take(doc, entry.s)
    this.take(doc, entry.tx)
    if (place) this.placeByTime(doc)
    return doc
  }

  /** Lists [doc] under each word of [text], once per word. */
  private take(doc: number, text: string) {
    if (!text) return
    for (const word of words(text)) {
      const id = this.wordId(word)
      if (this.lastDoc[id] === doc) continue
      this.lastDoc[id] = doc
      this.postings[id].push(doc)
    }
  }

  /** Swaps an entry for a newer reading of it (a hidden code): it is found by its new words only. */
  replace(doc: number, entry: StoredEntry) {
    const wordsOf = (e: StoredEntry) => new Set([e.app, e.ti, e.s ?? '', e.tx].flatMap((text) => words(text)))
    const before = wordsOf(this.docs[doc])
    const after = wordsOf(entry)
    for (const word of before) {
      if (after.has(word)) continue
      const id = this.wordIds.get(word)
      if (id !== undefined) this.postings[id] = this.postings[id].filter((p) => p !== doc)
    }
    this.docs[doc] = entry
    for (const word of after) {
      const list = this.postings[this.wordId(word)]
      if (!list.includes(doc)) list.push(doc)
    }
  }

  search(query: HistoryQuery): HistoryPage {
    const started = performance.now()
    const offset = Math.max(0, Math.floor(query.offset ?? 0))
    const limit = Math.min(200, Math.max(1, Math.floor(query.limit ?? 50)))
    const pkg = query.pkg ? this.pkgIds.get(query.pkg) : undefined
    const phone = query.phoneId ? this.phoneIds.get(query.phoneId) : undefined
    // A filter for something not in the history matches nothing.
    if ((query.pkg && pkg === undefined) || (query.phoneId && phone === undefined)) return { items: [], total: 0, ms: performance.now() - started }
    const keep = (doc: number) => !this.dead[doc] && (pkg === undefined || this.pkgOf[doc] === pkg) && (phone === undefined || this.phoneOf[doc] === phone)
    const terms = [...new Set(words(query.text ?? ''))].slice(0, 8)
    if (!terms.length) {
      const items: HistoryItem[] = []
      let total = 0
      for (let i = this.byTime.length - 1; i >= 0; i--) {
        const doc = this.byTime[i]
        if (!keep(doc)) continue
        if (total >= offset && items.length < limit) items.push(this.item(doc, null))
        total++
      }
      return { items, total, ms: performance.now() - started }
    }

    this.settleWords()
    this.ensureScratch()
    const expanded = terms.map((term) => this.expand(term))
    if (expanded.some((list) => !list.length)) return { items: [], total: 0, ms: performance.now() - started }
    // The rarest term first, so the candidates start small.
    const cost = (list: Expansion[]) => list.reduce((sum, e) => sum + this.postings[e.word].length, 0)
    const order = expanded.map((list, i) => ({ list, cost: cost(list), i })).sort((a, b) => a.cost - b.cost)

    let candidates: number[] = []
    let firstRound: number[] = []
    order.forEach(({ list }, round) => {
      const touched: number[] = []
      for (const { word, quality } of list) {
        const posts = this.postings[word]
        for (let i = 0; i < posts.length; i++) {
          const doc = posts[i]
          // Past the first term, only entries that matched every term so far count.
          if (round > 0 && this.counts[doc] !== round) continue
          if (this.best[doc] === 0) touched.push(doc)
          if (quality > this.best[doc]) this.best[doc] = quality
        }
      }
      const next: number[] = []
      for (const doc of touched) {
        // Counts the words matched exactly or as a prefix.
        if (this.best[doc] >= PREFIX) this.total[doc] += 1
        this.best[doc] = 0
        this.counts[doc] = round + 1
        next.push(doc)
      }
      candidates = next
      if (round === 0) firstRound = next
    })

    const want = offset + limit
    const scored: number[] = []
    let total = 0
    for (const doc of candidates) {
      if (keep(doc)) {
        total++
        scored.push(doc)
      }
    }
    const wanted = terms.length
    const better = (a: number, b: number) => {
      const closeA = this.total[a] < wanted
      const closeB = this.total[b] < wanted
      return closeA !== closeB ? closeB : this.time[a] !== this.time[b] ? this.time[a] > this.time[b] : a > b
    }
    const top = topK(scored, want, better)
    const marks = this.markWords(expanded.flat())
    const items = top.slice(offset).map((doc) => {
      const item = this.item(doc, marks)
      if (this.total[doc] < wanted) item.close = true
      return item
    })
    // Clean the scratch for the next search: every later candidate was a first-round one.
    for (const doc of firstRound) {
      this.total[doc] = 0
      this.counts[doc] = 0
    }
    return { items, total, ms: performance.now() - started }
  }

  /** Every word [term] matches, with how well. */
  private expand(term: string): Expansion[] {
    const out = new Map<number, Expansion>()
    const put = (word: number, quality: number, mark: number) => {
      const had = out.get(word)
      if (!had || had.quality < quality) out.set(word, { word, quality, mark })
    }
    const exact = this.wordIds.get(term)
    if (exact !== undefined) put(exact, EXACT, Infinity)
    // Prefix: a range of the sorted words, and the few that came since.
    let lo = 0
    let hi = this.sorted.length
    while (lo < hi) {
      const mid = (lo + hi) >>> 1
      if (this.vocab[this.sorted[mid]] < term) lo = mid + 1
      else hi = mid
    }
    for (let i = lo; i < this.sorted.length; i++) {
      const id = this.sorted[i]
      if (!this.vocab[id].startsWith(term)) break
      if (id !== exact) put(id, PREFIX, term.length)
    }
    for (const id of this.fresh) if (id !== exact && this.vocab[id].startsWith(term)) put(id, PREFIX, term.length)

    // Typos: one from 4 letters, two from 8. Numbers must be typed right.
    const n = term.length
    const max = n >= 8 ? 2 : n >= 4 ? 1 : 0
    if (!max || !HAS_LETTER.test(term) || n > MAX_FUZZY_LEN) return [...out.values()]
    const termGrams = bigrams(term)
    // Each typo spoils at most three bigrams (a swap of two letters).
    const needWhole = Math.max(1, termGrams.length - 3 * max)
    const needPrefix = Math.max(2, termGrams.length - 1 - 3 * max)
    if (this.gramAll.length < this.vocab.length) {
      this.gramAll = new Uint8Array(Math.ceil(this.vocab.length * 1.25) + 1024)
      this.gramStart = new Uint8Array(this.gramAll.length)
    }
    const touched: number[] = []
    termGrams.forEach((gram, gi) => {
      const list = this.grams.get(gram)
      if (!list) return
      const isEnd = gi === termGrams.length - 1
      for (let i = 0; i < list.length; i++) {
        const id = list[i]
        if (this.gramAll[id] === 0) touched.push(id)
        this.gramAll[id]++
        if (!isEnd) this.gramStart[id]++
      }
    })
    for (const id of touched) {
      const count = this.gramAll[id]
      const start = this.gramStart[id]
      this.gramAll[id] = 0
      this.gramStart[id] = 0
      const word = this.vocab[id]
      const wholeOk = count >= needWhole && Math.abs(word.length - n) <= max
      const prefixOk = n >= 4 && start >= needPrefix && word.length >= n - max
      if (!wholeOk && !prefixOk) continue
      const quick = out.get(id)
      if (quick && quick.quality >= PREFIX) continue
      const d = boundedDistance(term, word, max)
      if (d.whole <= max) put(id, d.whole === 0 ? EXACT : d.whole === 1 ? TYPO1 : TYPO2, Infinity)
      else if (prefixOk && d.prefix <= max) put(id, d.prefix === 0 ? PREFIX : d.prefix === 1 ? TYPO1_PREFIX : TYPO2_PREFIX, d.prefixLen)
    }
    return [...out.values()]
  }

  /** Folded word to how much of it to mark, for the words this search matched. */
  private markWords(expansions: Expansion[]): Map<string, number> {
    const marks = new Map<string, number>()
    for (const e of expansions) {
      const word = this.vocab[e.word]
      marks.set(word, Math.max(marks.get(word) ?? 0, e.mark))
    }
    return marks
  }

  private item(doc: number, marks: Map<string, number> | null): HistoryItem {
    const e = this.docs[doc]
    const item: HistoryItem = {
      id: e.id,
      phoneId: e.p,
      phoneName: e.pn,
      pkg: e.pkg,
      appName: e.app,
      title: e.ti,
      text: e.tx,
      time: e.t,
      firstSeen: e.f,
    }
    if (e.s) item.sender = e.s
    if (e.c) item.codeHidden = true
    let textMarks = marks ? markText(e.tx, marks) : []
    const cut = snippet(e.tx, textMarks)
    item.text = cut.text
    textMarks = cut.marks
    if (marks) {
      const found = { title: markText(e.ti, marks), sender: e.s ? markText(e.s, marks) : [], text: textMarks, appName: markText(e.app, marks) }
      item.marks = Object.fromEntries(Object.entries(found).filter(([, list]) => list.length))
    }
    return item
  }

  private idOf(map: Map<string, number>, key: string): number {
    let id = map.get(key)
    if (id === undefined) {
      id = map.size
      map.set(key, id)
    }
    return id
  }

  private wordId(word: string): number {
    let id = this.wordIds.get(word)
    if (id !== undefined) return id
    id = this.vocab.length
    this.wordIds.set(word, id)
    this.vocab.push(word)
    this.postings.push([])
    this.lastDoc.push(-1)
    if (HAS_LETTER.test(word) && word.length >= 3 && word.length <= MAX_FUZZY_LEN) {
      for (const gram of new Set(bigrams(word))) {
        let list = this.grams.get(gram)
        if (!list) this.grams.set(gram, (list = []))
        list.push(id)
      }
    }
    this.fresh.push(id)
    if (this.fresh.length > FRESH_MAX && !this.building) this.settleWords()
    return id
  }

  /** Folds the words that came in since into the sorted list. */
  private settleWords() {
    if (!this.fresh.length) return
    const fresh = this.fresh.sort((a, b) => (this.vocab[a] < this.vocab[b] ? -1 : 1))
    this.fresh = []
    if (!this.sorted.length) {
      this.sorted = fresh
      return
    }
    const merged = new Array<number>(this.sorted.length + fresh.length)
    let i = 0
    let j = 0
    let k = 0
    while (i < this.sorted.length && j < fresh.length) merged[k++] = this.vocab[this.sorted[i]] < this.vocab[fresh[j]] ? this.sorted[i++] : fresh[j++]
    while (i < this.sorted.length) merged[k++] = this.sorted[i++]
    while (j < fresh.length) merged[k++] = fresh[j++]
    this.sorted = merged
  }

  private placeByTime(doc: number) {
    const t = this.time[doc]
    const last = this.byTime[this.byTime.length - 1]
    // Most come in newer than anything kept: they go at the end.
    if (last === undefined || this.time[last] <= t) {
      this.byTime.push(doc)
      return
    }
    let lo = 0
    let hi = this.byTime.length
    while (lo < hi) {
      const mid = (lo + hi) >>> 1
      if (this.time[this.byTime[mid]] <= t) lo = mid + 1
      else hi = mid
    }
    this.byTime.splice(lo, 0, doc)
  }

  private ensureScratch() {
    if (this.best.length >= this.docs.length) return
    const size = Math.max(1024, Math.ceil(this.docs.length * 1.25))
    this.best = new Float32Array(size)
    this.total = new Float32Array(size)
    this.counts = new Uint16Array(size)
  }
}

/** The best [k] of [items], best first, without sorting them all. */
function topK(items: number[], k: number, better: (a: number, b: number) => boolean): number[] {
  if (items.length <= k * 4 || items.length < 2048) return items.sort((a, b) => (better(a, b) ? -1 : better(b, a) ? 1 : 0)).slice(0, k)
  // A min-heap of the best k: the worst of them on top.
  const heap: number[] = []
  const up = (i: number) => {
    while (i > 0) {
      const parent = (i - 1) >> 1
      if (!better(heap[parent], heap[i])) break
      ;[heap[parent], heap[i]] = [heap[i], heap[parent]]
      i = parent
    }
  }
  const down = (i: number) => {
    for (;;) {
      const l = 2 * i + 1
      const r = l + 1
      let worst = i
      if (l < heap.length && better(heap[worst], heap[l])) worst = l
      if (r < heap.length && better(heap[worst], heap[r])) worst = r
      if (worst === i) return
      ;[heap[worst], heap[i]] = [heap[i], heap[worst]]
      i = worst
    }
  }
  for (const item of items) {
    if (heap.length < k) {
      heap.push(item)
      up(heap.length - 1)
    } else if (better(item, heap[0])) {
      heap[0] = item
      down(0)
    }
  }
  return heap.sort((a, b) => (better(a, b) ? -1 : better(b, a) ? 1 : 0))
}

const RAW_WORD = /[\p{L}\p{N}\p{M}]+/gu

/** Where the matched words sit in [text], as it is shown. */
export function markText(text: string, marks: Map<string, number>): HistoryMark[] {
  if (!text) return []
  const out: HistoryMark[] = []
  for (const m of text.matchAll(RAW_WORD)) {
    const folded = fold(m[0])
    const length = marks.get(folded)
    if (length === undefined) continue
    out.push([m.index, m.index + Math.min(m[0].length, length)])
  }
  return out
}

const SNIPPET_MAX = 360
const SNIPPET_LEAD = 40

/** A long text cut to show its first match, with the marks moved along. */
export function snippet(text: string, marks: HistoryMark[]): { text: string; marks: HistoryMark[] } {
  if (text.length <= SNIPPET_MAX) return { text, marks }
  const first = marks[0]?.[0] ?? 0
  let start = first > SNIPPET_MAX - 80 ? first - SNIPPET_LEAD : 0
  if (start > 0) {
    const space = text.lastIndexOf(' ', start)
    if (space > start - 20) start = space + 1
  }
  const end = Math.min(text.length, start + SNIPPET_MAX)
  const lead = start > 0 ? '…' : ''
  const tail = end < text.length ? '…' : ''
  const shift = lead.length - start
  return {
    text: lead + text.slice(start, end) + tail,
    marks: marks.filter(([s, e]) => s >= start && e <= end).map(([s, e]) => [s + shift, e + shift] as HistoryMark),
  }
}
