import { createHash } from 'node:crypto'
import { closeSync, existsSync, fsyncSync, mkdirSync, openSync, readFileSync, statSync, writeSync } from 'node:fs'
import { mkdir, open, readFile, rename, rm, stat } from 'node:fs/promises'
import { join } from 'node:path'
import type { HistoryItem, HistoryPage, HistoryQuery, HistoryStats } from '../shared/history'
import type { LoggedNotif, Notif } from '../shared/protocol'
import type { RichNotif } from '../shared/richnotif'
import { HistoryIndex, type StoredEntry } from './historyindex'
import { CODE_FRESH_MS, hideCodes, RecentCodes } from './historyprivacy'
import { isDeletedNote, readings, str, type Reading } from './historyread'

/** A line of the log that is not an entry. */
type Op =
  | { op: 'clear' }
  | { op: 'prune'; before: number }
  | { op: 'forget'; pkg: string }
  /** Everything up to [n] of the log named [log] on phone [p] is kept here. */
  | { op: 'took'; p: string; log: string; n: number }
type Line = StoredEntry | Op

const DAY_MS = 24 * 60 * 60_000
/** Compacted entries, one JSON object a line. */
const BASE = 'base.jsonl'
/** What came since, appended. */
const LOG = 'log.jsonl'
/** Lines in the log before it is folded into the base. */
const COMPACT_AFTER = 20_000
/** Notifications whose last post is remembered, to see what the next one leaves out. */
const SHOWN_MAX = 500

/** How far this computer has taken a phone's own log ([LoggedNotif]). */
export interface Took {
  log: string
  n: number
}

/** One reading of the last post of a notification, with the id it is kept under. */
type Shown = Pick<Reading, 'title' | 'time' | 'sent' | 'sender' | 'me' | 'note'> & { id: string }

export interface HistoryOptions {
  /** The folder to keep it in. */
  dir: string
  /** Appends wait this long, so a burst is one write. */
  delayMs?: number
  now?: () => number
  /** Something was added, dropped or changed. */
  onChange?: () => void
}

const isOp = (line: Line): line is Op => 'op' in line

/**
 * Every phone notification this computer got, kept on this computer only.
 *
 * On disk it is two files of JSON lines in its own folder: a compacted base
 * and a log that new entries are appended to, in batches a moment apart,
 * each flushed to disk (fsync) before the next. A crash loses at most the
 * last batch, and a line cut short by one is skipped on the next start.
 * Compaction writes a new base through a temp file and a rename, then starts
 * the log over; reading the log again over a newer base gives the same
 * history, so a crash between the two steps loses nothing. Clearing and
 * dropping old entries are lines in the log too, applied in order.
 *
 * Entries are deduplicated: one per notification and reading of it (a
 * re-post that reads the same is not kept again, even after a dismissal or
 * a restart), and one per message of a conversation.
 *
 * What was kept stays as it first read. When the app later puts "This message
 * was deleted" in a message's place, or takes the message out of its
 * notification, the entry is marked with that and its text is left alone.
 */
export class NotifHistory {
  private readonly dir: string
  private readonly delayMs: number
  private readonly now: () => number
  private readonly index = new HistoryIndex()
  /** Entry id to its number in the index. */
  private ids = new Map<string, number>()
  private pending: string[] = []
  /** Lines handed to a write that has not finished; written again on quit, as a repeat is harmless. */
  private writing: string[] = []
  private timer: ReturnType<typeof setTimeout> | null = null
  private queue: Promise<void> = Promise.resolve()
  private logLines = 0
  private compactDue = false
  /** The log ends in a line cut short: the next write starts on a new line. */
  private startLine = false
  private writeFailed = false
  private recentCodes = new RecentCodes()
  /** What each notification said when it last came, by phone and key; in memory only. */
  private shown = new Map<string, Shown[]>()
  /** By phone id. */
  private taken = new Map<string, Took>()
  private loaded = false
  private loadingPromise: Promise<void> | null = null
  /** What came in before the load finished. */
  private early: (() => void)[] = []
  onChange: () => void

  constructor(options: HistoryOptions) {
    this.dir = options.dir
    this.delayMs = options.delayMs ?? 1000
    this.now = options.now ?? Date.now
    this.onChange = options.onChange ?? (() => {})
  }

  get isLoaded() {
    return this.loaded
  }

  get count() {
    return this.index.size
  }

  /** Reads the history from disk; runs once, and everything waits for it. */
  load(): Promise<void> {
    this.loadingPromise ??= (async () => {
      await mkdir(this.dir, { recursive: true })
      await rm(join(this.dir, `${BASE}.tmp`), { force: true }).catch(() => {})
      await rm(join(this.dir, `${LOG}.tmp`), { force: true }).catch(() => {})
      const base = await readFile(join(this.dir, BASE), 'utf8').catch(() => '')
      const log = await readFile(join(this.dir, LOG), 'utf8').catch(() => '')
      const { entries, lines, taken } = await parse(base, log, pause)
      this.taken = taken
      await pause()
      await this.index.rebuildInSlices(entries, pause)
      this.loadedFrom(entries, lines, base.length, log.length, !log || log.endsWith('\n'))
      this.loaded = true
      for (const run of this.early.splice(0)) run()
      if (this.compactDue) this.compactSoon()
      this.onChange()
    })()
    return this.loadingPromise
  }

  /** The same as [load], on this thread; for tests and tools. */
  loadSync() {
    mkdirSync(this.dir, { recursive: true })
    const read = (name: string) => {
      try {
        return readFileSync(join(this.dir, name), 'utf8')
      } catch {
        return ''
      }
    }
    const base = read(BASE)
    const log = read(LOG)
    const { entries, lines, taken } = parseSync(base, log)
    this.taken = taken
    this.index.rebuild(entries)
    this.loadedFrom(entries, lines, base.length, log.length, !log || log.endsWith('\n'))
    this.loaded = true
    this.loadingPromise = Promise.resolve()
  }

  private loadedFrom(entries: StoredEntry[], lines: number, baseLength: number, logLength: number, logEndsLine: boolean) {
    // A line cut short by a crash must not run into the next one written.
    this.startLine = !logEndsLine
    this.ids = new Map(entries.map((entry, i) => [entry.id, i]))
    this.logLines = lines
    this.compactDue = lines > COMPACT_AFTER || (lines > 0 && logLength > baseLength)
  }

  /**
   * Keeps what [notif] from [phone] says and is not kept yet: a plain
   * notification once per key and reading, a conversation once per message.
   * Codes in it are hidden first (historyprivacy.ts).
   */
  record(phone: { id: string; name: string }, notif: Notif | LoggedNotif) {
    if (!this.loaded) {
      this.early.push(() => this.record(phone, notif))
      return
    }
    if (typeof notif?.key !== 'string' || typeof notif.pkg !== 'string') return
    const now = this.now()
    const codes = this.recentCodes.list(now)
    const hide = (text: string) => hideCodes(text, codes)
    const sub = hide(str((notif as RichNotif).subText))
    const hidden = sub.hid || !!(notif as LoggedNotif).codeHidden
    const said = readings(notif as Notif, now).map((r) => {
      const title = hide(r.title)
      const text = hide(r.text)
      // Ids are made from what is kept, never from a code that was hidden.
      const id = entryId(idParts(phone.id, notif.pkg, r, title.text, text.text))
      const entry: StoredEntry = {
        id,
        p: phone.id,
        pn: phone.name,
        pkg: notif.pkg,
        app: str(notif.appName) || notif.pkg,
        ti: title.text,
        s: r.sender,
        tx: text.text,
        t: r.time,
        f: now,
        ...(title.hid || text.hid || hidden ? { c: 1 } : {}),
        ...(sub.text ? { u: sub.text } : {}),
      }
      const shown: Shown = { id, title: title.text, time: r.time, sent: r.sent, sender: r.sender, me: r.me, note: r.note }
      return { entry, shown }
    })
    if (!said.length) return
    const place = `${phone.id}\n${notif.key}`
    const before = this.shown.get(place) ?? []
    this.touched = false
    for (const { entry, shown } of said) {
      if (shown.note) continue
      const doc = this.ids.get(entry.id)
      const had = doc === undefined ? null : this.index.entry(doc)
      if (!had) {
        this.keep(entry)
      } else if (had.d === 2) {
        // Back in the notification after all.
        const { d: _, ...back } = had
        this.change(doc!, back)
      }
    }
    for (const entry of this.markGone(phone.id, notif.pkg, before, said)) this.keep(entry)
    this.shown.delete(place)
    this.shown.set(place, said.map((s) => s.shown))
    if (this.shown.size > SHOWN_MAX) this.shown.delete(this.shown.keys().next().value!)
    if (this.touched) this.onChange()
  }

  /** Whether [record] kept or changed something. */
  private touched = false

  /**
   * Marks the entries that [said], a new post of a notification, says are
   * gone since [before], its last one. Returns the notes about a deleted
   * message that no entry here goes with, to be kept as they are.
   */
  private markGone(phoneId: string, pkg: string, before: Shown[], said: { entry: StoredEntry; shown: Shown }[]): StoredEntry[] {
    const now = new Set(said.map((s) => s.entry.id))
    const left = before.filter((b) => !b.note && !now.has(b.id))
    const unplaced: StoredEntry[] = []
    const mark = (id: string, d: 1 | 2) => {
      const doc = this.ids.get(id)
      const entry = doc === undefined ? null : this.index.entry(doc)
      if (!entry || entry.d === d || entry.d === 1) return
      this.change(doc!, { ...entry, d })
    }
    const notes = said.filter((s) => s.shown.note)
    const slots = new Map<string, typeof notes>()
    for (const note of notes) {
      const slot = JSON.stringify([note.shown.sent, note.shown.time, note.shown.sender])
      slots.set(slot, [...(slots.get(slot) ?? []), note])
    }
    for (const slot of slots.values()) {
      const { time, sent } = slot[0].shown
      // A chat app leaves a deleted message's time and sender as they were, so its entry is found by them, also after a restart.
      const there = sent ? this.originals(phoneId, pkg, slot[0].entry, now) : []
      const open = there.filter((entry) => entry.d !== 1)
      let due = slot.length - (there.length - open.length)
      while (due > 0 && open.length) {
        const entry = open.pop()!
        mark(entry.id, 1)
        const i = left.findIndex((b) => b.id === entry.id)
        if (i >= 0) left.splice(i, 1)
        due--
      }
      for (const note of slot.slice(slot.length - Math.max(0, due))) {
        // It was here last time too, and was dealt with then.
        if (before.some((b) => b.note && b.id === note.shown.id)) continue
        // Not found by its time, it goes with the newest message that left as it came, if it can have taken that one's place.
        const swapped = !sent || said.length === before.length
        const last = swapped ? left.findLastIndex((b) => b.title === note.shown.title && b.time <= time) : -1
        if (last >= 0) {
          mark(left[last].id, 1)
          left.splice(last, 1)
        } else if (!this.ids.has(note.entry.id)) unplaced.push(note.entry)
      }
    }
    for (const gone of left) {
      if (!gone.sent || gone.me) continue
      // Read or too many to show, messages leave oldest first. One that left while an older one stayed was taken out,
      // unless new words came in its place: then it was edited, and both are kept.
      const olderStayed = before.some((b) => b.sent && !b.note && b.time < gone.time && now.has(b.id))
      const edited = said.some((s) => s.shown.sent && s.shown.time === gone.time && s.shown.sender === gone.sender)
      if (olderStayed && !edited) mark(gone.id, 2)
    }
    return unplaced
  }

  /** The entries [note] may have taken the place of: same time, app and sender, and no longer in the notification. */
  private originals(phoneId: string, pkg: string, note: StoredEntry, now: Set<string>): StoredEntry[] {
    const there = this.index
      .at(note.t)
      .map((doc) => this.index.entry(doc)!)
      .filter((e) => e.p === phoneId && e.pkg === pkg && (!note.s || e.s === note.s) && !now.has(e.id) && !isDeletedNote(e.tx))
    // A chat's title can change ("Family (3 messages)"); the same person and moment still say which it was.
    const same = there.filter((e) => e.ti === note.ti)
    return same.length ? same : there
  }

  private keep(entry: StoredEntry) {
    this.touched = true
    this.ids.set(entry.id, this.index.add(entry))
    this.append(entry)
  }

  /** The entry numbered [doc] reads [next] from now on; same id, so the line written replaces the one before. */
  private change(doc: number, next: StoredEntry) {
    this.touched = true
    this.index.replace(doc, next)
    this.append(next)
  }

  /** How far [phoneId]'s own log is kept here; null when nothing was taken yet. */
  tookFrom(phoneId: string): Took | null {
    return this.taken.get(phoneId) ?? null
  }

  /**
   * Keeps [items] of [phone]'s own log, up to number [last], and resolves
   * once they are on disk. False when they could not be written: the phone
   * is asked for them again then.
   */
  async take(phone: { id: string; name: string }, log: string, items: LoggedNotif[], last: number): Promise<boolean> {
    await this.load()
    for (const item of items) this.record(phone, item)
    const had = this.taken.get(phone.id)
    if (had?.log === log && had.n >= last) return true
    this.append({ op: 'took', p: phone.id, log, n: last })
    await this.save()
    if (this.pending.length && this.writeFailed) return false
    this.taken.set(phone.id, { log, n: last })
    return true
  }

  /**
   * A code the phone just found in an SMS: hidden in what comes next for a
   * while, and in what came in lately, in case the code came after its
   * notification. Kept in memory only.
   */
  codeSeen(code: string) {
    if (typeof code !== 'string' || !code.trim()) return
    const now = this.now()
    this.recentCodes.add(code, now)
    if (!this.loaded) return
    let changed = false
    // Entries are numbered in the order they came, so the recent ones are at the end.
    for (let doc = this.index.entryCount - 1; doc >= 0; doc--) {
      const entry = this.index.entry(doc)
      if (!entry) continue
      if (now - entry.f > CODE_FRESH_MS) break
      const title = hideCodes(entry.ti, [code])
      const text = hideCodes(entry.tx, [code])
      if (!title.hid && !text.hid) continue
      const id = entryId([entry.id, title.text, text.text])
      const next: StoredEntry = { ...entry, id, ti: title.text, tx: text.text, c: 1 }
      this.ids.delete(entry.id)
      if (this.ids.has(id)) {
        // The same entry, already kept without the code: the readable one goes.
        this.pending.push(JSON.stringify({ ...next, id: entry.id }))
      } else this.ids.set(id, doc)
      this.index.replace(doc, next)
      this.append(next)
      changed = true
    }
    if (changed) {
      // The readable line may already be on disk: write the base again soon, without it.
      this.compactDue = true
      this.compactSoon()
      this.onChange()
    }
  }

  search(query: HistoryQuery): HistoryPage {
    return this.index.search(query)
  }

  /** One entry with its whole text, marked for the search [text]. */
  entry(id: string, text = ''): HistoryItem | null {
    const doc = this.ids.get(id)
    return doc === undefined ? null : this.index.whole(doc, text)
  }

  async stats(): Promise<HistoryStats> {
    const apps = new Map<string, { pkg: string; appName: string; count: number }>()
    const phones = new Map<string, string>()
    this.index.newestFirst((_, entry) => {
      const app = apps.get(entry.pkg)
      if (app) app.count++
      else apps.set(entry.pkg, { pkg: entry.pkg, appName: entry.app, count: 1 })
      if (!phones.has(entry.p)) phones.set(entry.p, entry.pn)
      return true
    })
    let bytes = 0
    for (const name of [BASE, LOG]) bytes += await stat(join(this.dir, name)).then((s) => s.size).catch(() => 0)
    return {
      count: this.index.size,
      bytes,
      apps: [...apps.values()].sort((a, b) => b.count - a.count || a.appName.localeCompare(b.appName)),
      phones: [...phones].map(([id, name]) => ({ id, name })),
      loading: !this.loaded,
    }
  }

  /** Drops everything, from memory at once and from disk right after. */
  async clear() {
    await this.load()
    this.drop({ op: 'clear' })
    await this.compact()
  }

  /** Drops everything from one app. */
  async forget(pkg: string) {
    if (typeof pkg !== 'string' || !pkg) return
    await this.load()
    this.drop({ op: 'forget', pkg })
    await this.compact()
  }

  /** Drops entries first seen more than [days] ago; 0 keeps everything. */
  async prune(days: number) {
    if (!(days > 0)) return
    await this.load()
    const before = this.now() - days * DAY_MS
    if (!this.index.entries().some((entry) => entry.f < before)) return
    this.drop({ op: 'prune', before })
    await this.compact()
  }

  private drop(op: Op) {
    if (op.op === 'clear') {
      this.index.rebuild([])
      this.ids.clear()
    } else {
      // Dropped from searches now; the next start builds without them.
      for (const [id, doc] of this.ids) {
        const entry = this.index.entry(doc)
        if (entry && drops(op, entry)) {
          this.index.remove(doc)
          this.ids.delete(id)
        }
      }
    }
    // In the log first, so a crash before compaction still drops them.
    this.pending.push(JSON.stringify(op))
    this.onChange()
  }

  private append(line: Line) {
    this.pending.push(JSON.stringify(line))
    this.timer ??= setTimeout(() => void this.save(), this.delayMs)
  }

  /** Appends what waits, in the background; resolves once it is on disk. */
  save(): Promise<void> {
    if (this.timer) clearTimeout(this.timer)
    this.timer = null
    this.queue = this.queue.then(() => this.writeLog())
    return this.queue
  }

  private async writeLog() {
    if (!this.pending.length) return
    const lines = this.pending
    this.pending = []
    this.writing = lines
    try {
      await mkdir(this.dir, { recursive: true })
      const file = await open(join(this.dir, LOG), 'a')
      try {
        await file.write(`${this.startLine ? '\n' : ''}${lines.join('\n')}\n`)
        this.startLine = false
        await file.datasync()
      } finally {
        await file.close()
      }
      this.logLines += lines.length
      this.writeFailed = false
    } catch {
      // Kept for the next write.
      this.writeFailed = true
      this.pending = [...lines, ...this.pending]
    } finally {
      this.writing = []
    }
    if (this.logLines > COMPACT_AFTER) this.compactDue = true
    if (this.compactDue) this.compactSoon()
  }

  private compactTimer: ReturnType<typeof setTimeout> | null = null
  private compactSoon() {
    this.compactTimer ??= setTimeout(() => {
      this.compactTimer = null
      void this.compact()
    }, 2000)
  }

  /** Writes every entry to a new base and starts the log over. */
  compact(): Promise<void> {
    if (this.compactTimer) clearTimeout(this.compactTimer)
    this.compactTimer = null
    if (this.timer) clearTimeout(this.timer)
    this.timer = null
    this.queue = this.queue.then(async () => {
      // What waits goes to the log first: once the base is renamed in, it is in both, which reads the same.
      await this.writeLog()
      if (this.pending.length) return
      this.compactDue = false
      const took = [...this.taken].map(([p, { log, n }]): Op => ({ op: 'took', p, log, n }))
      const text = [...took, ...this.index.entries()].map((line) => `${JSON.stringify(line)}\n`).join('')
      const basePath = join(this.dir, BASE)
      const logPath = join(this.dir, LOG)
      try {
        const file = await open(`${basePath}.tmp`, 'w')
        try {
          await file.write(text)
          await file.sync()
        } finally {
          await file.close()
        }
        await rename(`${basePath}.tmp`, basePath)
        // Lines added while the base was written wait in pending, and go to the new log.
        const empty = await open(`${logPath}.tmp`, 'w')
        await empty.sync()
        await empty.close()
        await rename(`${logPath}.tmp`, logPath)
        this.logLines = 0
        this.startLine = false
      } catch {
        this.compactDue = true
        await rm(`${basePath}.tmp`, { force: true }).catch(() => {})
      }
    })
    return this.queue
  }

  /** On quit: what waits, and a write still running, go to disk now, on this thread. */
  flush() {
    if (this.timer) clearTimeout(this.timer)
    this.timer = null
    if (this.compactTimer) clearTimeout(this.compactTimer)
    this.compactTimer = null
    const lines = [...this.writing, ...this.pending]
    this.pending = []
    if (!lines.length) return
    try {
      mkdirSync(this.dir, { recursive: true })
      const fd = openSync(join(this.dir, LOG), 'a')
      try {
        writeSync(fd, `${this.startLine ? '\n' : ''}${lines.join('\n')}\n`)
        this.startLine = false
        fsyncSync(fd)
      } finally {
        closeSync(fd)
      }
    } catch {
      // Nothing more can be done while quitting.
    }
  }

  /** Bytes on disk, now. */
  sizeSync(): number {
    let bytes = 0
    for (const name of [BASE, LOG]) {
      const path = join(this.dir, name)
      if (existsSync(path)) bytes += statSync(path).size
    }
    return bytes
  }
}

/** Whether [op] drops [entry]. */
function drops(op: Op, entry: StoredEntry): boolean {
  if (op.op === 'clear') return true
  if (op.op === 'prune') return typeof op.before === 'number' && entry.f < op.before
  if (op.op === 'forget') return entry.pkg === op.pkg
  return false
}

function takes(taken: Map<string, Took>, op: Op) {
  if (op.op === 'took' && typeof op.p === 'string' && typeof op.log === 'string' && typeof op.n === 'number') taken.set(op.p, { log: op.log, n: op.n })
}

function applyOp(live: Map<string, StoredEntry>, op: Op) {
  if (op.op === 'clear') live.clear()
  else if (op.op !== 'took') for (const [id, entry] of live) if (drops(op, entry)) live.delete(id)
}

const pause = () => new Promise<void>((resolve) => setImmediate(resolve))

/** Lines read per slice while loading. */
const PARSE_SLICE = 10_000

interface Parsed {
  entries: StoredEntry[]
  lines: number
  taken: Map<string, Took>
}

/**
 * The entries the base and log hold, the log's lines applied in order over
 * the base, and how many lines the log has. A line that does not read (cut
 * short by a crash) is skipped.
 */
async function parse(base: string, log: string, wait: () => Promise<void>): Promise<Parsed> {
  const live = new Map<string, StoredEntry>()
  const taken = new Map<string, Took>()
  let lines = 0
  for (const [text, fromLog] of [
    [base, false],
    [log, true],
  ] as const) {
    let at = 0
    while (at < text.length) {
      at = takeLines(live, taken, text, at, PARSE_SLICE, fromLog, (n) => (lines += n))
      await wait()
    }
  }
  return { entries: [...live.values()], lines, taken }
}

function parseSync(base: string, log: string): Parsed {
  const live = new Map<string, StoredEntry>()
  const taken = new Map<string, Took>()
  let lines = 0
  takeLines(live, taken, base, 0, Infinity, false, () => {})
  takeLines(live, taken, log, 0, Infinity, true, (n) => (lines += n))
  return { entries: [...live.values()], lines, taken }
}

/**
 * One copy of each phone id, phone name, package and app name, however many
 * entries carry it: they repeat on every line read.
 */
const shared = new Map<string, string>()
const intern = (value: string) => {
  const had = shared.get(value)
  if (had !== undefined) return had
  if (shared.size > 50_000) shared.clear()
  shared.set(value, value)
  return value
}

/** Reads up to [count] lines of [text] from [at]; returns where it stopped. [counted] gets how many lines the log had. */
function takeLines(live: Map<string, StoredEntry>, taken: Map<string, Took>, text: string, at: number, count: number, fromLog: boolean, counted: (lines: number) => void): number {
  let lines = 0
  for (let i = 0; i < count && at < text.length; i++) {
    let end = text.indexOf('\n', at)
    if (end < 0) end = text.length
    const raw = text.slice(at, end)
    at = end + 1
    if (!raw) continue
    let line: Line
    try {
      line = JSON.parse(raw) as Line
    } catch {
      // A line cut short by a crash, or damaged: skipped.
      continue
    }
    if (fromLog) lines++
    if (!line || typeof line !== 'object') continue
    if (isOp(line)) {
      if (line.op === 'took') takes(taken, line)
      else applyOp(live, line)
      continue
    }
    if (typeof line.id !== 'string' || typeof line.t !== 'number' || typeof line.f !== 'number') continue
    if (typeof line.p !== 'string' || typeof line.pkg !== 'string' || typeof line.ti !== 'string' || typeof line.tx !== 'string') continue
    line.p = intern(line.p)
    line.pn = intern(str(line.pn))
    line.pkg = intern(line.pkg)
    line.app = intern(str(line.app) || line.pkg)
    // A later line for an id replaces it (a hidden code); the Map keeps its first place.
    live.set(line.id, line)
  }
  counted(lines)
  return at
}

/** What makes a reading the same when it comes again. */
function idParts(phoneId: string, pkg: string, r: Reading, title: string, text: string): unknown[] {
  if (r.key[0] === 'message') return [phoneId, pkg, r.key[1], r.sender ?? '', text, r.time]
  if (r.key[0] === 'line') return [phoneId, ...r.key, title, text]
  return [phoneId, r.key[1], title, text]
}

/** A short stable id for what makes an entry the same. */
function entryId(parts: unknown[]): string {
  return createHash('sha256').update(JSON.stringify(parts)).digest('base64url').slice(0, 16)
}
